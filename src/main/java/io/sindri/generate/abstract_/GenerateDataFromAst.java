/*
 * This file is part of the Sindri package.
 *
 * Copyright (c) 2016-present Melech Mizrachi
 *
 * Released under the MIT License. See LICENSE.md for details.
 */

package io.sindri.generate.abstract_;

import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import io.sindri.ast.CliRouteAttributeReader;
import io.sindri.ast.ComponentProviderReader;
import io.sindri.ast.ConfigReader;
import io.sindri.ast.GrpcRouteAttributeReader;
import io.sindri.ast.HttpRouteAttributeReader;
import io.sindri.ast.HttpRouteParameterReader;
import io.sindri.ast.ListenerProviderReader;
import io.sindri.ast.MiddlewareClassifier;
import io.sindri.ast.RouteProviderReader;
import io.sindri.ast.ServiceProviderReader;
import io.sindri.ast.data.HttpRouteData;
import io.sindri.ast.data.result.CliRouteAttributeResult;
import io.sindri.ast.data.result.ComponentProviderResult;
import io.sindri.ast.data.result.ConfigResult;
import io.sindri.ast.data.result.GrpcRouteAttributeResult;
import io.sindri.ast.data.result.HttpRouteAttributeResult;
import io.sindri.ast.data.result.ListenerProviderResult;
import io.sindri.ast.data.result.RouteProviderResult;
import io.sindri.generator.cli.contract.CliDataFileGeneratorContract;
import io.sindri.generator.container.contract.ContainerDataFileGeneratorContract;
import io.sindri.generator.enum_.GenerateStatus;
import io.sindri.generator.event.contract.EventDataFileGeneratorContract;
import io.sindri.generator.grpc.contract.GrpcDataFileGeneratorContract;
import io.sindri.generator.http.contract.HttpDataFileGeneratorContract;
import io.sindri.generator.throwable.exception.DataFileWriteException;
import io.sindri.throwable.exception.SindriProviderCycleException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;

public abstract class GenerateDataFromAst {

    private static final String DYNAMIC_ROUTE_CLASS = "io.valkyrja.http.routing.data.DynamicRoute";

    private final ConfigReader configReader = new ConfigReader();
    private final ComponentProviderReader componentProviderReader = new ComponentProviderReader();
    private final ServiceProviderReader serviceProviderReader = new ServiceProviderReader();
    private final RouteProviderReader routeProviderReader = new RouteProviderReader();
    private final HttpRouteParameterReader httpRouteParameterReader =
            new HttpRouteParameterReader();
    private final ListenerProviderReader listenerProviderReader = new ListenerProviderReader();

    /**
     * Resolve a class to its parsed source for middleware classification: app classes from the
     * source tree, framework classes from the sources jar on the classpath. An unresolvable class
     * simply stops that branch of the hierarchy walk.
     *
     * @param config the generation config
     * @return the resolver
     */
    private MiddlewareClassifier.SourceResolver middlewareSourceResolver(ConfigResult config) {
        return fqn -> {
            String path = fqnToFilePath(fqn, config.namespace(), config.dir());
            if (path.isEmpty()) {
                return java.util.Optional.empty();
            }
            try {
                return java.util.Optional.of(
                        com.github.javaparser.StaticJavaParser.parse(new java.io.File(path)));
            } catch (java.io.FileNotFoundException e) {
                return java.util.Optional.empty();
            }
        };
    }

    /** FQN → staged temp source path (or "" when unresolvable) for classpath-resolved sources. */
    private final Map<String, String> classpathSourceCache = new java.util.HashMap<>();

    protected abstract ContainerDataFileGeneratorContract getContainerDataFileGenerator();

    protected abstract EventDataFileGeneratorContract getEventDataFileGenerator();

    protected abstract CliDataFileGeneratorContract getCliDataFileGenerator();

    protected abstract HttpDataFileGeneratorContract getHttpDataFileGenerator();

    protected abstract GrpcDataFileGeneratorContract getGrpcDataFileGenerator();

