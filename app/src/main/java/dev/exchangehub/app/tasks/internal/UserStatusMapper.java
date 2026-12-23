package dev.exchangehub.app.tasks.internal;

import dev.exchangehub.app.audit.AuditRecord;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskState;
import dev.exchangehub.app.tasks.UserStatusView;
import java.util.ArrayList;
import java.util.List;

/** Plain-language statuses for the initiator (D02, spec §4.1): receipt is never shown as completion. */
public final class UserStatusMapper {

    static final String DELAY_NOTICE = "Есть задержка связи, оператор в курсе. Ничего делать не нужно";

    static final String ACCEPTED_HINT =
            "Внешняя система получила задание, ждём результат. «Выполнено» появится, когда придёт результат.";

    private UserStatusMapper() { }

    public static UserStatusView of(Task t) {
        String delay = t.attentionRequired() && !t.state().isFinal() && t.state() != TaskState.CLOSED_MANUALLY ? DELAY_NOTICE : null;
        return switch (t.state()) {
            case PENDING_DISPATCH, OUTCOME_UNKNOWN ->
                    new UserStatusView("SENDING", "Отправляется", "neutral", false, null, delay, null, null);
            case ACCEPTED ->
                    new UserStatusView("ACCEPTED_BY_EXTERNAL", "Принято внешней системой", "info", false, null, delay, null, ACCEPTED_HINT);
            case COMPLETED ->
                    new UserStatusView("COMPLETED", "Выполнено", "success", false, null, null, null, null);
            case REJECTED -> new UserStatusView("ACTION_REQUIRED", "Не выполнено — нужно ваше действие", "danger",
                    !t.rejectionAckByInitiator(),
                    t.rejectionAckByInitiator() ? null : "Создайте новое задание по образцу или примите отказ к сведению",
                    null, t.rejectionReason(), null);
            case CLOSED_MANUALLY -> new UserStatusView("CLOSED_UNCONFIRMED", "Закрыто оператором, не подтверждено", "warning",
                    false, null, null, t.closeReason(), null);
        };
    }

    /** Milestones without technical details: only entries where the state changed. */
    static List<TaskDtos.TimelineItem> timeline(List<AuditRecord> trail) {
        List<TaskDtos.TimelineItem> out = new ArrayList<>();
        for (AuditRecord r : trail) {
            if (r.toState() == null || r.toState().equals(r.fromState())) {
                continue;
            }
            String text = switch (TaskState.valueOf(r.toState())) {
                case PENDING_DISPATCH -> r.fromState() == null ? "Задание создано" : "Отправка будет повторена";
                case OUTCOME_UNKNOWN -> "Идёт уточнение результата отправки";
                case ACCEPTED -> "Принято внешней системой";
                case COMPLETED -> "Выполнено";
                case REJECTED -> "Не выполнено";
                case CLOSED_MANUALLY -> "Закрыто оператором, не подтверждено";
            };
            out.add(new TaskDtos.TimelineItem(r.at(), text));
        }
        return out;
    }
}
