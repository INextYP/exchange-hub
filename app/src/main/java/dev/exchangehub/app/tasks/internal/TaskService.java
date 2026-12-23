package dev.exchangehub.app.tasks.internal;

import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.IdGenerator;
import dev.exchangehub.app.identity.CurrentUser;
import dev.exchangehub.app.identity.Role;
import dev.exchangehub.app.tasks.NewTask;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskState;
import dev.exchangehub.app.tasks.TaskStateMachine;
import dev.exchangehub.app.tasks.TaskTransition;
import dev.exchangehub.app.tasks.TransitionRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Initiator-facing use cases: idempotent creation (D01), similar-task hint, registry, acknowledgement (T18). */
@Service
public class TaskService {

    record Created(Task task, boolean replayed, List<TaskDtos.SimilarTaskHint> similar) { }

    record Filter(List<TaskState> states, String operationType, String initiator, boolean actionRequired,
                  Boolean attentionRequired, Boolean discrepancy, String q, Instant createdFrom, Instant createdTo, String sort) { }

    static final long COUNT_CAP = 1000;

    private static final Map<String, String> SORTS = Map.of(
            "createdAt,desc", "t.created_at desc", "createdAt,asc", "t.created_at asc", "updatedAt,desc", "t.updated_at desc");

    private final TaskRepository repo;
    private final TaskStateMachine machine;
    private final AuditLog audit;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final IdempotencyProperties props;
    private final IdGenerator ids;

    TaskService(TaskRepository repo, TaskStateMachine machine, AuditLog audit, JdbcClient jdbc, Clock clock, IdempotencyProperties props, IdGenerator ids) {
        this.ids = ids;
        this.repo = repo;
        this.machine = machine;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
        this.props = props;
    }

    /**
     * Same key + same content → the existing task (replayed); same key + other content → 422; otherwise a new task.
     * Concurrency is handled by the unique constraint ({@code ON CONFLICT DO NOTHING}), not by a prior lookup.
     */
    @Transactional
    Created create(CurrentUser user, UUID key, TaskDtos.TaskInput input) {
        TaskContent content = TaskContent.of(input);
        String hash = content.hash();
        List<TaskDtos.SimilarTaskHint> similar = similar(user.id(), hash, null);
        var created = machine.create(new NewTask(ids.next(), user.id(), user.username(), key, hash,
                content.type(), content.reference(), content.amount(), content.comment()));
        if (created.isPresent()) {
            return new Created(created.get(), false, similar);
        }
        Task existing = repo.findByKey(user.id(), key).orElseThrow();
        if (!existing.contentHash().equals(hash)) {
            throw ApiException.unprocessable("IDEMPOTENCY_KEY_REUSED",
                    "This form was already submitted with different data; open the form again");
        }
        return new Created(existing, true, similar(user.id(), hash, existing.id()));
    }

    @Transactional(readOnly = true)
    List<TaskDtos.SimilarTaskHint> similar(CurrentUser user, TaskDtos.TaskInput input) {
        return similar(user.id(), TaskContent.of(input).hash(), null);
    }

    private List<TaskDtos.SimilarTaskHint> similar(UUID initiatorId, String hash, UUID except) {
        Instant now = clock.instant();
        return jdbc.sql("""
                        select id, created_at from tasks
                        where initiator_id = :i and content_hash = :h and created_at >= :since and (cast(:except as uuid) is null or id <> :except)
                        order by created_at desc limit 5""")
                .param("i", initiatorId).param("h", hash).param("since", TaskRepository.ts(now.minus(props.similarWindow())))
                .param("except", except)
                .query((rs, n) -> {
                    Instant at = rs.getObject("created_at", java.time.OffsetDateTime.class).toInstant();
                    return new TaskDtos.SimilarTaskHint(rs.getObject("id", UUID.class), at, Duration.between(at, now).toMinutes());
                }).list();
    }

