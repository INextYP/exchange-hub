package dev.exchangehub.app.demo;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure generator of the demo fixture (spec §11): rows for the app database (as column maps, one list per table) and the
 * operations for the emulator, consistent with each other. No I/O, no clock of its own ({@code now} is passed in), and a
 * fixed random seed: the same {@code n} and {@code now} give the same data, and task ids are derived from the index, so a seed
 * that was interrupted after the emulator part can be repeated (the emulator ignores keys it already has).
 *
 * <p>The mix: mostly COMPLETED, some REJECTED (a failed execution, or refused at submission), a few CLOSED_MANUALLY, about
 * 2 percent unfinished, and nine deliberate discrepancies for the reconciliation (references {@code RECON-*}), see
 * {@link #DELIBERATE}. Known limitation: the emulator's seed endpoint does not take message ids, so the ids of the seeded
 * inbound messages in the app are the app's own and differ from those in the emulator's message log.
 *
 * <p>The deliberate discrepancies include an artificial state: ACCEPTED tasks with no active result-timeout status check. A running
 * system cannot reach it (after acceptance there is always such a check); it is built on purpose so that the reconciliation has
 * something to find that the dispatcher would otherwise repair on its own.
 */
final class SeedPlanner {

    /** Reconciliation items a run over the seed must find, by reference prefix: 3 result not received, 4 missing, 2 closed but executed. */
    static final int DELIBERATE = 9;
    /** Below this size the deliberate discrepancies are left out (a tiny seed would be mostly discrepancies). */
    static final int MIN_FOR_DELIBERATE = 60;

    record User(UUID id, String username) { }

    /** Everything to write: app tables by name and the emulator operations. */
    static final class Plan {
        final Map<String, List<Map<String, Object>>> rows = new LinkedHashMap<>();
        final List<Map<String, Object>> auditRows = new ArrayList<>();
        final List<Map<String, Object>> emulatorOperations = new ArrayList<>();
        int tasks;

        List<Map<String, Object>> table(String name) {
            return rows.computeIfAbsent(name, k -> new ArrayList<>());
        }
    }

    static final List<String> TASK_COLS = List.of("id", "initiator_id", "idempotency_key", "content_hash", "operation_type", "reference", "amount", "comment",
            "state", "version", "attention_required", "attention_since", "discrepancy", "rejection_ack_by_initiator", "rejection_ack_by_operator",
            "last_sequence", "first_attempt_at", "accepted_at", "completed_at", "result_outcome", "result_code", "result_message", "rejection_reason",
            "close_reason", "closed_by", "closed_at", "external_verdict", "external_result_outcome", "external_result_code", "external_result_received_at",
            "confirmed_after_manual_close", "demo_scenario", "created_at", "updated_at");
    static final List<String> OUTBOX_COLS = List.of("id", "task_id", "kind", "state", "trigger", "attempts", "consecutive_failures", "next_attempt_at",
            "lease_until", "lease_owner", "last_error", "version", "created_at", "updated_at");
    static final List<String> ATTEMPT_COLS = List.of("id", "task_id", "outbox_id", "kind", "trigger", "actor", "started_at", "finished_at", "duration_ms",
            "http_status", "outcome", "error_class", "error_detail", "next_attempt_at");
    static final List<String> INBOUND_COLS = List.of("id", "received_at", "raw_body", "content_type", "headers", "status", "message_id", "operation_key",
            "task_id", "sequence", "kind", "outcome", "decision", "decision_note", "quarantine_reason", "quarantine_detail", "resolved_by", "resolved_at",
            "resolution_comment", "processed_at", "process_attempts", "next_process_at");
    static final List<String> PROCESSED_COLS = List.of("message_id", "operation_key", "sequence", "source", "inbound_id", "decision", "processed_at");
    static final List<String> AUDIT_COLS = List.of("at", "actor", "action", "task_id", "from_state", "to_state", "reason", "attempt_id", "message_id", "details");

    private enum Kind {
        COMPLETED, REJECTED_FAILED, REJECTED_SUBMIT, CLOSED_NOT_FOUND, CLOSED_FAILED_RESULT,
        INFLIGHT_ACCEPTED, INFLIGHT_PENDING, INFLIGHT_UNKNOWN,
        D_NORESULT_OK, D_NORESULT_FAILED, D_MISSING_ACCEPTED, D_MISSING_DONE, D_CLOSED_EXEC
    }

    private static final String DISPATCHER = "system:dispatcher";
    private static final String INBOUND = "system:inbound";
    private static final String OPERATOR = "operator1";
    private static final List<String> CLOSE_REASONS = List.of("Клиент отказался от операции, проверено по телефону",
            "Внешняя система не отвечает уже давно, закрываем вручную", "Дубль заявки, исполнена другим заданием",
            "По согласованию с руководителем, повторно создадим позже");
    private static final List<String> COMMENTS = List.of("Срочно", "По запросу клиента", "Заявка из отделения", "Повторное обращение", "Проверить реквизиты");

    private final Random rnd;
    private final Instant now;
    private final List<User> initiators;
    private final byte[] secret;
    private final Plan plan = new Plan();

    private SeedPlanner(Instant now, List<User> initiators, String hmacSecret, Random rnd) {
        this.rnd = rnd;
        this.now = now;
        this.initiators = initiators;
        this.secret = hmacSecret.getBytes(StandardCharsets.UTF_8);
    }

    /** @param random the source of every choice; give it a fixed seed and the same {@code n} and {@code now} give the same data */
    static Plan plan(int n, Instant now, List<User> initiators, String hmacSecret, Random random) {
        SeedPlanner p = new SeedPlanner(now, initiators, hmacSecret, random);
        p.build(n);
        return p.plan;
    }

    // ---- composition ---------------------------------------------------------------------------------------------

    private void build(int n) {
        List<Kind> kinds = new ArrayList<>();
        boolean deliberate = n >= MIN_FOR_DELIBERATE;
        if (deliberate) {
            kinds.addAll(List.of(Kind.D_NORESULT_OK, Kind.D_NORESULT_OK, Kind.D_NORESULT_FAILED, Kind.D_MISSING_ACCEPTED, Kind.D_MISSING_ACCEPTED,
                    Kind.D_MISSING_DONE, Kind.D_MISSING_DONE, Kind.D_CLOSED_EXEC, Kind.D_CLOSED_EXEC));
        }
        int unfinished = Math.max(0, (int) Math.round(n * 0.02) - (deliberate ? 5 : 0)); // 5 of the deliberate ones are not final
        int pending = unfinished / 4;
        int unknown = unfinished / 4;
        add(kinds, Kind.INFLIGHT_PENDING, pending);
        add(kinds, Kind.INFLIGHT_UNKNOWN, unknown);
        add(kinds, Kind.INFLIGHT_ACCEPTED, unfinished - pending - unknown);
        int rest = Math.max(0, n - kinds.size());
        int closed = (int) Math.round(rest * 0.03);
        int failed = (int) Math.round(rest * 0.04);
        int refused = (int) Math.round(rest * 0.03);
        add(kinds, Kind.CLOSED_NOT_FOUND, closed - closed / 3);
        add(kinds, Kind.CLOSED_FAILED_RESULT, closed / 3);
        add(kinds, Kind.REJECTED_FAILED, failed);
        add(kinds, Kind.REJECTED_SUBMIT, refused);
        add(kinds, Kind.COMPLETED, n - kinds.size());
        Collections.shuffle(kinds, rnd);

        int[] number = new int[Kind.values().length];
        for (int i = 0; i < kinds.size(); i++) {
            Kind k = kinds.get(i);
            number[k.ordinal()]++;
            task(i, k, number[k.ordinal()]);
        }
        plan.tasks = kinds.size();
        if (deliberate) {
            quarantine();
        }
        plan.auditRows.sort((a, b) -> ((Instant) a.get("at")).compareTo((Instant) b.get("at"))); // ids grow with time
    }

    private static void add(List<Kind> kinds, Kind k, int count) {
        for (int i = 0; i < count; i++) {
            kinds.add(k);
        }
    }

    // ---- one task --------------------------------------------------------------------------------------------------

    /** The task being built: its row plus the facts the later steps need. */
    private final class T {
        final Map<String, Object> row = blank(TASK_COLS);
        final UUID id;
        final User initiator;
        final String type;
        final String reference;
        final BigDecimal amount;
        final String comment;
        final Instant created;
        int version;
        Instant accepted;
        Instant attemptStart;
        UUID submitOutbox;

        T(int index, Kind kind, int no, Instant created, boolean failing) {
            this.id = UUID.nameUUIDFromBytes(("exchange-hub-demo-seed:" + index).getBytes(StandardCharsets.UTF_8));
            this.initiator = rnd.nextDouble() < 0.6 ? initiators.get(0) : initiators.get(initiators.size() - 1);
            double r = rnd.nextDouble();
            this.type = failing ? "ISSUE_CERTIFICATE" : r < 0.5 ? "ISSUE_CERTIFICATE" : r < 0.8 ? "UPDATE_ADDRESS" : "CLOSE_CONTRACT";
            String prefix = type.equals("ISSUE_CERTIFICATE") ? "CERT" : type.equals("UPDATE_ADDRESS") ? "ADDR" : "CNTR";
            this.reference = kind.name().startsWith("D_") ? "RECON-" + kind.name().substring(2).replace('_', '-') + "-" + no
                    : String.format("%s-%06d", prefix, 100000 + index);
            this.amount = failing ? BigDecimal.valueOf(1_000_001L + rnd.nextInt(8_000_000)).setScale(2)
                    : type.equals("ISSUE_CERTIFICATE") ? BigDecimal.valueOf(1000 + rnd.nextInt(499_000), 2) : null;
            this.comment = rnd.nextDouble() < 0.25 ? COMMENTS.get(rnd.nextInt(COMMENTS.size())) : null;
            this.created = created;
            row.put("id", id);
            row.put("initiator_id", initiator.id());
            row.put("idempotency_key", uuid());
            row.put("content_hash", hash(type, reference, amount, comment));
            row.put("operation_type", type);
            row.put("reference", reference);
            row.put("amount", amount);
            row.put("comment", comment);
            row.put("attention_required", false);
            row.put("discrepancy", false);
            row.put("rejection_ack_by_initiator", false);
            row.put("rejection_ack_by_operator", false);
            row.put("confirmed_after_manual_close", false);
            row.put("created_at", created);
            row.put("updated_at", created);
            audit(created, initiator.username(), "CREATED", id, null, "PENDING_DISPATCH", null, null, null,
                    Map.of("transition", "T1", "operationType", type, "reference", reference));
        }

        void state(String s, Instant at) {
            row.put("state", s);
            row.put("updated_at", at);
        }
    }

    private void task(int index, Kind kind, int no) {
        boolean failing = kind == Kind.REJECTED_FAILED || kind == Kind.CLOSED_FAILED_RESULT || kind == Kind.D_NORESULT_FAILED;
        boolean recent = kind.name().startsWith("D_");
        Instant created = switch (kind) {
            case INFLIGHT_PENDING -> now.minusSeconds(10 + rnd.nextInt(110));
            case INFLIGHT_UNKNOWN -> now.minusSeconds(120 + rnd.nextInt(480));
            case INFLIGHT_ACCEPTED -> now.minusSeconds(180 + rnd.nextInt(1000));
            default -> recent ? now.minusSeconds(2 * 3600 + rnd.nextInt(8 * 3600))
                    : now.minusSeconds(600 + (long) (rnd.nextDouble() * (Duration.ofDays(60).toSeconds() - 600)));
        };
        T t = new T(index, kind, no, created, failing);
        switch (kind) {
            case COMPLETED, D_MISSING_DONE -> completed(t, kind == Kind.D_MISSING_DONE);
            case REJECTED_FAILED -> rejectedFailed(t);
            case REJECTED_SUBMIT -> rejectedAtSubmit(t);
            case CLOSED_NOT_FOUND -> closedNotFound(t);
            case CLOSED_FAILED_RESULT -> closedFailedResult(t);
            case INFLIGHT_PENDING -> inflightPending(t);
            case INFLIGHT_UNKNOWN -> inflightUnknown(t);
            case INFLIGHT_ACCEPTED -> inflightAccepted(t);
            case D_NORESULT_OK, D_NORESULT_FAILED -> noResult(t, kind == Kind.D_NORESULT_FAILED);
            case D_MISSING_ACCEPTED -> missingAccepted(t);
            case D_CLOSED_EXEC -> closedExecuted(t);
        }
        t.row.put("version", (long) t.version);
        plan.table("tasks").add(t.row);
    }

    /** T1 .. T2 (or T4, T6; or a transient failure before): the task is ACCEPTED. */
    private void acceptedFlow(T t, boolean allowOddities) {
        t.attemptStart = t.created.plusMillis(150 + rnd.nextInt(700));
        t.submitOutbox = uuid();
        double r = allowOddities ? rnd.nextDouble() : 1.0;
        int attempts = 1;
        Instant at = t.attemptStart;
        UUID accept;
        if (r < 0.03) { // the response was lost: outcome unknown, then a status check found the operation
            UUID lost = attempt(t, t.submitOutbox, "SUBMIT", "AUTO", at, 5000, null, "OUTCOME_UNKNOWN", "READ_TIMEOUT", "no answer within the read timeout");
            Instant unknownAt = at.plusSeconds(5);
            audit(unknownAt, DISPATCHER, "OUTCOME_BECAME_UNKNOWN", t.id, "PENDING_DISPATCH", "OUTCOME_UNKNOWN", null, lost, null, Map.of("transition", "T4", "version", 1));
            UUID checkOutbox = uuid();
            at = unknownAt.plusSeconds(2);
            accept = attempt(t, checkOutbox, "STATUS_CHECK", "AUTO", at, 60, 200, "FOUND", null, null);
            outbox(t.id, checkOutbox, "STATUS_CHECK", "DONE", "AUTO", 1, 0, at, t.created, at.plusMillis(60));
            t.accepted = at.plusMillis(60);
            audit(t.accepted, DISPATCHER, "ACCEPTANCE_CONFIRMED", t.id, "OUTCOME_UNKNOWN", "ACCEPTED", null, accept, null, Map.of("transition", "T6", "version", 2));
            t.version = 2;
        } else {
            if (r < 0.13) { // a transient failure first
                attempt(t, t.submitOutbox, "SUBMIT", "AUTO", at, 40, 503, "TRANSIENT_ERROR", "HTTP_503", "external system unavailable");
                at = at.plusSeconds(2);
                attempts = 2;
            }
            accept = attempt(t, t.submitOutbox, "SUBMIT", "AUTO", at, 80, 201, "ACCEPTED", null, null);
            t.accepted = at.plusMillis(80);
            audit(t.accepted, DISPATCHER, "SUBMIT_ACCEPTED", t.id, "PENDING_DISPATCH", "ACCEPTED", null, accept, null, Map.of("transition", "T2", "version", 1));
            t.version = 1;
        }
        outbox(t.id, t.submitOutbox, "SUBMIT", "DONE", "AUTO", attempts, 0, t.created, t.created, t.accepted);
        t.row.put("first_attempt_at", t.attemptStart);
        t.row.put("accepted_at", t.accepted);
        t.state("ACCEPTED", t.accepted);
    }

    private void progress(T t) {
        Instant at = t.accepted.plusMillis(120 + rnd.nextInt(300));
        UUID m = message(t, 1, "PROGRESS", null, null, "accepted", at, "APPLIED", null);
        audit(at, INBOUND, "PROGRESS_REPEATED", t.id, "ACCEPTED", "ACCEPTED", null, null, m, Map.of("transition", "T10a", "sequence", 1));
        t.row.put("last_sequence", 1);
        t.row.put("updated_at", at);
    }

    private void completed(T t, boolean unknownToExternal) {
        acceptedFlow(t, true);
        progress(t);
        Instant done = t.accepted.plusSeconds(1 + rnd.nextInt(30));
        String code = String.format("CERT-%06d", rnd.nextInt(1_000_000));
        UUID m = message(t, 2, "RESULT", "SUCCEEDED", code, "executed", done, "APPLIED", null);
        if (rnd.nextDouble() < 0.02) { // the emulator delivered it twice (D04)
            message(t, m, 2, "RESULT", "SUCCEEDED", code, "executed", done.plusMillis(60), "DUPLICATE", "проигнорировано: дубль");
        }
        audit(done, INBOUND, "RESULT_SUCCEEDED", t.id, "ACCEPTED", "COMPLETED", null, null, m,
                Map.of("transition", "T8", "sequence", 2, "resultOutcome", "SUCCEEDED", "resultCode", code));
        t.version++;
        t.row.put("last_sequence", 2);
        t.row.put("completed_at", done);
        t.row.put("result_outcome", "SUCCEEDED");
        t.row.put("result_code", code);
        t.row.put("result_message", "executed");
        t.state("COMPLETED", done);
        outbox(t.id, uuid(), "STATUS_CHECK", "CANCELLED", "RESULT_TIMEOUT", 0, 0, t.accepted.plus(Duration.ofMinutes(10)), t.accepted, done);
        if (!unknownToExternal) {
            emulator(t, "COMPLETED", done, code);
        }
    }

    private void rejectedFailed(T t) {
        acceptedFlow(t, true);
        progress(t);
        Instant done = t.accepted.plusSeconds(1 + rnd.nextInt(20));
        UUID m = message(t, 2, "RESULT", "FAILED", "AMOUNT_LIMIT_EXCEEDED", "Amount limit exceeded", done, "APPLIED", null);
        audit(done, INBOUND, "RESULT_FAILED", t.id, "ACCEPTED", "REJECTED", null, null, m,
                Map.of("transition", "T9", "sequence", 2, "resultOutcome", "FAILED", "resultCode", "AMOUNT_LIMIT_EXCEEDED"));
        t.version++;
        t.row.put("last_sequence", 2);
        t.row.put("result_outcome", "FAILED");
        t.row.put("result_code", "AMOUNT_LIMIT_EXCEEDED");
        t.row.put("result_message", "Amount limit exceeded");
        t.row.put("rejection_reason", "Amount limit exceeded");
        t.state("REJECTED", done);
        outbox(t.id, uuid(), "STATUS_CHECK", "CANCELLED", "RESULT_TIMEOUT", 0, 0, t.accepted.plus(Duration.ofMinutes(10)), t.accepted, done);
        acknowledgements(t, done);
        emulator(t, "FAILED", done, "AMOUNT_LIMIT_EXCEEDED");
    }

    private void rejectedAtSubmit(T t) {
        t.attemptStart = t.created.plusMillis(150 + rnd.nextInt(700));
        UUID ob = uuid();
        UUID a = attempt(t, ob, "SUBMIT", "AUTO", t.attemptStart, 60, 422, "PERMANENT_ERROR", "CONTENT_REJECTED", "the external system refused the content");
        Instant at = t.attemptStart.plusMillis(60);
        outbox(t.id, ob, "SUBMIT", "DONE", "AUTO", 1, 0, t.created, t.created, at);
        audit(at, DISPATCHER, "SUBMIT_REJECTED", t.id, "PENDING_DISPATCH", "REJECTED", "CONTENT_REJECTED", a, null, Map.of("transition", "T7", "version", 1));
        t.version = 1;
        t.row.put("first_attempt_at", t.attemptStart);
        t.row.put("result_code", "CONTENT_REJECTED");
        t.row.put("rejection_reason", "Content rejected by the external system");
        t.state("REJECTED", at);
        acknowledgements(t, at);
    }

    /** T18 / T20: some rejections were already acknowledged by the initiator and the operator. */
    private void acknowledgements(T t, Instant after) {
        Instant at = after;
        long room = Math.max(60, Duration.between(after, now).toSeconds() - 5);
        if (rnd.nextDouble() < 0.5) {
            at = after.plusSeconds(30 + (long) (rnd.nextDouble() * Math.min(room, 2 * 86400)));
            at = at.isAfter(now) ? now.minusSeconds(1) : at;
            audit(at, t.initiator.username(), "REJECTION_ACKNOWLEDGED_BY_INITIATOR", t.id, "REJECTED", "REJECTED", null, null, null, Map.of("transition", "T18"));
            t.row.put("rejection_ack_by_initiator", true);
            t.version++;
        }
        if (rnd.nextDouble() < 0.3) {
            Instant op = at.plusSeconds(60);
            at = op.isAfter(now) ? now.minusSeconds(1) : op;
            audit(at, OPERATOR, "REJECTION_ACKNOWLEDGED_BY_OPERATOR", t.id, "REJECTED", "REJECTED", null, null, null, Map.of("transition", "T20"));
            t.row.put("rejection_ack_by_operator", true);
            t.version++;
        }
        t.row.put("updated_at", at);
    }

    private void closedNotFound(T t) {
        t.attemptStart = t.created.plusMillis(150 + rnd.nextInt(700));
        t.submitOutbox = uuid();
        UUID lost = attempt(t, t.submitOutbox, "SUBMIT", "AUTO", t.attemptStart, 5000, null, "OUTCOME_UNKNOWN", "READ_TIMEOUT", "no answer within the read timeout");
        Instant unknownAt = t.attemptStart.plusSeconds(5);
        audit(unknownAt, DISPATCHER, "OUTCOME_BECAME_UNKNOWN", t.id, "PENDING_DISPATCH", "OUTCOME_UNKNOWN", null, lost, null, Map.of("transition", "T4", "version", 1));
        outbox(t.id, t.submitOutbox, "SUBMIT", "DONE", "AUTO", 1, 0, t.created, t.created, unknownAt);
        Instant closed = unknownAt.plusSeconds(1200 + rnd.nextInt(9000));
        String reason = CLOSE_REASONS.get(rnd.nextInt(CLOSE_REASONS.size()));
        audit(closed, OPERATOR, "CLOSED_BY_OPERATOR", t.id, "OUTCOME_UNKNOWN", "CLOSED_MANUALLY", reason, null, null, Map.of("transition", "T13", "version", 2));
        UUID checkOutbox = uuid();
        Instant check = closed.plusSeconds(1);
        UUID a = attempt(t, checkOutbox, "STATUS_CHECK", "AUTO", check, 50, 404, "NOT_FOUND", null, null);
        outbox(t.id, checkOutbox, "STATUS_CHECK", "DONE", "AUTO", 1, 0, closed, closed, check.plusMillis(50));
        audit(check.plusMillis(50), DISPATCHER, "CLOSE_CONFIRMED_NOT_FOUND", t.id, "CLOSED_MANUALLY", "CLOSED_MANUALLY", null, a, null, Map.of("transition", "T17a", "version", 3));
        t.version = 3;
        t.row.put("first_attempt_at", t.attemptStart);
        t.row.put("close_reason", reason);
        t.row.put("closed_by", OPERATOR);
        t.row.put("closed_at", closed);
        t.row.put("external_verdict", "NOT_FOUND");
        t.state("CLOSED_MANUALLY", check.plusMillis(50));
    }

    private void closedFailedResult(T t) {
        acceptedFlow(t, false);
        progress(t);
        Instant closed = t.accepted.plusSeconds(300 + rnd.nextInt(3000));
        String reason = CLOSE_REASONS.get(rnd.nextInt(CLOSE_REASONS.size()));
        audit(closed, OPERATOR, "CLOSED_BY_OPERATOR", t.id, "ACCEPTED", "CLOSED_MANUALLY", reason, null, null, Map.of("transition", "T13", "version", 2));
        Instant done = closed.plusSeconds(20 + rnd.nextInt(600));
        UUID m = message(t, 2, "RESULT", "FAILED", "AMOUNT_LIMIT_EXCEEDED", "Amount limit exceeded", done, "RECORDED_DISCREPANCY",
                "результат после ручного закрытия: записано расхождение");
        audit(done, INBOUND, "RESULT_AFTER_CLOSE", t.id, "CLOSED_MANUALLY", "CLOSED_MANUALLY", null, null, m,
                Map.of("transition", "T11", "sequence", 2, "resultOutcome", "FAILED", "resultCode", "AMOUNT_LIMIT_EXCEEDED", "discrepancy", true));
        Instant kept = done.plusSeconds(60 + rnd.nextInt(3000));
        kept = kept.isAfter(now) ? now.minusSeconds(1) : kept;
        audit(kept, OPERATOR, "KEPT_CLOSED", t.id, "CLOSED_MANUALLY", "CLOSED_MANUALLY", "Отказ подтверждён, оставляем закрытым", null, null,
                Map.of("transition", "T15", "discrepancyCleared", true));
        outbox(t.id, uuid(), "STATUS_CHECK", "CANCELLED", "AUTO", 0, 0, closed, closed, done);
        t.version += 3; // T13, T11, T15
        t.row.put("last_sequence", 2);
        t.row.put("close_reason", reason);
        t.row.put("closed_by", OPERATOR);
        t.row.put("closed_at", closed);
        t.row.put("external_verdict", "RESULT_RECEIVED");
        t.row.put("external_result_outcome", "FAILED");
        t.row.put("external_result_code", "AMOUNT_LIMIT_EXCEEDED");
        t.row.put("external_result_received_at", done);
        t.state("CLOSED_MANUALLY", kept);
        emulator(t, "FAILED", done, "AMOUNT_LIMIT_EXCEEDED");
    }

    // ---- in flight ----------------------------------------------------------------------------------------------------

    private void inflightPending(T t) {
        outbox(t.id, uuid(), "SUBMIT", "PENDING", "AUTO", 0, 0, t.created, t.created, t.created);
        t.state("PENDING_DISPATCH", t.created);
    }

    private void inflightUnknown(T t) {
        unknownOutcome(t);
        outbox(t.id, uuid(), "STATUS_CHECK", "PENDING", "AUTO", 0, 0, now, t.accepted, t.accepted);
    }

    /** T4: the submit got no answer. {@code t.accepted} holds the moment it became unknown. */
    private void unknownOutcome(T t) {
        t.attemptStart = t.created.plusMillis(150 + rnd.nextInt(700));
        t.submitOutbox = uuid();
        UUID lost = attempt(t, t.submitOutbox, "SUBMIT", "AUTO", t.attemptStart, 5000, null, "OUTCOME_UNKNOWN", "READ_TIMEOUT", "no answer within the read timeout");
        Instant unknownAt = t.attemptStart.plusSeconds(5);
        t.accepted = unknownAt;
        audit(unknownAt, DISPATCHER, "OUTCOME_BECAME_UNKNOWN", t.id, "PENDING_DISPATCH", "OUTCOME_UNKNOWN", null, lost, null, Map.of("transition", "T4", "version", 1));
        outbox(t.id, t.submitOutbox, "SUBMIT", "DONE", "AUTO", 1, 0, t.created, t.created, unknownAt);
        t.version = 1;
        t.row.put("first_attempt_at", t.attemptStart);
        t.state("OUTCOME_UNKNOWN", unknownAt);
    }

    private void inflightAccepted(T t) {
        acceptedFlow(t, false);
        progress(t);
        // not before 2 minutes from now: the emulator part of the in-flight operations is written after the app rows (review #5030728438)
        Instant due = t.accepted.plus(Duration.ofMinutes(10));
        Instant earliest = now.plus(Duration.ofMinutes(2));
        outbox(t.id, uuid(), "STATUS_CHECK", "PENDING", "RESULT_TIMEOUT", 0, 0, due.isBefore(earliest) ? earliest : due, t.accepted, t.accepted);
        emulatorReceived(t);
    }

    // ---- deliberate discrepancies (no active outbox record: nobody is going to look at these tasks) -----------

    private void noResult(T t, boolean failed) {
        acceptedFlow(t, false);
        progress(t);
        Instant done = t.accepted.plusSeconds(2 + rnd.nextInt(10));
        emulator(t, failed ? "FAILED" : "COMPLETED", done, failed ? "AMOUNT_LIMIT_EXCEEDED" : String.format("CERT-%06d", rnd.nextInt(1_000_000)));
    }

    private void missingAccepted(T t) {
        acceptedFlow(t, false);
        progress(t);
    }

    private void closedExecuted(T t) {
        unknownOutcome(t);
        Instant closed = t.accepted.plusSeconds(1800);
        audit(closed, OPERATOR, "CLOSED_BY_OPERATOR", t.id, "OUTCOME_UNKNOWN", "CLOSED_MANUALLY", CLOSE_REASONS.get(0), null, null, Map.of("transition", "T13", "version", 2));
        t.version = 2;
        t.row.put("close_reason", CLOSE_REASONS.get(0));
        t.row.put("closed_by", OPERATOR);
        t.row.put("closed_at", closed);
        t.row.put("external_verdict", "UNKNOWN");
        t.state("CLOSED_MANUALLY", closed);
        emulator(t, "COMPLETED", t.attemptStart.plusSeconds(8), String.format("CERT-%06d", rnd.nextInt(1_000_000)));
    }

    // ---- quarantine ---------------------------------------------------------------------------------------------------

    private void quarantine() {
        String[][] kinds = {
                {"UNPARSEABLE", "not json at all {", "the body is not JSON"},
                {"UNKNOWN_OPERATION", null, "no task with this operationKey"},
                {"SCHEMA_VIOLATION", "{\"kind\":\"RESULT\"}", "messageId is required"},
                {"PROCESSING_FAILED", null, "processing failed three times"},
                {"UNPARSEABLE", "{\"messageId\":", "unexpected end of input"},
                {"UNKNOWN_OPERATION", null, "no task with this operationKey"},
                {"SCHEMA_VIOLATION", "{\"sequence\":\"x\"}", "sequence must be an integer"},
                {"UNPARSEABLE", "garbage-bytes", "the body is not JSON"}};
        for (int i = 0; i < kinds.length; i++) {
            Instant at = now.minusSeconds(3600L * (6 + 20L * i) + rnd.nextInt(3000));
            String body = kinds[i][1] != null ? kinds[i][1] : messageBody(uuid(), uuid(), 2, "RESULT", "SUCCEEDED", "CERT-000000", "executed", at);
            boolean resolved = i >= 5;
            Map<String, Object> m = blank(INBOUND_COLS);
            m.put("id", uuid());
            m.put("received_at", at);
            m.put("raw_body", body.getBytes(StandardCharsets.UTF_8));
            m.put("content_type", "application/json");
            m.put("headers", headers(body, at));
            m.put("status", "QUARANTINED");
            m.put("decision", "QUARANTINED");
            m.put("quarantine_reason", kinds[i][0]);
            m.put("quarantine_detail", kinds[i][2]);
            m.put("processed_at", at);
            m.put("process_attempts", kinds[i][0].equals("PROCESSING_FAILED") ? 3 : 0);
            if (resolved) {
                Instant r = at.plusSeconds(3600);
                m.put("resolved_by", OPERATOR);
                m.put("resolved_at", r);
                m.put("resolution_comment", "Разобрано вручную, потерянных результатов нет");
                audit(r, OPERATOR, "QUARANTINE_RESOLVED", null, null, null, "Разобрано вручную, потерянных результатов нет", null, null,
                        Map.of("quarantineId", m.get("id").toString()));
            }
            plan.table("inbound_message").add(m);
        }
    }

    // ---- rows ------------------------------------------------------------------------------------------------------------

    private static Map<String, Object> blank(List<String> cols) {
        Map<String, Object> m = new LinkedHashMap<>();
        cols.forEach(c -> m.put(c, null));
        return m;
    }

    private void outbox(UUID task, UUID id, String kind, String state, String trigger, int attempts, int failures, Instant next, Instant created, Instant updated) {
        Map<String, Object> o = blank(OUTBOX_COLS);
        o.put("id", id);
        o.put("task_id", task);
        o.put("kind", kind);
        o.put("state", state);
        o.put("trigger", trigger);
        o.put("attempts", attempts);
        o.put("consecutive_failures", failures);
        o.put("next_attempt_at", next);
        o.put("version", (long) attempts);
        o.put("created_at", created);
        o.put("updated_at", updated);
        plan.table("dispatch_outbox").add(o);
    }

    private UUID attempt(T t, UUID outbox, String kind, String trigger, Instant start, long durationMs, Integer http, String outcome, String errorClass, String detail) {
        Map<String, Object> a = blank(ATTEMPT_COLS);
        UUID id = uuid();
        a.put("id", id);
        a.put("task_id", t.id);
        a.put("outbox_id", outbox);
        a.put("kind", kind);
        a.put("trigger", trigger);
        a.put("actor", DISPATCHER);
        a.put("started_at", start);
        a.put("finished_at", start.plusMillis(durationMs));
        a.put("duration_ms", durationMs);
        a.put("http_status", http);
        a.put("outcome", outcome);
        a.put("error_class", errorClass);
        a.put("error_detail", detail);
        a.put("next_attempt_at", outcome.equals("TRANSIENT_ERROR") ? start.plusSeconds(2) : null);
        plan.table("dispatch_attempt").add(a);
        return id;
    }

    private void audit(Instant at, String actor, String action, UUID task, String from, String to, String reason, UUID attempt, UUID message, Map<String, Object> details) {
        Map<String, Object> a = blank(AUDIT_COLS);
        a.put("at", at);
        a.put("actor", actor);
        a.put("action", action);
        a.put("task_id", task);
        a.put("from_state", from);
        a.put("to_state", to);
        a.put("reason", reason);
        a.put("attempt_id", attempt);
        a.put("message_id", message);
        a.put("details", details == null ? null : json(details));
        plan.auditRows.add(a);
    }

    private UUID message(T t, int sequence, String kind, String outcome, String code, String text, Instant at, String decision, String note) {
        UUID messageId = uuid();
        message(t, messageId, sequence, kind, outcome, code, text, at, decision, note);
        return messageId;
    }

    /** A processed inbound message: the raw signed body, the journal row and (unless it is a duplicate) the dedup key. */
    private void message(T t, UUID messageId, int sequence, String kind, String outcome, String code, String text, Instant at, String decision, String note) {
        String body = messageBody(messageId, t.id, sequence, kind, outcome, code, text, at.minusMillis(30));
        Map<String, Object> m = blank(INBOUND_COLS);
        UUID inboundId = uuid();
        m.put("id", inboundId);
        m.put("received_at", at);
        m.put("raw_body", body.getBytes(StandardCharsets.UTF_8));
        m.put("content_type", "application/json");
        m.put("headers", headers(body, at));
        m.put("status", "PROCESSED");
        m.put("message_id", messageId);
        m.put("operation_key", t.id);
        m.put("task_id", t.id);
        m.put("sequence", sequence);
        m.put("kind", kind);
        m.put("outcome", outcome);
        m.put("decision", decision);
        m.put("decision_note", note);
        m.put("processed_at", at.plusMillis(15));
        m.put("process_attempts", 0);
        plan.table("inbound_message").add(m);
        if (!decision.equals("DUPLICATE")) {
            Map<String, Object> p = blank(PROCESSED_COLS);
            p.put("message_id", messageId);
            p.put("operation_key", t.id);
            p.put("sequence", sequence);
            p.put("source", "CALLBACK");
            p.put("inbound_id", inboundId);
            p.put("decision", decision);
            p.put("processed_at", at.plusMillis(15));
            plan.table("processed_message").add(p);
        }
    }

    private static String messageBody(UUID messageId, UUID operationKey, int sequence, String kind, String outcome, String code, String text, Instant producedAt) {
        return "{\"messageId\":\"" + messageId + "\",\"operationKey\":\"" + operationKey + "\",\"sequence\":" + sequence + ",\"kind\":\"" + kind
                + "\",\"outcome\":" + (outcome == null ? "null" : "\"" + outcome + "\"") + ",\"resultCode\":" + (code == null ? "null" : "\"" + code + "\"")
                + ",\"message\":" + (text == null ? "null" : "\"" + text + "\"") + ",\"producedAt\":\"" + producedAt + "\"}";
    }

    /** Real headers of a signed delivery: {@code X-Signature = sha256=hex(HMAC(secret, X-Timestamp + "." + body))}. */
    private String headers(String body, Instant at) {
        String ts = String.valueOf(at.getEpochSecond());
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.length == 0 ? new byte[] {0} : secret, "HmacSHA256"));
            String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + body).getBytes(StandardCharsets.UTF_8)));
            return "{\"X-Timestamp\":\"" + ts + "\",\"X-Signature\":\"sha256=" + sig + "\",\"Content-Type\":\"application/json\"}";
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- emulator ----------------------------------------------------------------------------------------------------------

    private Map<String, Object> operation(T t, String status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reference", t.reference);
        if (t.amount != null) {
            payload.put("amount", t.amount.toPlainString());
        }
        if (t.comment != null) {
            payload.put("comment", t.comment);
        }
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("operationKey", t.id.toString());
        op.put("operationType", t.type);
        op.put("payload", payload);
        op.put("status", status);
        op.put("receivedAt", t.attemptStart.toString());
        return op;
    }

    private void emulator(T t, String status, Instant executedAt, String resultCode) {
        Map<String, Object> op = operation(t, status);
        op.put("executedAt", executedAt.toString());
        op.put("resultCode", resultCode);
        plan.emulatorOperations.add(op);
    }

    private void emulatorReceived(T t) {
        plan.emulatorOperations.add(operation(t, "RECEIVED"));
    }

    // ---- small things ------------------------------------------------------------------------------------------------------

    private UUID uuid() {
        return new UUID(rnd.nextLong(), rnd.nextLong());
    }

    private static String json(Map<String, Object> m) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            sb.append(first ? "" : ",").append('"').append(e.getKey()).append("\":");
            Object v = e.getValue();
            sb.append(v instanceof Number || v instanceof Boolean ? v.toString() : "\"" + String.valueOf(v).replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
            first = false;
        }
        return sb.append('}').toString();
    }

    /** Same canonical form as the tasks module (spec §3 contentHash), so the similar-task hint works on seeded rows. */
    static String hash(String type, String reference, BigDecimal amount, String comment) {
        String canonical = String.join("\n", type, reference, amount == null ? "" : amount.stripTrailingZeros().toPlainString(), comment == null ? "" : comment);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
