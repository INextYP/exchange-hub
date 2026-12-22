package dev.exchangehub.app.dispatch;

/** How many attempts a task has had and the error of the latest one (null when it had none); for list screens. */
public record AttemptSummary(int count, String lastError) { }
