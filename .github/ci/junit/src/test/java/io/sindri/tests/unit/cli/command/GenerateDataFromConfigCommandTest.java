/*
 * This file is part of the Sindri package.
 *
 * Copyright (c) 2016-present Melech Mizrachi
 *
 * Released under the MIT License. See LICENSE.md for details.
 */

package io.sindri.tests.unit.cli.command;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.sindri.cli.command.GenerateDataFromConfigCommand;
import io.sindri.generator.container.contract.ContainerDataFileGeneratorContract;
import io.sindri.generator.enum_.GenerateStatus;
import io.sindri.generator.throwable.exception.DataFileWriteException;
import io.sindri.throwable.exception.SindriProviderCycleException;
import io.valkyrja.cli.interaction.enum_.ExitCode;
import io.valkyrja.cli.interaction.output.contract.OutputContract;
import io.valkyrja.cli.interaction.output.factory.OutputFactory;
import io.valkyrja.cli.interaction.output.factory.contract.OutputFactoryContract;
import io.valkyrja.cli.routing.data.contract.ArgumentParameterContract;
import io.valkyrja.cli.routing.data.contract.RouteContract;
import io.valkyrja.container.manager.Container;
import io.valkyrja.http.message.enum_.RequestMethod;
import io.valkyrja.http.routing.collection.RouteCollection;
import io.valkyrja.http.routing.data.HttpRoutingData;
import io.valkyrja.http.routing.data.contract.DynamicRouteContract;
import io.valkyrja.http.routing.data.contract.HttpRoutingDataContract;
import io.valkyrja.http.routing.matcher.Matcher;
import io.valkyrja.http.routing.processor.Processor;
import io.valkyrja.http.routing.provider.contract.HttpRouteProviderContract;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Drives {@link GenerateDataFromConfigCommand} end-to-end against a self-consistent app tree. */
final class GenerateDataFromConfigCommandTest {

    /**
     * The full regex the framework Processor computes for {@code /show/{value}} with a {@code
     * Regex.ALPHA} parameter, exactly as it is escaped into the generated Java source. Pinned whole
     * rather than by its {@code (?<value>…)} fragment so a change to the framework's regex framing
     * — anchors, or the PCRE {@code /…/} delimiters it once carried — fails here instead of
     * silently changing every generated cache.
     */
    private static final String EXPECTED_SHOW_REGEX = "\"^\\\\/show\\\\/(?<value>[a-zA-Z]+)$\"";

    private static void writeFixture(Path appDir, String name, String contents) throws IOException {
        Files.writeString(appDir.resolve(name), contents, StandardCharsets.UTF_8);
    }

