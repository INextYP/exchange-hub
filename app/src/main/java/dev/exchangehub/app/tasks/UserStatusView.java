package dev.exchangehub.app.tasks;

/**
 * What the initiator sees under a task (spec §4.1, contract {@code UserStatus}); also shown on the operator's card.
 * {@code hint} is the short explanation next to the badge (H21).
 */
public record UserStatusView(String code, String label, String tone, boolean actionRequired, String actionHint,
                             String delayNotice, String reason, String hint) { }
