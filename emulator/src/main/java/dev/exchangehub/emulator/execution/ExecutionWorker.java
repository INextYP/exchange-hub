package dev.exchangehub.emulator.execution;

import org.springframework.stereotype.Component;

/**
 * Executes due operations from the persistent execution queue, at most once per operationKey (spec §6.2).
 * Called by the scheduler in production and directly by tests.
 *
 * <p>Phase 2 skeleton: not implemented yet.
 */
@Component
public class ExecutionWorker {

    /** @return number of operations executed in this pass */
    public int runOnce() {
        return 0;
    }
}
