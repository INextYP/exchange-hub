package dev.exchangehub.app.tasks;

import java.math.BigDecimal;
import java.util.UUID;

/** Input of transition T1. {@code contentHash} is computed from the normalized content by the caller of the module. */
public record NewTask(UUID id, UUID initiatorId, String initiatorName, UUID idempotencyKey, String contentHash,
                      OperationType operationType, String reference, BigDecimal amount, String comment) { }