    /**
     * A task owned by the named initiator but created by someone else (the demo scenario button, H22): fresh idempotency
     * key, same validation, audit and outbox as the initiator's own request; the creation audit entry names {@code actor}
     * and the scenario. The caller is responsible for who may ask.
     */
    @Transactional
    public Task createOnBehalf(String ownerUsername, String actor, String demoScenario, String operationType, String reference,
                               String amount, String comment) {
        var owner = jdbc.sql("select id from users where username = :u").param("u", ownerUsername)
                .query((rs, n) -> rs.getObject("id", UUID.class))
                .optional().orElseThrow(() -> ApiException.notFound("User " + ownerUsername + " does not exist"));
        TaskContent content = TaskContent.of(new TaskDtos.TaskInput(operationType, reference, amount, comment));
        return machine.create(new NewTask(ids.next(), owner, ownerUsername, ids.next(), content.hash(), content.type(),
                content.reference(), content.amount(), content.comment(), actor, demoScenario)).orElseThrow();
    }

    /** An initiator's foreign task looks nonexistent (404, spec §2). */
    @Transactional(readOnly = true)
    Task get(CurrentUser user, UUID id) {
        Task t = repo.find(id).orElseThrow(() -> ApiException.notFound("Task not found"));
        if (user.role() == Role.INITIATOR && !t.initiatorId().equals(user.id())) {
            throw ApiException.notFound("Task not found");
        }
        return t;
    }

    @Transactional
    Task acknowledge(CurrentUser user, UUID id, Long expectedVersion) {
        if (expectedVersion == null) {
            throw ApiException.malformed("expectedVersion is required");
        }
        get(user, id); // 404 for someone else's task
        return machine.fire(id, TaskTransition.REJECTION_ACKNOWLEDGED_BY_INITIATOR,
                TransitionRequest.by(user.username()).expectedVersion(expectedVersion));
    }

    List<TaskDtos.TimelineItem> timeline(UUID id) {
        return UserStatusMapper.timeline(audit.forTask(id));
    }

    @Transactional(readOnly = true)
    TaskDtos.TaskPage list(CurrentUser user, Filter f, int page, int size) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        Map<String, Object> p = new HashMap<>();
        if (user.role() == Role.INITIATOR) {
            where.append(" and t.initiator_id = :me");
            p.put("me", user.id());
        } else if (f.initiator() != null && !f.initiator().isBlank()) {
            where.append(" and u.username = :initiator");
            p.put("initiator", f.initiator());
        }
        if (f.states() != null && !f.states().isEmpty()) {
            where.append(" and t.state in (:states)");
            p.put("states", f.states().stream().map(Enum::name).toList());
        }
        if (f.operationType() != null) {
            where.append(" and t.operation_type = :type");
            p.put("type", f.operationType());
        }
        if (f.actionRequired()) {
            where.append(" and t.state = 'REJECTED' and not t.rejection_ack_by_initiator");
        }
        if (f.attentionRequired() != null) {
            where.append(" and t.attention_required = :attention");
            p.put("attention", f.attentionRequired());
        }
        if (f.discrepancy() != null) {
            where.append(" and t.discrepancy = :discrepancy");
            p.put("discrepancy", f.discrepancy());
        }
        if (f.q() != null && !f.q().isBlank()) {
            where.append(" and t.reference like :q escape '\\'");
            p.put("q", f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        if (f.createdFrom() != null) {
            where.append(" and t.created_at >= :from");
            p.put("from", TaskRepository.ts(f.createdFrom()));
        }
        if (f.createdTo() != null) {
            where.append(" and t.created_at <= :to");
            p.put("to", TaskRepository.ts(f.createdTo()));
        }
        String order = SORTS.get(f.sort() == null ? "createdAt,desc" : f.sort());
        if (order == null) {
            throw ApiException.malformed("unknown sort");
        }
        String from = " from tasks t join users u on u.id = t.initiator_id" + where;
        // No exact count over big lists (PR8, docs/performance.md): count at most max(COUNT_CAP, offset + size + 1) rows. Below the
        // cap the number is exact; at the cap it is a lower bound ("at least"), and there is always a next page.
        long cap = Math.max(COUNT_CAP, (long) page * size + size + 1);
        long total = jdbc.sql("select count(*) from (select 1" + from + " limit :cap) c").params(p).param("cap", cap).query(Long.class).single();
        boolean exact = total < cap;
        List<Task> items = new ArrayList<>(jdbc.sql(TaskRepository.SELECT + where + " order by " + order + ", t.id limit :limit offset :offset")
                .params(p).param("limit", size).param("offset", (long) page * size)
                .query(TaskRepository::map).list());
        return new TaskDtos.TaskPage(items.stream().map(t -> TaskController.view(t, List.of())).toList(), page, size, total, exact,
                (int) ((total + size - 1) / size));
    }
}
