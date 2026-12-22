package dev.exchangehub.app.tasks.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the tasks API (contracts/app.openapi.yaml). */
final class TaskDtos {

    private TaskDtos() { }

    record TaskInput(String operationType, String reference, String amount, String comment) { }

    record UserStatus(String code, String label, String tone, boolean actionRequired, String actionHint, String delayNotice, String reason) { }

    record TimelineItem(Instant at, String text) { }

    record TaskView(UUID id, String operationType, String reference, String amount, String comment, String initiator,
                    String state, UserStatus userStatus, boolean attentionRequired, boolean discrepancy,
                    boolean rejectionAcknowledgedByInitiator, boolean rejectionAcknowledgedByOperator,
                    String resultCode, String resultMessage, Instant completedAt, Instant createdAt, Instant updatedAt,
                    long version, List<TimelineItem> timeline) { }

    record SimilarTaskHint(UUID taskId, Instant createdAt, long minutesAgo) { }

    record CreateTaskResponse(TaskView task, boolean replayed, List<SimilarTaskHint> similar) { }

    record TaskPage(List<TaskView> items, int page, int size, long totalElements, int totalPages) { }

    record AcknowledgeRequest(Long expectedVersion) { }
}
