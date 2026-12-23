package dev.exchangehub.app.common;

import org.springframework.stereotype.Component;

/**
 * Why the data loading at start-up failed and how to recover (today: the demo seed), for the integration status of the operator
 * UI: a reviewer does not read logs and would see an empty registry without an explanation (H29). Null while nothing failed.
 */
@Component
public class StartupFailure {

    private volatile String message;

    public void report(String reasonAndRecovery) {
        message = reasonAndRecovery;
    }

    /** @return null unless start-up data loading failed */
    public String message() {
        return message;
    }
}
