package dev.exchangehub.app.dispatch;

import java.time.Instant;
import java.util.UUID;

/** One HTTP attempt as shown in the history of a task (contract {@code Attempt}). {@code kind}: SUBMIT or STATUS_CHECK. */
public record AttemptRecord(UUID attemptId, String kind, String trigger, String actor, Instant startedAt, Instant finishedAt,
                            Long durationMs, Integer httpStatus, String outcome, String errorClass, String errorDetail,
                            Instant nextAttemptAt) { }