    public void run(String configFilePath) {
        ConfigResult config = configReader.readFile(configFilePath);

        ComponentProviderResult allProviderData = collectProviderData(config);

        Map<String, String[]> publishers =
                collectPublishers(allProviderData.serviceProviders(), config);

        Map<String, String> listeners = new LinkedHashMap<>();
        Map<String, SequencedSet<String>> events = new LinkedHashMap<>();
        collectListeners(allProviderData.listenerProviders(), config, listeners, events);

        Map<String, String> cliRoutes =
                collectCliRoutes(allProviderData.cliRouteProviders(), config);

        Map<String, String> httpRoutes = new LinkedHashMap<>();
        Map<String, HttpRouteData> httpRouteData = new LinkedHashMap<>();
        collectHttpRoutes(allProviderData.httpRouteProviders(), config, httpRoutes, httpRouteData);

        Map<String, String> grpcRoutes =
                collectGrpcRoutes(allProviderData.grpcRouteProviders(), config);

        String dataClassName = "AppContainerData";
        String dataDir = config.dataPath();
        String dataNamespace = config.dataNamespace();

        requireWritten(
                dataClassName,
                getContainerDataFileGenerator()
                        .generateFile(dataDir, dataClassName, dataNamespace, publishers));
        requireWritten(
                "AppEventData",
                getEventDataFileGenerator()
                        .generateFile(dataDir, "AppEventData", dataNamespace, listeners, events));
        requireWritten(
                "AppCliRoutingData",
                getCliDataFileGenerator()
                        .generateFile(dataDir, "AppCliRoutingData", dataNamespace, cliRoutes));
        requireWritten(
                "AppHttpRoutingData",
                getHttpDataFileGenerator()
                        .generateFile(
                                dataDir,
                                "AppHttpRoutingData",
                                dataNamespace,
                                httpRoutes,
                                httpRouteData));
        requireWritten(
                "AppGrpcRoutingData",
                getGrpcDataFileGenerator()
                        .generateFile(dataDir, "AppGrpcRoutingData", dataNamespace, grpcRoutes));
    }

    /**
     * Fail loudly when a data file could not be written.
     *
     * <p>A discarded {@link GenerateStatus#FAILURE} leaves the previous generation's data class on
     * disk (or none at all) while the build reports success — the application then boots against a
     * stale route map. Surface it instead.
     *
     * @param dataClassName the data class being written, for the error message
     * @param status the generator's result
     */
    private void requireWritten(String dataClassName, GenerateStatus status) {
        if (status == GenerateStatus.FAILURE) {
            throw new DataFileWriteException("Failed to write " + dataClassName + ".");
        }
    }

    private ComponentProviderResult collectProviderData(ConfigResult config) {
        ComponentProviderResult combined = new ComponentProviderResult();
        SequencedSet<String> path = new LinkedHashSet<>();

        for (String providerFqn : config.providers()) {
            combined = combined.merge(walkProvider(providerFqn, config, path));
        }

        return combined;
    }

    /**
     * Walk a component provider and everything it nests, depth first.
     *
     * <p>Each provider's own service providers are merged <em>after</em> the ones it nests, so a
     * provider always takes precedence over the providers it pulls in. That ordering is what makes
     * an application's publishers win over the framework's for the same service: publishers merge
     * last-wins, and the application provider — which nests the framework's component providers —
     * is merged last. Collecting the other way round lets a framework publisher shadow the
     * application's, which silently discards the generated cache the application meant to use.
     *
     * <p>A provider registers each time the tree names it, as the framework registers it at run
     * time.
     *
     * @param providerFqn the component provider to walk
     * @param config the application configuration
     * @param path the providers on the path from the config to this provider
     * @return the aggregated provider data, nested providers first
     * @throws SindriProviderCycleException when a provider names itself through its dependencies
     */
    private ComponentProviderResult walkProvider(
            String providerFqn, ConfigResult config, SequencedSet<String> path) {
        ComponentProviderResult aggregated = new ComponentProviderResult();
        String filePath = fqnToFilePath(providerFqn, config.namespace(), config.dir());

        path.add(providerFqn);

        if (!filePath.isEmpty()) {
            ComponentProviderResult data = componentProviderReader.readFile(filePath);

            for (String subProvider : data.componentProviders()) {
                if (path.contains(subProvider)) {
                    throw new SindriProviderCycleException(
                            subProvider, List.copyOf(path), getSourceName(providerFqn, filePath));
                }

                aggregated = aggregated.merge(walkProvider(subProvider, config, path));
            }

            aggregated = aggregated.merge(data);
        }

        path.remove(providerFqn);

        return aggregated;
    }