    /** Lays out a minimal, package-consistent Valkyrja app under {@code <tmp>/app}. */
    private static Path writeApp(Path tmp) throws IOException {
        Path appDir = Files.createDirectories(tmp.resolve("app"));

        writeFixture(
                appDir,
                "AppConfig.java",
                """
                package app;

                import java.util.List;

                public final class AppConfig {
                    public AppConfig() {
                        this(
                                "app", "ud", "v", "env", true, "UTC", "secret",
                                "app/data", "app.data",
                                List.of(new AppComponentProvider(), new ext.Ext()), List.of());
                    }

                    public AppConfig(
                            String namespace, String userDir, String version, String env,
                            boolean debug, String timezone, String secret, String dataPath,
                            String dataNamespace, List<Object> providers, List<Object> publishers) {}
                }
                """);

        writeFixture(
                appDir,
                "AppComponentProvider.java",
                """
                package app;

                import java.util.List;

                public final class AppComponentProvider {
                    public List<Object> getComponentProviders(Object app) {
                        return List.of(
                                new AppNestedComponentProvider(),
                                new vendor.FrameworkComponentProvider(),
                                new ext.Ext());
                    }

                    public List<Object> getContainerProviders(Object app) {
                        return List.of(new AppServiceProvider(), new ext.Ext());
                    }

                    public List<Object> getEventProviders(Object app) {
                        return List.of(new AppListenerProvider(), new ext.Ext());
                    }

                    public List<Object> getCliProviders(Object app) {
                        return List.of(new AppCliRouteProvider(), new ext.Ext());
                    }

                    public List<Object> getHttpProviders(Object app) {
                        return List.of(new AppHttpRouteProvider(), new ext.Ext());
                    }

                    public List<Object> getGrpcProviders(Object app) {
                        return List.of(new AppGrpcRouteProvider(), new ext.Ext());
                    }
                }
                """);

        writeFixture(
                appDir,
                "AppNestedComponentProvider.java",
                """
                package app;

                import java.util.List;

                public final class AppNestedComponentProvider {
                    public List<Object> getContainerProviders(Object app) {
                        return List.of(new AppServiceProvider());
                    }
                }
                """);

        writeFixture(
                appDir,
                "AppServiceProvider.java",
                """
                package app;

                import java.util.Map;

                public final class AppServiceProvider {
                    public Map<Class<?>, Object> publishers() {
                        return Map.of(AppService.class, AppServiceProvider::publishAppService);
                    }

                    public static void publishAppService(Object container) {}
                }
                """);

        writeFixture(
                appDir,
                "AppListenerProvider.java",
                """
                package app;

                import io.valkyrja.event.data.Listener;
                import java.util.List;

                public final class AppListenerProvider {
                    public List<Class<?>> getListenerClasses() {
                        return List.of(AppListener.class);
                    }

                    public List<Object> getListeners() {
                        return List.of(
                                new Listener(AppEvent.class, "app.event", AppListener::on),
                                new Listener(AppEvent.class, "app.chained", AppListener::on)
                                        .withName("app.renamed"));
                    }
                }
                """);

        writeFixture(
                appDir,
                "AppEvent.java",
                """
                package app;

                public final class AppEvent {}
                """);

        writeFixture(
                appDir,
                "AppListener.java",
                """
                package app;

                import io.valkyrja.event.attribute.Listener;

                public class AppListener {
                    @Listener(eventId = AppEvent.class, name = "app.annotated")
                    public static Object on(Object container, Object arguments) {
                        return null;
                    }
                }
                """);

        writeFixture(
                appDir,
                "AppCliRouteProvider.java",
                """
                package app;

                import java.util.List;

                import io.valkyrja.cli.routing.data.Route;

                public final class AppCliRouteProvider {
                    public List<Class<?>> getControllerClasses() {
                        return List.of(AppCliController.class, ext.Ext.class);
                    }

                    public List<Object> getRoutes() {
                        return List.of(
                                new Route("manual-cli", "Manual", AppCliRouteProvider::run),
                                // Only gRPC caches a builder chain, so this one is skipped.
                                new Route("chained-cli", "Manual", AppCliRouteProvider::run)
                                        .withName("renamed-cli"),
                                // A non-string name (arg 0) cannot be keyed, so this is skipped.
                                new Route(NoName.VALUE, "Skip", AppCliRouteProvider::run));
                    }

                    public static void run(Object container, Object route) {}
                }
                """);

        writeFixture(
                appDir,
                "AppHttpRouteProvider.java",
                """
                package app;

                import java.util.List;

                import io.valkyrja.http.message.enum_.RequestMethod;
                import io.valkyrja.http.routing.data.DynamicRoute;
                import io.valkyrja.http.routing.data.Route;

                public final class AppHttpRouteProvider {
                    public List<Class<?>> getControllerClasses() {
                        return List.of(AppHttpController.class, ext.Ext.class);
                    }

                    public List<Object> getRoutes() {
                        return List.of(
                                new Route("/manual", "manual", AppHttpRouteProvider::getHandler,
                                        List.of(RequestMethod.PUT), List.of(), List.of(), List.of(),
                                        List.of(), List.of(), null, null),
                                // A hand-written regex is passed through verbatim, so it uses the
                                // Java-native anchored form the framework itself now emits.
                                new DynamicRoute("/manual/{id}", "manual.show",
                                        "^\\\\/manual\\\\/(?<id>\\\\d+)$", List.of(),
                                        AppHttpRouteProvider::getHandler),
                                // Only gRPC caches a builder chain, so this one is skipped.
                                new Route("/chained", "chained", AppHttpRouteProvider::getHandler)
                                        .withAddedRequestMethods(RequestMethod.PATCH),
                                // A non-string name (arg 1) cannot be keyed, so this is skipped.
                                new Route("/skip", NoName.VALUE, AppHttpRouteProvider::getHandler),
                                // Too few arguments to read a name — also skipped.
                                new Route("/one"));
                    }

                    public static void getHandler(Object container, Object route) {}
                }
                """);

        writeFixture(
                appDir,
                "AppCliController.java",
                """
                package app;

                import io.valkyrja.cli.routing.attribute.Route;
                import io.valkyrja.cli.routing.attribute.route.Handler;

                public class AppCliController {
                    @Route(name = "greet", description = "Greet")
                    @Handler(handlerClass = AppCliRouteProvider.class, handlerMethod = "greet")
                    public static void greet() {}
                }
                """);

        writeFixture(
                appDir,
                "AppHttpController.java",
                """
                package app;

                import io.valkyrja.http.message.enum_.RequestMethod;
                import io.valkyrja.http.routing.attribute.Parameter;
                import io.valkyrja.http.routing.attribute.Route;
                import io.valkyrja.http.routing.attribute.route.Middleware;
                import io.valkyrja.http.routing.attribute.route.Handler;
                import io.valkyrja.http.routing.constant.Regex;

                public class AppHttpController {
                    @Route(path = "/test", name = "test.get", requestMethods = {RequestMethod.GET})
                    @Handler(handlerClass = AppHttpRouteProvider.class, handlerMethod = "getHandler")
                    public static void get() {}

                    @Route(path = "/welcome", name = "welcome")
                    @Handler(handlerClass = AppHttpRouteProvider.class, handlerMethod = "getHandler")
                    public static void welcome() {}

                    @Route(path = "/show/{value}", name = "show")
                    @Parameter(name = "value", regex = Regex.ALPHA)
                    @Handler(handlerClass = AppHttpRouteProvider.class, handlerMethod = "getHandler")
                    public static void show() {}

                    @Route(path = "/pair/{a}/{b}", name = "pair")
                    @Parameter(name = "a", regex = Regex.ALPHA)
                    @Parameter(name = "b", regex = Regex.NUM)
                    @Handler(handlerClass = AppHttpRouteProvider.class, handlerMethod = "getHandler")
                    public static void pair() {}

                    @Route(path = "/multi", name = "multi",
                            requestMethods = {RequestMethod.GET, RequestMethod.POST})
                    @Handler(handlerClass = AppHttpRouteProvider.class, handlerMethod = "getHandler")
                    public static void multi() {}

                    @Route(path = "/bad/{x}", name = "bad")
                    @Parameter(name = "y", regex = Regex.NUM)
                    @Handler(handlerClass = AppHttpRouteProvider.class, handlerMethod = "getHandler")
                    public static void bad() {}

                    // Two @Middleware whose classes cannot be resolved: MissingMiddleware is under
                    // the app namespace but has no source file (parse throws FileNotFoundException),
                    // and ext.NoMiddleware is off both the app tree and the classpath (empty path).
                    // Both exercise the middleware source resolver's unresolvable branches; neither
                    // reaches a stage, so the route stays short-form.
                    @Route(path = "/guarded", name = "guarded")
                    @Middleware(name = AppGuardMiddleware.class)
                    @Middleware(name = MissingMiddleware.class)
                    @Middleware(name = ext.NoMiddleware.class)
                    @Handler(handlerClass = AppHttpRouteProvider.class, handlerMethod = "getHandler")
                    public static void guarded() {}
                }
                """);

        writeFixture(
                appDir,
                "AppGrpcRouteProvider.java",
                """
                package app;

                import java.util.List;

                import io.valkyrja.grpc.routing.data.Route;

                public final class AppGrpcRouteProvider {
                    public List<Class<?>> getControllerClasses() {
                        return List.of(AppGrpcController.class, ext.Ext.class);
                    }

                    public List<Object> getRoutes() {
                        return List.of(
                                new Route("/app.Manual/Do", AppGrpcRouteProvider::run),
                                new Route("/app.Manual/Stream", AppGrpcRouteProvider::run)
                                        .withServerStreaming(true),
                                // A non-string method (arg 0) cannot be keyed, so this is skipped.
                                new Route(NoName.VALUE, AppGrpcRouteProvider::run));
                    }

                    public static Object run(Object container, Object route) {
                        return null;
                    }
                }
                """);

        writeFixture(
                appDir,
                "AppGrpcController.java",
                """
                package app;

                import io.valkyrja.grpc.routing.attribute.Route;
                import io.valkyrja.grpc.routing.attribute.Service;

                @Service(service = "app.Greeter")
                public class AppGrpcController {
                    @Route(name = "SayHello")
                    public Object sayHello(Object container, Object route) {
                        return null;
                    }

                    @Route(name = "StreamHellos", serverStreaming = true)
                    public Object streamHellos(Object container, Object route) {
                        return null;
                    }
                }
                """);

        // A resolvable @Middleware whose source parses cleanly but reaches no stage contract — it
        // exercises the resolver's successful-parse branch without changing the guarded route
        // shape.
        writeFixture(
                appDir,
                "AppGuardMiddleware.java",
                """
                package app;

                public final class AppGuardMiddleware {}
                """);

        return appDir;
    }

