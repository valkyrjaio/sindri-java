/*
 * This file is part of the Sindri package.
 *
 * Copyright (c) 2016-present Melech Mizrachi
 *
 * Released under the MIT License. See LICENSE.md for details.
 */

package io.sindri.ast.data.result;

import java.util.ArrayList;
import java.util.List;

public record ComponentProviderResult(
        List<String> componentProviders,
        List<String> serviceProviders,
        List<String> listenerProviders,
        List<String> cliRouteProviders,
        List<String> httpRouteProviders,
        List<String> grpcRouteProviders) {

    public ComponentProviderResult() {
        this(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    public ComponentProviderResult merge(ComponentProviderResult other) {
        return new ComponentProviderResult(
                append(componentProviders, other.componentProviders),
                append(serviceProviders, other.serviceProviders),
                append(listenerProviders, other.listenerProviders),
                append(cliRouteProviders, other.cliRouteProviders),
                append(httpRouteProviders, other.httpRouteProviders),
                append(grpcRouteProviders, other.grpcRouteProviders));
    }

    private static List<String> append(List<String> a, List<String> b) {
        List<String> list = new ArrayList<>(a);
        list.addAll(b);
        return list;
    }
}
