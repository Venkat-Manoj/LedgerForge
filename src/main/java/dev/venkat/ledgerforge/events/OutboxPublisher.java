package dev.venkat.ledgerforge.events;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private final JdbcTemplate db;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final String topic;
    private final RowMapper<OutboxRow> mapper = (rs,n) -> new OutboxRow(rs.getObject("id", UUID.class), rs.getObject("aggregate_id", UUID.class), rs.getString("event_type"), rs.getString("payload"));
    record OutboxRow(UUID id, UUID aggregate, String type, String payload) {}
    public OutboxPublisher(JdbcTemplate db, KafkaTemplate<String, String> kafka, ObjectMapper json,
                           @Value("${ledgerforge.kafka.topic}") String topic) {
        this.db = db; this.kafka = kafka; this.json = json; this.topic = topic;
    }
    @Scheduled(fixedDelayString="${ledgerforge.outbox.publish-interval-ms:500}")
    @Transactional
    public void publishBatch() {
        List<OutboxRow> rows = db.query("SELECT id,aggregate_id,event_type,payload::text AS payload FROM outbox_events WHERE published_at IS NULL ORDER BY created_at LIMIT 50 FOR UPDATE SKIP LOCKED", mapper);
        for (OutboxRow row : rows) {
            try {
                JsonNode event = json.createObjectNode().put("eventId", row.id().toString()).put("aggregateId", row.aggregate().toString())
                    .put("eventType", row.type()).set("payload", json.readTree(row.payload()));
                kafka.send(topic, row.aggregate().toString(), json.writeValueAsString(event)).get(5, TimeUnit.SECONDS);
                db.update("UPDATE outbox_events SET published_at=now(), attempts=attempts+1, last_error=NULL WHERE id=?", row.id());
            } catch (Exception e) {
                // Keep it pending; retry at the next pass. Never log payload or account metadata.
                db.update("UPDATE outbox_events SET attempts=attempts+1, last_error=? WHERE id=?", e.getClass().getSimpleName(), row.id());
                log.warn("Outbox publish failed for event {}; retry scheduled", row.id());
            }
        }
    }
}