    private Map<String, String[]> collectPublishers(
            java.util.List<String> serviceProviders, ConfigResult config) {
        Map<String, String[]> publishers = new LinkedHashMap<>();
        for (String providerFqn : serviceProviders) {
            String filePath = fqnToFilePath(providerFqn, config.namespace(), config.dir());
            if (filePath.isEmpty()) {
                continue;
            }
            publishers.putAll(serviceProviderReader.readFile(filePath).publishers());
        }
        return publishers;
    }

    /**
     * Collect every provider-declared listener, keyed by the name the runtime collection keys it
     * by, and the event index that collection reads to find a listener for an event.
     *
     * @param listenerProviders the listener provider classes to read
     * @param config the generation config
     * @param listeners the listener name to listener expression map to fill
     * @param events the event class to listener names index to fill
     */
    private void collectListeners(
            java.util.List<String> listenerProviders,
            ConfigResult config,
            Map<String, String> listeners,
            Map<String, SequencedSet<String>> events) {
        for (String providerFqn : listenerProviders) {
            String filePath = fqnToFilePath(providerFqn, config.namespace(), config.dir());
            if (filePath.isEmpty()) {
                continue;
            }
            ListenerProviderResult result = listenerProviderReader.readFile(filePath);
            result.listeners().forEach((name, expr) -> listeners.put(name, expr.toString()));
            result.listenerData()
                    .forEach(
                            (name, data) ->
                                    events.computeIfAbsent(
                                                    data.eventId(),
                                                    eventId -> new LinkedHashSet<>())
                                            .add(name));
        }
    }

    private Map<String, String> collectCliRoutes(
            java.util.List<String> cliRouteProviders, ConfigResult config) {
        // Built per config so the reader can resolve each @Middleware class's source and classify
        // it
        // into its stages before the route is cached.
        CliRouteAttributeReader cliRouteAttributeReader =
                new CliRouteAttributeReader(middlewareSourceResolver(config));
        Map<String, String> routes = new LinkedHashMap<>();
        for (String providerFqn : cliRouteProviders) {
            String filePath = fqnToFilePath(providerFqn, config.namespace(), config.dir());
            if (filePath.isEmpty()) {
                continue;
            }
            RouteProviderResult routeProvider = routeProviderReader.readFile(filePath);
            for (String controllerFqn : routeProvider.controllerClasses()) {
                String controllerPath =
                        fqnToFilePath(controllerFqn, config.namespace(), config.dir());
                if (!controllerPath.isEmpty()) {
                    CliRouteAttributeResult result =
                            cliRouteAttributeReader.readFile(controllerPath);
                    result.routes().forEach((name, expr) -> routes.put(name, expr.toString()));
                }
            }

            // Manually-defined provider routes (getRoutes()) — the CLI Route's name is its first
            // constructor argument.
            for (Expression routeExpr : routeProvider.routes()) {
                String name = extractRouteArgString(routeExpr, 0);
                if (!name.isEmpty()) {
                    routes.put(name, "() -> " + routeExpr);
                }
            }
        }
        return routes;
    }

