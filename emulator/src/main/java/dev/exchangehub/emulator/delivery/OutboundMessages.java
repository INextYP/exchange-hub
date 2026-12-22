package dev.exchangehub.emulator.delivery;

import dev.exchangehub.emulator.common.Sql;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Creates PROGRESS / RESULT messages (contract {@code ResultMessage}) in the persistent delivery queue. */
@Component
public class OutboundMessages {

    private final JdbcClient jdbc;
    private final JsonMapper mapper;

    public OutboundMessages(JdbcClient jdbc, JsonMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** One message per (operation, sequence); a repeated call is a no-op. */
    public void create(UUID operationKey, int sequence, String kind, String outcome, String resultCode, String text,
            Instant producedAt, Instant dueAt, String state) {
        UUID messageId = UUID.randomUUID();
        ObjectNode n = mapper.createObjectNode();
        n.put("messageId", messageId.toString());
        n.put("operationKey", operationKey.toString());
        n.put("sequence", sequence);
        n.put("kind", kind);
        if (outcome == null) {
            n.putNull("outcome");
        } else {
            n.put("outcome", outcome);
        }
        if (resultCode == null) {
            n.putNull("resultCode");
        } else {
            n.put("resultCode", resultCode);
        }
        if (text == null) {
            n.putNull("message");
        } else {
            n.put("message", text);
        }
        n.put("producedAt", producedAt.toString());
        jdbc.sql("""
                insert into outbound_messages
                  (id, message_id, operation_key, sequence, kind, body, state, due_at, attempts, created_at, delivered_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                on conflict (operation_key, sequence) do nothing""")
                .param(UUID.randomUUID()).param(messageId).param(operationKey).param(sequence).param(kind)
                .param(mapper.writeValueAsString(n)).param(state).param(Sql.ts(dueAt)).param(Sql.ts(producedAt))
                .param("DELIVERED".equals(state) ? Sql.ts(producedAt) : null)
                .update();
    }
}
