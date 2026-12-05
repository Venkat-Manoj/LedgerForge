package dev.venkat.ledgerforge.events;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class LedgerEventConsumer {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    public LedgerEventConsumer(JdbcTemplate db, ObjectMapper json) { this.db = db; this.json = json; }
    @KafkaListener(topics="${ledgerforge.kafka.topic}", groupId="${spring.kafka.consumer.group-id}")
    @Transactional
    public void consume(String raw) throws Exception {
        JsonNode event = json.readTree(raw);
        UUID eventId = UUID.fromString(event.path("eventId").asText());
        UUID transactionId = UUID.fromString(event.path("payload").path("transactionId").asText());
        String type = event.path("eventType").asText();
        int inserted = db.update("INSERT INTO processed_events(event_id) VALUES (?) ON CONFLICT(event_id) DO NOTHING", eventId);
        if (inserted == 0) return;
        db.update("INSERT INTO ledger_event_projection(event_id,transaction_id,event_type) VALUES (?,?,?)", eventId, transactionId, type);
    }
}