    private Map<String, String> collectGrpcRoutes(
            java.util.List<String> grpcRouteProviders, ConfigResult config) {
        Map<String, String> routes = new LinkedHashMap<>();
        for (String providerFqn : grpcRouteProviders) {
            String filePath = fqnToFilePath(providerFqn, config.namespace(), config.dir());
            if (filePath.isEmpty()) {
                continue;
            }
            // Built per config so the reader can resolve each @Middleware class's source and
            // classify it into its stages before the route is cached.
            GrpcRouteAttributeReader grpcRouteAttributeReader =
                    new GrpcRouteAttributeReader(middlewareSourceResolver(config));
            RouteProviderResult routeProvider = routeProviderReader.readFile(filePath);
            for (String controllerFqn : routeProvider.controllerClasses()) {
                String controllerPath =
                        fqnToFilePath(controllerFqn, config.namespace(), config.dir());
                if (!controllerPath.isEmpty()) {
                    GrpcRouteAttributeResult result =
                            grpcRouteAttributeReader.readFile(controllerPath);
                    result.routes().forEach((method, expr) -> routes.put(method, expr.toString()));
                }
            }

            // Only gRPC reads a chained route: no gRPC builder changes the method, and the
            // generated data holds nothing else that the construction's arguments decide.
            java.util.List<Expression> providerRoutes =
                    new java.util.ArrayList<>(routeProvider.routes());
            providerRoutes.addAll(routeProvider.chainedRoutes());

            // Manually-defined provider routes (getRoutes()) — the gRPC Route's fully-qualified
            // method is its first constructor argument.
            for (Expression routeExpr : providerRoutes) {
                String method = extractRouteArgString(routeExpr, 0);
                if (!method.isEmpty()) {
                    routes.put(method, "() -> " + routeExpr);
                }
            }
        }
        return routes;
    }

    private void collectHttpRoutes(
            java.util.List<String> httpRouteProviders,
            ConfigResult config,
            Map<String, String> httpRoutes,
            Map<String, HttpRouteData> httpRouteData) {
        // Built per config so the reader can resolve each @Middleware class's source and classify
        // it
        // into its stages before the route is cached.
        HttpRouteAttributeReader httpRouteAttributeReader =
                new HttpRouteAttributeReader(middlewareSourceResolver(config));
        for (String providerFqn : httpRouteProviders) {
            String filePath = fqnToFilePath(providerFqn, config.namespace(), config.dir());
            if (filePath.isEmpty()) {
                continue;
            }
            RouteProviderResult routeProvider = routeProviderReader.readFile(filePath);
            for (String controllerFqn : routeProvider.controllerClasses()) {
                String controllerPath =
                        fqnToFilePath(controllerFqn, config.namespace(), config.dir());
                if (!controllerPath.isEmpty()) {
                    HttpRouteAttributeResult result =
                            httpRouteAttributeReader.readFile(controllerPath);
                    result.routes().forEach((name, expr) -> httpRoutes.put(name, expr.toString()));
                    httpRouteData.putAll(result.routeData());
                }
            }

            // Manually-defined provider routes (getRoutes()) are inlined too, so the cached data
            // holds every route and the runtime never has to iterate providers.
            for (Expression providerRoute : routeProvider.routes()) {
                String name = extractRouteArgString(providerRoute, 1);
                if (name.isEmpty()) {
                    continue;
                }
                Expression routeExpr =
                        withComputedRegex(providerRoute, name, httpRouteAttributeReader);
                httpRoutes.put(name, "() -> " + routeExpr);
                httpRouteData.put(name, buildHttpRouteDataFromExpr(routeExpr, name));
            }
        }
    }

    /**
     * Fill the empty regex of a dynamic route, because the cached data matches a dynamic route by
     * its regex only.
     */
    private Expression withComputedRegex(
            Expression routeExpr, String name, HttpRouteAttributeReader reader) {
        var arguments = routeExpr.asObjectCreationExpr().getArguments();
        String path = extractRouteArgString(routeExpr, 0);
        if (!path.contains("{")
                || !routeExpr.asObjectCreationExpr().getTypeAsString().equals(DYNAMIC_ROUTE_CLASS)
                || arguments.size() < 4
                || !arguments.get(2).isStringLiteralExpr()
                || !arguments.get(2).asStringLiteralExpr().getValue().isEmpty()) {
            return routeExpr;
        }

        String regex =
                httpRouteParameterReader
                        .readParameterList(arguments.get(3))
                        .map(parameters -> reader.computeRegex(path, name, parameters))
                        .orElse("");

        Expression computed = routeExpr.clone();
        computed.asObjectCreationExpr().setArgument(2, new StringLiteralExpr().setString(regex));

        return computed;
    }