    private static GenerateDataFromConfigCommand command(String configPath) {
        var container = new Container();
        container.setSingleton(OutputFactoryContract.class, new OutputFactory());
        var route = mock(RouteContract.class);
        var argument = mock(ArgumentParameterContract.class);
        when(route.getArgument("config")).thenReturn(argument);
        when(argument.getFirstValue()).thenReturn(configPath);

        return new GenerateDataFromConfigCommand(container, route);
    }

    @Test
    void generatesAllDataFilesFromConfig(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        Path dataDir = appDir.resolve("data");
        assertTrue(Files.exists(dataDir.resolve("AppContainerData.java")));
        assertTrue(Files.exists(dataDir.resolve("AppEventData.java")));
        assertTrue(Files.exists(dataDir.resolve("AppCliRoutingData.java")));
        assertTrue(Files.exists(dataDir.resolve("AppHttpRoutingData.java")));
        assertTrue(Files.exists(dataDir.resolve("AppGrpcRoutingData.java")));
    }

    @Test
    void generatesExpectedGrpcRoutingContent(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        String grpc = Files.readString(appDir.resolve("data").resolve("AppGrpcRoutingData.java"));

        assertTrue(grpc.contains("implements GrpcRoutingDataContract"), () -> grpc);
        // Controller-annotation gRPC route: keyed by /service/method, reflective handler.
        assertTrue(
                grpc.contains(
                        "\"/app.Greeter/SayHello\", () -> new io.valkyrja.grpc.routing.data.Route(\"/app.Greeter/SayHello\","
                                + " (c, r) -> c.get(app.AppGrpcController.class).sayHello(c, r))"),
                () -> "controller gRPC route missing:\n" + grpc);
        // Server-streaming flag carried through.
        assertTrue(
                grpc.contains(
                        "(c, r) -> c.get(app.AppGrpcController.class).streamHellos(c,"
                                + " r)).withServerStreaming(true)"),
                () -> "streaming gRPC route missing/incorrect:\n" + grpc);
        // Manually-defined provider getRoutes() gRPC route, combined and fully qualified.
        assertTrue(
                grpc.contains(
                        "\"/app.Manual/Do\", () -> new io.valkyrja.grpc.routing.data.Route(\"/app.Manual/Do\","
                                + " app.AppGrpcRouteProvider::run)"),
                () -> "provider gRPC route not combined:\n" + grpc);
        // A streaming method is a builder chain, keyed from the construction at its base.
        assertTrue(
                grpc.contains(
                        "\"/app.Manual/Stream\", () -> new io.valkyrja.grpc.routing.data.Route("
                                + "\"/app.Manual/Stream\", app.AppGrpcRouteProvider::run)"
                                + ".withServerStreaming(true)"),
                () -> "chained gRPC route not keyed from its base construction:\n" + grpc);
        assertDoesNotThrow(() -> com.github.javaparser.StaticJavaParser.parse(grpc));
    }

