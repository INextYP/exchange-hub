package dev.exchangehub.app.common;

import java.util.UUID;

/** Source of new identifiers (task id = operationKey, attemptId). Random by default; tests may supply a deterministic one. */
@FunctionalInterface
public interface IdGenerator {
    UUID next();
}
