package dev.exchangehub.app.dispatch;

import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * H11: one alarm instead of one per task while the external system answers 401/403 to our client token.
 *
 * <p><b>Where the state lives.</b> There is no separate stored flag: the status is recomputed from the attempt history
 * (the tasks that wait with an active outbox record and whose latest attempt was refused with error class
 * {@code CONFIGURATION}). It therefore survives a restart and needs no clearing code: the first response that passes the
 * token check becomes the task's latest attempt and the task stops counting; when no task counts, the alarm is off.
 * All queries go through {@code task_id} (indexed) and touch only tasks that still wait.
 */
@Service
public class IntegrationHealth {

    private final JdbcClient jdbc;

    IntegrationHealth(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public IntegrationStatus status() {
        return jdbc.sql("""
                        select count(*) as waiting, min(w.since) as since, max(w.last_at) as last_at,
                               (array_agg(w.http_status order by w.last_at desc))[1] as last_status
                        from (
                          select o.task_id, l.finished_at as last_at, l.http_status,
                                 (select min(c.finished_at) from dispatch_attempt c
                                   where c.task_id = o.task_id and c.error_class = 'CONFIGURATION'
                                     and c.started_at > coalesce((select max(n.started_at) from dispatch_attempt n
                                           where n.task_id = o.task_id and n.error_class is distinct from 'CONFIGURATION'
                                             and n.outcome not in ('IN_FLIGHT', 'LEASE_EXPIRED', 'LEASE_LOST')),
                                           '-infinity'::timestamptz)) as since
                          from dispatch_outbox o
                          join lateral (select a.finished_at, a.http_status, a.error_class from dispatch_attempt a
                                        where a.task_id = o.task_id order by a.started_at desc, a.id desc limit 1) l on true
                          where o.state in ('PENDING', 'IN_FLIGHT') and l.error_class = 'CONFIGURATION'
                        ) w""")
                .query((rs, i) -> {
                    int waiting = rs.getInt("waiting");
                    if (waiting == 0) {
                        return IntegrationStatus.ok();
                    }
                    return new IntegrationStatus(true, OutboxRepository.instant(rs, "since"), OutboxRepository.instant(rs, "last_at"),
                            (Integer) rs.getObject("last_status"), waiting);
                }).single();
    }
}