    private String extractRouteArgString(Expression routeExpr, int index) {
        // A route expression is a construction, or a builder chain over one, and the
        // construction is what carries the constructor arguments.
        var arguments =
                routeProviderReader.getRouteBase(routeExpr).asObjectCreationExpr().getArguments();
        if (index < arguments.size() && arguments.get(index).isStringLiteralExpr()) {
            return arguments.get(index).asStringLiteralExpr().getValue();
        }
        return "";
    }

    private HttpRouteData buildHttpRouteDataFromExpr(Expression routeExpr, String name) {
        String path = extractRouteArgString(routeExpr, 0);
        boolean isDynamic = path.contains("{");
        // The generator escapes the regex, so it takes the value without its source escapes.
        String regex =
                isDynamic
                        ? new StringLiteralExpr(extractRouteArgString(routeExpr, 2)).asString()
                        : "";

        return new HttpRouteData(
                path,
                name,
                null,
                extractRequestMethodsFromExpr(routeExpr),
                java.util.List.of(),
                java.util.List.of(),
                java.util.List.of(),
                java.util.List.of(),
                java.util.List.of(),
                null,
                null,
                isDynamic,
                java.util.List.of(),
                regex);
    }

    /** Pull RequestMethod constants out of a route expression, defaulting to HEAD + GET. */
    private java.util.List<String> extractRequestMethodsFromExpr(Expression routeExpr) {
        java.util.List<String> methods = new java.util.ArrayList<>();
        for (FieldAccessExpr fieldAccess : routeExpr.findAll(FieldAccessExpr.class)) {
            if (fieldAccess.getScope().toString().endsWith("RequestMethod")) {
                methods.add(fieldAccess.getNameAsString());
            }
        }
        return methods.isEmpty() ? java.util.List.of("HEAD", "GET") : methods;
    }

    private String fqnToFilePath(String fqn, String namespace, String srcDir) {
        String namespacePkg = namespace.toLowerCase(java.util.Locale.ROOT);
        if (fqn.startsWith(namespacePkg + ".")) {
            String relative = fqn.substring(namespacePkg.length() + 1).replace('.', '/');
            return srcDir + "/" + relative + ".java";
        }

        // Framework/vendor classes live outside the app source tree. Resolve their .java from the
        // sources jar on the classpath (the portable equivalent of PHP's
        // ReflectionClass::getFileName()) so their publishers()/providers can be scanned too.
        return resolveSourceFromClasspath(fqn);
    }

    /**
     * Get the name of a source file for an error message.
     *
     * @param fqn the class that the file declares
     * @param filePath the path that the class resolved to
     * @return the name of the source file
     */
    protected String getSourceName(String fqn, String filePath) {
        // A source from the classpath resolves to a temporary file, which the run deletes.
        return classpathSourceCache.containsKey(fqn) ? getResourceName(fqn) : filePath;
    }

    /**
     * Get the name of a source file on the classpath.
     *
     * @param fqn the class that the file declares
     * @return the resource name
     */
    protected String getResourceName(String fqn) {
        return fqn.replace('.', '/') + ".java";
    }

    /**
     * Resolve a class's {@code .java} source from a sources jar on the classpath and stage it as a
     * temp file (the AST readers accept only file paths). Returns {@code ""} when not found.
     */
    protected String resolveSourceFromClasspath(String fqn) {
        String cached = classpathSourceCache.get(fqn);
        if (cached != null) {
            return cached;
        }

        java.io.InputStream in =
                getClass().getClassLoader().getResourceAsStream(getResourceName(fqn));
        if (in == null) {
            classpathSourceCache.put(fqn, "");
            return "";
        }

        // A plain try/catch (rather than try-with-resources) keeps both outcomes fully reachable;
        // stageSource owns closing the stream.
        try {
            String path = stageSource(in);
            classpathSourceCache.put(fqn, path);

            return path;
        } catch (java.io.IOException e) {
            classpathSourceCache.put(fqn, "");
            return "";
        }
    }

    /** Copy a resolved source stream to a temp file, closing the stream, and return its path. */
    protected String stageSource(java.io.InputStream in) throws java.io.IOException {
        java.nio.file.Path temp = java.nio.file.Files.createTempFile("sindri-src-", ".java");
        temp.toFile().deleteOnExit();
        java.nio.file.Files.copy(in, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        in.close();

        return temp.toString();
    }
}
