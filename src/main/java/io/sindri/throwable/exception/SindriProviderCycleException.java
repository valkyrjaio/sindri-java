/*
 * This file is part of the Sindri package.
 *
 * Copyright (c) 2016-present Melech Mizrachi
 *
 * Released under the MIT License. See LICENSE.md for details.
 */

package io.sindri.throwable.exception;

import io.sindri.throwable.exception.abstract_.SindriInvalidArgumentException;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class SindriProviderCycleException extends SindriInvalidArgumentException {

    /**
     * Construct a new exception.
     *
     * @param provider the provider that names itself
     * @param path the providers on the path from the config to the provider
     * @param file the file of the provider whose list closes the cycle
     */
    public SindriProviderCycleException(String provider, List<String> path, String file) {
        super(
                "Component provider `"
                        + getNameWithoutPackage(provider)
                        + "` names itself through its dependencies: "
                        + Stream.concat(path.stream(), Stream.of(provider))
                                .map(SindriProviderCycleException::getNameWithoutPackage)
                                .collect(Collectors.joining(" -> "))
                        + ". The provider list in `"
                        + file
                        + "` closes the cycle.");
    }

    protected static String getNameWithoutPackage(String provider) {
        return provider.substring(provider.lastIndexOf('.') + 1);
    }
}