    @Test
    void generatesExpectedHttpRoutingContent(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        String http = Files.readString(appDir.resolve("data").resolve("AppHttpRoutingData.java"));

        // routes() must build a real Supplier<RouteContract> — a Route constructor with the
        // handler method reference — not a bare route-name placeholder (the original bug).
        assertTrue(
                http.contains(
                        "\"test.get\", () -> new io.valkyrja.http.routing.data.Route(\"/test\","
                                + " \"test.get\", app.AppHttpRouteProvider::getHandler,"),
                () -> "GET route supplier missing/incorrect:\n" + http);
        assertTrue(
                http.contains("io.valkyrja.http.message.enum_.RequestMethod.GET"),
                () -> "GET request method missing:\n" + http);
        // A route with no requestMethods uses the three-arg Route constructor (HEAD + GET default).
        assertTrue(
                http.contains(
                        "\"welcome\", () -> new io.valkyrja.http.routing.data.Route(\"/welcome\","
                                + " \"welcome\", app.AppHttpRouteProvider::getHandler)"),
                () -> "default-methods route supplier missing/incorrect:\n" + http);
        // The bare-identifier placeholder must never appear as a route value.
        assertFalse(
                http.contains("\"test.get\", test.get"),
                () -> "route value is still a bare name placeholder:\n" + http);

        // paths() must include HEAD for the default-methods route (matches PHP), not drop it.
        assertTrue(http.contains("Map.entry(\"HEAD\""), () -> "HEAD path entry missing:\n" + http);
        assertTrue(http.contains("Map.entry(\"GET\""), () -> "GET path entry missing:\n" + http);
        assertTrue(
                http.contains("\"/welcome\", \"welcome\""),
                () -> "welcome path mapping missing:\n" + http);

        // A manually-defined provider getRoutes() route must be inlined (fully qualified) alongside
        // the controller-annotation routes, and registered in paths() under its request method.
        assertTrue(
                http.contains(
                        "\"manual\", () -> new io.valkyrja.http.routing.data.Route(\"/manual\","
                                + " \"manual\", app.AppHttpRouteProvider::getHandler,"),
                () -> "provider route not combined into routes():\n" + http);
        assertTrue(
                http.contains("io.valkyrja.http.message.enum_.RequestMethod.PUT"),
                () -> "provider route methods not qualified:\n" + http);
        assertTrue(
                http.contains("Map.entry(\"PUT\", Map.of(\"/manual\", \"manual\"))"),
                () -> "provider route not registered in paths():\n" + http);

        // Http must not cache a builder chain. The generated data derives the path, the name and
        // the request methods from the construction, and a builder call changes all three.
        assertFalse(
                http.contains("/chained"),
                () -> "a chained Http route reached the cache:\n" + http);
    }

    @Test
    void generatesExpectedDynamicRouteContent(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        String http = Files.readString(appDir.resolve("data").resolve("AppHttpRoutingData.java"));

        // A {placeholder} route becomes a DynamicRoute supplier...
        assertTrue(
                http.contains(
                        "\"show\", () -> new io.valkyrja.http.routing.data.DynamicRoute(\"/show/{value}\","
                                + " \"show\","),
                () -> "dynamic route supplier missing/incorrect:\n" + http);
        // ...with its Parameter regex resolved from the Regex.ALPHA constant ([a-zA-Z]+), and the
        // optional and capture flags it was declared with carried through...
        assertTrue(
                http.contains(
                        "new io.valkyrja.http.routing.data.Parameter(\"value\", \"[a-zA-Z]+\", null,"
                                + " false, true, null, null)"),
                () -> "parameter regex not resolved from Regex constant:\n" + http);
        // ...and the full match regex precomputed by the framework Processor.
        assertTrue(
                http.contains(EXPECTED_SHOW_REGEX),
                () -> "computed route regex missing/incorrect:\n" + http);

        // dynamicPaths() maps the dynamic path to its route name.
        assertTrue(
                http.contains("\"/show/{value}\", \"show\""),
                () -> "dynamicPaths entry missing:\n" + http);

        // regexes() must be populated (not the empty Map.of() default). It is the last method, so
        // everything from its declaration to EOF is its body.
        String regexesBlock = http.substring(http.indexOf("regexes()"));
        assertTrue(
                regexesBlock.contains(EXPECTED_SHOW_REGEX),
                () -> "regexes() not populated with the computed regex:\n" + http);

        // The whole file must be syntactically valid Java — catches malformed suppliers or bad
        // regex/string escaping that substring checks would miss.
        assertDoesNotThrow(() -> com.github.javaparser.StaticJavaParser.parse(http));
    }

