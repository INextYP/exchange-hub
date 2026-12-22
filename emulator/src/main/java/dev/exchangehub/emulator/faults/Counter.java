package dev.exchangehub.emulator.faults;

/** The {@code *Next} fault switches: each applies to the next N matching events and then switches itself off. */
public enum Counter {
    LOSE_RESPONSE("loseResponseNext"),
    REJECT_CONTENT("rejectContentNext"),
    DUPLICATE_DELIVERY("duplicateDeliveryNext"),
    REORDER("reorderNext"),
    DROP_RESULT("dropResultNext"),
    RATE_LIMIT("rateLimitNext");

    private final String key;

    Counter(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }
}
