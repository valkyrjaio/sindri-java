/*
 * This file is part of the Sindri package.
 *
 * Copyright (c) 2016-present Melech Mizrachi
 *
 * Released under the MIT License. See LICENSE.md for details.
 */

package io.sindri.tests.unit.throwable.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.sindri.throwable.exception.SindriProviderCycleException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Test the {@link SindriProviderCycleException}. */
final class SindriProviderCycleExceptionTest {

    @Test
    void theMessageNamesTheProviderAndThePathWithoutTheirPackagesAndTheFile() {
        var exception =
                new SindriProviderCycleException("app.A", List.of("app.A", "B"), "/app/B.java");

        assertEquals(
                "Component provider `A` names itself through its dependencies: A -> B -> A."
                        + " The provider list in `/app/B.java` closes the cycle.",
                exception.getMessage());
    }
}