    @ParameterizedTest
    @CsvSource(
            nullValues = "null",
            value = {
                "/users/5, GET, users.show, id, 5",
                "/users/5, PUT, users.update, id, 5",
                "/users/abc, GET, null, null, null",
                "/users/5, DELETE, null, null, null",
                "/posts/3, GET, posts.show, id, 3",
                "/pages, GET, pages.index, page, 1",
                "/pages/7, GET, pages.index, page, 7",
                "/files/a.txt, GET, files.show, name, a",
                "/files/a, GET, null, null, null",
                "/open/3, GET, open.show, null, null",
                "/open/a, GET, null, null, null",
                "/about, GET, about, null, null",
            })
    void aProviderDynamicRouteMatchesTheSameWithAndWithoutTheCache(
            String path,
            RequestMethod method,
            @Nullable String name,
            @Nullable String parameter,
            @Nullable String value,
            @TempDir Path tmp)
            throws Exception {
        try (URLClassLoader loader = compileAppWithDynamicRoutes(tmp)) {
            for (RouteCollection collection :
                    List.of(uncachedCollection(loader), cachedCollection(loader))) {
                var route = new Matcher(collection, new Container()).match(path, method);

                assertEquals(name, route == null ? null : route.getName());
                if (parameter != null) {
                    assertEquals(
                            value,
                            ((DynamicRouteContract) route).getParameter(parameter).getValue());
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = RequestMethod.class,
            names = {"GET", "PUT"})
    void theCacheHoldsTheRegexesThatTheFrameworkBuilds(RequestMethod method, @TempDir Path tmp)
            throws Exception {
        try (URLClassLoader loader = compileAppWithDynamicRoutes(tmp)) {
            // The matcher skips the empty regex that the framework keeps for a path with no
            // placeholder.
            var expected = new HashMap<>(uncachedCollection(loader).getRegexes(method));
            expected.remove("");

            assertEquals(expected, cachedCollection(loader).getRegexes(method));
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "constant-list",
                "other-list-call",
                "constant-parameter",
                "constant-name",
                "constant-optional",
                "constant-capture",
                "unreadable-regex",
                "constant-route-regex",
                "plain-route",
            })
    void aProviderDynamicRouteWithAnUnreadableArgumentHasNoCachedRegex(
            String name, @TempDir Path tmp) throws Exception {
        try (URLClassLoader loader = compileAppWithDynamicRoutes(tmp)) {
            var cached = cachedCollection(loader);

            assertTrue(cached.hasName(name));
            assertFalse(cached.getRegexes(RequestMethod.GET).containsValue(name));
        }
    }

    @Test
    void aProviderDynamicRouteWithNoParameterListKeepsItsConstruction(@TempDir Path tmp)
            throws IOException {
        Path appDir = writeAppWithDynamicRoutes(tmp);
        writeFixture(
                appDir,
                "AppHttpRouteProvider.java",
                """
                package app;

                import io.valkyrja.http.routing.data.DynamicRoute;
                import java.util.List;

                public final class AppHttpRouteProvider {
                    public List<Object> getRoutes() {
                        return List.of(new DynamicRoute("/short/{id}", "short", ""));
                    }
                }
                """);

        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        assertTrue(
                Files.readString(appDir.resolve("data/AppHttpRoutingData.java"))
                        .contains("DynamicRoute(\"/short/{id}\", \"short\", \"\")"));
    }

    private static RouteCollection uncachedCollection(ClassLoader loader) throws Exception {
        var provider =
                (HttpRouteProviderContract)
                        loader.loadClass("app.AppHttpRouteProvider")
                                .getDeclaredConstructor()
                                .newInstance();
        var collection = new RouteCollection();
        for (var route : provider.getRoutes()) {
            if (!route.getPath().startsWith("/unreadable")) {
                collection.add(new Processor().route(route));
            }
        }

        return collection;
    }

    private static RouteCollection cachedCollection(ClassLoader loader) throws Exception {
        var data =
                (HttpRoutingDataContract)
                        loader.loadClass("app.data.AppHttpRoutingData")
                                .getDeclaredConstructor()
                                .newInstance();
        var collection = new RouteCollection();
        collection.setFromData(
                new HttpRoutingData(
                        data.routes(), data.paths(), data.dynamicPaths(), data.regexes()));

        return collection;
    }

    /** Generates the data of an app, then compiles the provider and the generated routing data. */
    private static URLClassLoader compileAppWithDynamicRoutes(Path tmp) throws IOException {
        Path appDir = writeAppWithDynamicRoutes(tmp);
        var original = System.out;
        var output = new ByteArrayOutputStream();
        System.setOut(new PrintStream(output, true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        Path classes = Files.createDirectories(tmp.resolve("classes"));
        int status =
                ToolProvider.getSystemJavaCompiler()
                        .run(
                                null,
                                null,
                                output,
                                "-proc:none",
                                "-classpath",
                                System.getProperty("java.class.path"),
                                "-d",
                                classes.toString(),
                                appDir.resolve("AppHttpRouteProvider.java").toString(),
                                appDir.resolve("data/AppHttpRoutingData.java").toString());
        assertEquals(0, status, () -> output.toString(StandardCharsets.UTF_8));

        return new URLClassLoader(new URL[] {classes.toUri().toURL()});
    }

    private static Path writeAppWithDynamicRoutes(Path tmp) throws IOException {
        Path appDir = Files.createDirectories(tmp.resolve("app"));

        writeFixture(
                appDir,
                "AppConfig.java",
                """
                package app;

                import java.util.List;

                public final class AppConfig {
                    public AppConfig() {
                        this(
                                "app", "ud", "v", "env", true, "UTC", "secret",
                                "app/data", "app.data",
                                List.of(new AppComponentProvider()), List.of());
                    }

                    public AppConfig(
                            String namespace, String userDir, String version, String env,
                            boolean debug, String timezone, String secret, String dataPath,
                            String dataNamespace, List<Object> providers, List<Object> publishers) {}
                }
                """);

        writeFixture(
                appDir,
                "AppComponentProvider.java",
                """
                package app;

                import java.util.List;

                public final class AppComponentProvider {
                    public List<Object> getHttpProviders(Object app) {
                        return List.of(new AppHttpRouteProvider());
                    }
                }
                """);

        writeFixture(
                appDir,
                "AppHttpRouteProvider.java",
                """
                package app;

                import io.valkyrja.container.manager.contract.ContainerContract;
                import io.valkyrja.http.message.enum_.RequestMethod;
                import io.valkyrja.http.message.response.contract.ResponseContract;
                import io.valkyrja.http.routing.constant.Regex;
                import io.valkyrja.http.routing.data.DynamicRoute;
                import io.valkyrja.http.routing.data.Parameter;
                import io.valkyrja.http.routing.data.Route;
                import io.valkyrja.http.routing.data.contract.ParameterContract;
                import io.valkyrja.http.routing.data.contract.RouteContract;
                import io.valkyrja.http.routing.provider.contract.HttpRouteProviderContract;
                import java.util.List;

                public final class AppHttpRouteProvider implements HttpRouteProviderContract {
                    public static final String TEXT = "id";
                    public static final boolean FLAG = true;
                    public static final ParameterContract ID = new Parameter("id", Regex.NUM);
                    public static final List<ParameterContract> IDS = List.of(ID);

                    @Override
                    public List<Class<?>> getControllerClasses() {
                        return List.of();
                    }

                    @Override
                    public List<RouteContract> getRoutes() {
                        return List.of(
                                new DynamicRoute("/users/{id}", "users.show", "",
                                        List.of(new Parameter("id", "\\\\d+")),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/users/{id}", "users.update", "",
                                        List.of(new Parameter("id", Regex.NUM)),
                                        AppHttpRouteProvider::handler,
                                        List.of(RequestMethod.PUT), List.of(), List.of(), List.of(),
                                        List.of(), List.of(), null, null),
                                new DynamicRoute("/posts/{id}", "posts.show", "",
                                        List.of(new Parameter("id", Regex.NUM)),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/pages/{page?}", "pages.index", "",
                                        List.of(new Parameter("page", Regex.NUM, null, true, true,
                                                "1", null)),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/files/{name}", "files.show",
                                        "^\\\\/files\\\\/(?<name>[a-z]+)\\\\.txt$",
                                        List.of(new Parameter("name", "[a-z]+")),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/open/{any}", "open.show", "",
                                        List.of(new Parameter("any", Regex.NUM, null, false, false,
                                                null, null)),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/lines/{text}", "lines.show", "",
                                        List.of(new Parameter("text", "a\\nb")),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/about", "about", "", List.of(),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/unreadable/{id}", "constant-list", "",
                                        AppHttpRouteProvider.IDS, AppHttpRouteProvider::handler),
                                new DynamicRoute("/unreadable/{id}", "other-list-call", "",
                                        List.copyOf(AppHttpRouteProvider.IDS),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/unreadable/{id}", "constant-parameter", "",
                                        List.of(AppHttpRouteProvider.ID),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/unreadable/{id}", "constant-name", "",
                                        List.of(new Parameter(AppHttpRouteProvider.TEXT, "a")),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/unreadable/{id}", "constant-optional", "",
                                        List.of(new Parameter("id", "a", null,
                                                AppHttpRouteProvider.FLAG, true, null, null)),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/unreadable/{id}", "constant-capture", "",
                                        List.of(new Parameter("id", "a", null, false,
                                                AppHttpRouteProvider.FLAG, null, null)),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/unreadable/{id}", "unreadable-regex", "",
                                        List.of(new Parameter("id", "a" + "b")),
                                        AppHttpRouteProvider::handler),
                                new DynamicRoute("/unreadable/{id}", "constant-route-regex",
                                        AppHttpRouteProvider.TEXT,
                                        List.of(new Parameter("id", "a")),
                                        AppHttpRouteProvider::handler),
                                new Route("/unreadable/{id}", "plain-route",
                                        AppHttpRouteProvider::handler));
                    }

                    public static ResponseContract handler(
                            ContainerContract container, RouteContract route) {
                        return null;
                    }
                }
                """);

        return appDir;
    }

    @Test
    void generatesExpectedContainerContent(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        String container =
                Files.readString(appDir.resolve("data").resolve("AppContainerData.java"));

        // The app service provider's publisher must be collected into callbacks().
        assertTrue(
                container.contains("app.AppServiceProvider::publishAppService"),
                () -> "app service publisher missing from callbacks:\n" + container);
    }

    @Test
    void generatesExpectedEventContent(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        String event = Files.readString(appDir.resolve("data").resolve("AppEventData.java"));

        // The listener is keyed by its name, the key the runtime ListenerCollection uses, and
        // every name in it is fully qualified, including AppEvent and AppListener, which the
        // provider's own package declares and so carries no import for.
        assertTrue(
                event.contains(
                        "\"app.event\", new io.valkyrja.event.data.Listener(app.AppEvent.class,"
                                + " \"app.event\", app.AppListener::on)"),
                () -> "provider listener not keyed by its name, or not qualified:\n" + event);
        // A builder chain is keyed by the name the chain applies, not the construction's name.
        assertTrue(
                event.contains(
                        "\"app.renamed\", new io.valkyrja.event.data.Listener(app.AppEvent.class,"
                                + " \"app.chained\", app.AppListener::on)"
                                + ".withName(\"app.renamed\")"),
                () -> "chained provider listener missing:\n" + event);
        // Both listeners are indexed under their event class in the order the provider declares
        // them, which is the order the dispatcher runs them in.
        assertTrue(
                event.contains(
                        "app.AppEvent.class, java.util.stream.Stream.of(\"app.event\","
                                + " \"app.renamed\").collect("),
                () -> "event index missing, or not in declaration order:\n" + event);
        // The index above names every listener it holds, so an annotated listener for the same
        // event would fail that assertion whatever name it carried. sindri reads no listener
        // annotation, because the framework declares none and its collection has no attribute
        // collector, so the cached and the uncached path agree on collecting nothing.
        assertFalse(
                event.contains("app.annotated"),
                () -> "an annotated listener reached the cache:\n" + event);
        assertDoesNotThrow(() -> com.github.javaparser.StaticJavaParser.parse(event));
    }

    @Test
    void generatesExpectedCliRoutingContent(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        String cli = Files.readString(appDir.resolve("data").resolve("AppCliRoutingData.java"));

        // Controller-annotation CLI route.
        assertTrue(
                cli.contains("\"greet\", () -> new io.valkyrja.cli.routing.data.Route(\"greet\","),
                () -> "controller CLI route missing:\n" + cli);
        // Manually-defined provider getRoutes() CLI route, combined and fully qualified.
        assertTrue(
                cli.contains(
                        "\"manual-cli\", () -> new io.valkyrja.cli.routing.data.Route(\"manual-cli\","
                                + " \"Manual\", app.AppCliRouteProvider::run)"),
                () -> "provider CLI route not combined:\n" + cli);
        // Cli must not cache a builder chain. The generated data keys by name, and withName
        // changes the name the runtime keys by.
        assertFalse(
                cli.contains("chained-cli"),
                () -> "a chained Cli route reached the cache:\n" + cli);
        assertDoesNotThrow(() -> com.github.javaparser.StaticJavaParser.parse(cli));
    }

    @Test
    void resolveSourceFromClasspathReturnsEmptyOnIoError() {
        var container = new Container();
        container.setSingleton(OutputFactoryContract.class, new OutputFactory());
        var route = mock(RouteContract.class);
        var command =
                new GenerateDataFromConfigCommand(container, route) {
                    @Override
                    protected String stageSource(java.io.InputStream in)
                            throws java.io.IOException {
                        throw new java.io.IOException("boom");
                    }

                    String resolve(String fqn) {
                        return resolveSourceFromClasspath(fqn);
                    }
                };

        // The resource resolves from the classpath, but staging it to a temp file fails.
        assertEquals("", command.resolve("vendor.FrameworkComponentProvider"));
    }

    @Test
    void resolvesFrameworkProvidersFromClasspath(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        String container =
                Files.readString(appDir.resolve("data").resolve("AppContainerData.java"));

        // The framework component provider lives outside the app namespace and is resolved from the
        // classpath (sources-jar fallback); its publisher must end up in callbacks().
        assertTrue(
                container.contains("vendor.FrameworkServiceProvider::publishFrameworkService"),
                () ->
                        "framework provider publisher missing (classpath resolution failed):\n"
                                + container);
        // ...and a second-level framework provider proves the recursion goes deeper than one level.
        assertTrue(
                container.contains(
                        "vendor.FrameworkNestedServiceProvider::publishFrameworkNestedService"),
                () ->
                        "deeply-nested framework provider publisher missing (recursion too shallow):\n"
                                + container);
    }

    @Test
    void applicationPublishersWinOverTheFrameworkForTheSameService(@TempDir Path tmp)
            throws IOException {
        Path appDir = writeAppOverridingAFrameworkService(tmp);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        String container =
                Files.readString(appDir.resolve("data").resolve("AppContainerData.java"));

        // The application and the framework both publish vendor.FrameworkService. Publishers merge
        // last-wins, and a provider is merged after everything it nests, so the application's entry
        // must be the one that survives. Letting the framework win here silently discards the
        // generated cache the application meant to use.
        assertTrue(
                container.contains("app.AppServiceProvider::publishOverriddenService"),
                () -> "the application publisher lost to the framework's:\n" + container);
        assertFalse(
                container.contains("vendor.FrameworkServiceProvider::publishFrameworkService"),
                () -> "the framework publisher shadowed the application's:\n" + container);
    }

    /** An app whose service provider publishes the very service the framework also publishes. */
    private static Path writeAppOverridingAFrameworkService(Path tmp) throws IOException {
        Path appDir = Files.createDirectories(tmp.resolve("app"));

        writeFixture(
                appDir,
                "AppConfig.java",
                """
                package app;

                import java.util.List;

                public final class AppConfig {
                    public AppConfig() {
                        this(
                                "app", "ud", "v", "env", true, "UTC", "secret",
                                "app/data", "app.data",
                                List.of(new AppComponentProvider()), List.of());
                    }

                    public AppConfig(
                            String namespace, String userDir, String version, String env,
                            boolean debug, String timezone, String secret, String dataPath,
                            String dataNamespace, List<Object> providers, List<Object> publishers) {}
                }
                """);

        writeFixture(
                appDir,
                "AppComponentProvider.java",
                """
                package app;

                import java.util.List;

                public final class AppComponentProvider {
                    public List<Object> getComponentProviders(Object app) {
                        return List.of(new vendor.FrameworkComponentProvider());
                    }

                    public List<Object> getContainerProviders(Object app) {
                        return List.of(new AppServiceProvider());
                    }
                }
                """);

        writeFixture(
                appDir,
                "AppServiceProvider.java",
                """
                package app;

                import java.util.Map;

                public final class AppServiceProvider {
                    public Map<Class<?>, Object> publishers() {
                        return Map.of(
                                vendor.FrameworkService.class,
                                AppServiceProvider::publishOverriddenService);
                    }

                    public static void publishOverriddenService(Object container) {}
                }
                """);

        return appDir;
    }

    @Test
    void registersAProviderAgainWhenTheConfigNamesItAfterTheApplication(@TempDir Path tmp)
            throws IOException {
        Path appDir = writeAppOverridingAFrameworkService(tmp);
        Path config = appDir.resolve("AppConfig.java");
        Files.writeString(
                config,
                Files.readString(config)
                        .replace(
                                "List.of(new AppComponentProvider())",
                                "List.of(new AppComponentProvider(),"
                                        + " new vendor.FrameworkComponentProvider())"));

        command(config.toString()).run(config.toString());

        String container =
                Files.readString(appDir.resolve("data").resolve("AppContainerData.java"));

        // The framework provider registers under the application provider, then again after it, so
        // its publisher is the last one for the service, as it is at run time.
        assertTrue(
                container.contains("vendor.FrameworkServiceProvider::publishFrameworkService"),
                () -> "the repeated framework provider did not register again:\n" + container);
        assertFalse(
                container.contains("app.AppServiceProvider::publishOverriddenService"),
                () -> "the application publisher outlived the later one:\n" + container);
    }

    @Test
    void registersAProviderAgainWhenTwoProvidersNestIt(@TempDir Path tmp) throws IOException {
        Path appDir = writeAppOverridingAFrameworkService(tmp);
        Path config = appDir.resolve("AppConfig.java");
        Files.writeString(
                config,
                Files.readString(config)
                        .replace(
                                "List.of(new AppComponentProvider())",
                                "List.of(new AppComponentProvider(),"
                                        + " new AppOtherComponentProvider())"));
        writeFixture(
                appDir,
                "AppOtherComponentProvider.java",
                """
                package app;

                import java.util.List;

                public final class AppOtherComponentProvider {
                    public List<Object> getComponentProviders(Object app) {
                        return List.of(new vendor.FrameworkComponentProvider());
                    }
                }
                """);

        command(config.toString()).run(config.toString());

        String container =
                Files.readString(appDir.resolve("data").resolve("AppContainerData.java"));

        assertTrue(
                container.contains("vendor.FrameworkServiceProvider::publishFrameworkService"),
                () -> "the provider two parents name did not register again:\n" + container);
    }

    @Test
    void runThrowsForAProviderCycleAndWritesNothing(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        String config = appDir.resolve("AppConfig.java").toString();
        writeFixture(
                appDir,
                "AppNestedComponentProvider.java",
                """
                package app;

                import java.util.List;

                public final class AppNestedComponentProvider {
                    public List<Object> getComponentProviders(Object app) {
                        return List.of(new AppComponentProvider());
                    }
                }
                """);
        var command = command(config);

        var exception = assertThrows(SindriProviderCycleException.class, () -> command.run(config));

        assertEquals(
                "Component provider `AppComponentProvider` names itself through its dependencies:"
                        + " AppComponentProvider -> AppNestedComponentProvider ->"
                        + " AppComponentProvider. The provider list in `"
                        + appDir.resolve("AppNestedComponentProvider.java")
                        + "` closes the cycle.",
                exception.getMessage());
        assertFalse(Files.exists(appDir.resolve("data")));
    }

    @Test
    void runNamesTheSourceOnTheClasspathForACycleInAPackage(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        String config = appDir.resolve("AppConfig.java").toString();
        writeFixture(
                appDir,
                "AppNestedComponentProvider.java",
                """
                package app;

                import java.util.List;

                public final class AppNestedComponentProvider {
                    public List<Object> getComponentProviders(Object app) {
                        return List.of(new vendor.FrameworkCycleComponentProvider());
                    }
                }
                """);
        var command = command(config);

        var exception = assertThrows(SindriProviderCycleException.class, () -> command.run(config));

        assertTrue(
                exception
                        .getMessage()
                        .endsWith(
                                "The provider list in `vendor/FrameworkCycleComponentProvider.java`"
                                        + " closes the cycle."),
                exception::getMessage);
    }

    @Test
    void executeReturnsTheGeneralErrorForAProviderCycle(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        writeFixture(
                appDir,
                "AppNestedComponentProvider.java",
                """
                package app;

                import java.util.List;

                public final class AppNestedComponentProvider {
                    public List<Object> getComponentProviders(Object app) {
                        return List.of(new AppNestedComponentProvider());
                    }
                }
                """);
        var original = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        OutputContract output;
        try {
            output = command(appDir.resolve("AppConfig.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        assertEquals(ExitCode.ERROR, output.getExitCode());
    }

    @Test
    void reportsFailureWhenConfigCannotBeRead(@TempDir Path tmp) {
        var original = System.out;
        var buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            command(tmp.resolve("missing/Nope.java").toString()).execute();
        } finally {
            System.setOut(original);
        }

        assertTrue(buffer.toString(StandardCharsets.UTF_8).contains("Failed"));
    }

    @Test
    void reportsExceptionClassNameWhenMessageIsNull() {
        var container = new Container();
        container.setSingleton(OutputFactoryContract.class, new OutputFactory());
        var route = mock(RouteContract.class);
        var argument = mock(ArgumentParameterContract.class);
        when(route.getArgument("config")).thenReturn(argument);
        when(argument.getFirstValue()).thenReturn("ignored");
        // A thrown exception with a null message exercises the message-null arm of the report.
        var command =
                new GenerateDataFromConfigCommand(container, route) {
                    @Override
                    public void run(String configFilePath) {
                        throw new RuntimeException();
                    }
                };

        var original = System.out;
        var buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            command.execute();
        } finally {
            System.setOut(original);
        }

        assertTrue(
                buffer.toString(StandardCharsets.UTF_8).contains(RuntimeException.class.getName()));
    }

    @Test
    void runThrowsWhenADataFileFailsToWrite(@TempDir Path tmp) throws IOException {
        Path appDir = writeApp(tmp);
        var container = new Container();
        container.setSingleton(OutputFactoryContract.class, new OutputFactory());
        var route = mock(RouteContract.class);
        // The container data generator reports FAILURE, so run() must surface it rather than
        // silently leaving a stale data class on disk.
        var command =
                new GenerateDataFromConfigCommand(container, route) {
                    @Override
                    protected ContainerDataFileGeneratorContract getContainerDataFileGenerator() {
                        var generator = mock(ContainerDataFileGeneratorContract.class);
                        when(generator.generateFile(any(), any(), any(), any()))
                                .thenReturn(GenerateStatus.FAILURE);

                        return generator;
                    }
                };

        assertThrows(
                DataFileWriteException.class,
                () -> command.run(appDir.resolve("AppConfig.java").toString()));
    }
}
