package dev.venkat.ledgerforge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import tools.jackson.databind.json.JsonMapper;
import dev.venkat.ledgerforge.api.Requests;
import dev.venkat.ledgerforge.events.LedgerEventConsumer;
import dev.venkat.ledgerforge.events.OutboxPublisher;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class LedgerServiceIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:18.7-alpine");
    static JdbcTemplate db;
    static TransactionTemplate tx;
    static LedgerService ledger;

    @BeforeAll static void startSchema() {
        DriverManagerDataSource source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        db = new JdbcTemplate(source);
        new ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource("schema.sql")).execute(source);
        PlatformTransactionManager manager = new DataSourceTransactionManager(source);
        tx = new TransactionTemplate(manager);
        ledger = new LedgerService(db, JsonMapper.builder().findAndAddModules().build());
    }
    @BeforeEach void clear() {
        tx.executeWithoutResult(s -> {
            db.execute("TRUNCATE ledger_event_projection, processed_events, outbox_events, idempotency_keys, ledger_entries, accounts");
        });
    }
    private LedgerService.Account account(String owner, String currency, String amount) {
        LedgerService.Account a = tx.execute(s -> ledger.createAccount(owner, currency));
        if (new BigDecimal(amount).signum() > 0)
            tx.execute(s -> ledger.postEntry(owner, UUID.randomUUID().toString(), a.id(), new Requests.Entry(Requests.Direction.CREDIT, new BigDecimal(amount))));
        return tx.execute(s -> ledger.getAccount(owner, a.id()));
    }

    @Test void transferIsAtomicDoubleEntryAndSameKeyReplaysOneBusinessEffect() {
        var source = account("alice", "USD", "100.00"); var target = account("alice", "USD", "0.00");
        Requests.Transfer request = new Requests.Transfer(source.id(), target.id(), new BigDecimal("17.25"));
        var first = tx.execute(s -> ledger.transfer("alice", "transfer-1", request));
        var replay = tx.execute(s -> ledger.transfer("alice", "transfer-1", request));
        assertThat(first.transactionId()).isEqualTo(replay.transactionId()); assertThat(replay.replayed()).isTrue();
        assertThat(tx.execute(s -> ledger.getAccount("alice", source.id())).balance()).isEqualByComparingTo("82.75");
        assertThat(tx.execute(s -> ledger.getAccount("alice", target.id())).balance()).isEqualByComparingTo("17.25");
        assertThat(db.queryForObject("SELECT count(*) FROM ledger_entries WHERE transaction_id=?", Integer.class, first.transactionId())).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id=?", Integer.class, first.transactionId())).isEqualTo(1);
        assertThatThrownBy(() -> tx.execute(s -> ledger.transfer("alice", "transfer-1", new Requests.Transfer(source.id(), target.id(), new BigDecimal("18.00")))))
            .isInstanceOf(LedgerException.class).hasMessageContaining("different request");
    }

    @Test void insufficientFundsRollBacksIdempotencyLedgerAndOutbox() {
        var source = account("alice", "USD", "10.00"); var target = account("alice", "USD", "0.00");
        int outboxEventsBefore = db.queryForObject("SELECT count(*) FROM outbox_events", Integer.class);
        assertThatThrownBy(() -> tx.execute(s -> ledger.transfer("alice", "too-much", new Requests.Transfer(source.id(), target.id(), new BigDecimal("10.01")))))
            .isInstanceOf(LedgerException.class).hasMessageContaining("Insufficient funds");
        assertThat(tx.execute(s -> ledger.getAccount("alice", source.id())).balance()).isEqualByComparingTo("10.00");
        assertThat(db.queryForObject("SELECT count(*) FROM idempotency_keys WHERE key='too-much'", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM outbox_events", Integer.class)).isEqualTo(outboxEventsBefore);
    }

    @Test void concurrentDebitsCannotSpendTheSameBalanceTwice() throws Exception {
        var left = account("alice", "USD", "100.00"); var right = account("alice", "USD", "100.00");
        var pool = Executors.newFixedThreadPool(12);
        try {
            List<Callable<Boolean>> jobs = new ArrayList<>();
            for (int i=0;i<30;i++) {
                final int n=i;
                jobs.add(() -> {
                    try { tx.execute(s -> ledger.transfer("alice", "parallel-"+n, new Requests.Transfer(left.id(), right.id(), new BigDecimal("10.00")))); return true; }
                    catch (LedgerException e) { return false; }
                });
            }
            long committed = pool.invokeAll(jobs).stream().filter(f -> { try { return f.get(); } catch (Exception e) { throw new RuntimeException(e); } }).count();
            assertThat(committed).isEqualTo(10);
            var l = tx.execute(s -> ledger.getAccount("alice", left.id())).balance();
            var r = tx.execute(s -> ledger.getAccount("alice", right.id())).balance();
            assertThat(l).isGreaterThanOrEqualTo(BigDecimal.ZERO); assertThat(r).isGreaterThanOrEqualTo(BigDecimal.ZERO);
            assertThat(l.add(r)).isEqualByComparingTo("200.00");
        } finally { pool.shutdownNow(); }
    }

    @Test void ledgerRowsRejectMutation() {
        var source = account("alice", "USD", "1.00");
        tx.execute(s -> ledger.postEntry("alice", "debit-1", source.id(), new Requests.Entry(Requests.Direction.DEBIT, new BigDecimal("0.50"))));
        assertThatThrownBy(() -> db.update("UPDATE ledger_entries SET amount=0 WHERE account_id=?", source.id())).hasMessageContaining("append-only");
    }

    @Test void outboxFailureRemainsPendingAndAcknowledgementMarksPublished() {
        var source = account("alice", "USD", "5.00"); var target = account("alice", "USD", "0.00");
        var transfer = tx.execute(s -> ledger.transfer("alice", "outbox-1", new Requests.Transfer(source.id(), target.id(), new BigDecimal("1.00"))));
        @SuppressWarnings("unchecked") KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(eq("ledger.events.v1"), anyString(), anyString()))
            .thenReturn(java.util.concurrent.CompletableFuture.failedFuture(new RuntimeException("broker down")));
        var publisher = new OutboxPublisher(db, kafka, JsonMapper.builder().findAndAddModules().build(), "ledger.events.v1");
        tx.executeWithoutResult(s -> publisher.publishBatch());
        assertThat(db.queryForObject("SELECT published_at IS NULL FROM outbox_events WHERE aggregate_id=?", Boolean.class, transfer.transactionId())).isTrue();
        when(kafka.send(eq("ledger.events.v1"), anyString(), anyString()))
            .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        tx.executeWithoutResult(s -> publisher.publishBatch());
        assertThat(db.queryForObject("SELECT published_at IS NOT NULL FROM outbox_events WHERE aggregate_id=?", Boolean.class, transfer.transactionId())).isTrue();
    }

    @Test void consumerDeduplicatesRedeliveryByEventId() throws Exception {
        var source = account("alice", "USD", "5.00"); var target = account("alice", "USD", "0.00");
        var transaction = tx.execute(s -> ledger.transfer("alice", "consumer-1", new Requests.Transfer(source.id(), target.id(), new BigDecimal("1.00"))));
        UUID eventId = UUID.randomUUID();
        String event = "{\"eventId\":\""+eventId+"\",\"eventType\":\"FundsTransferred\",\"payload\":{\"transactionId\":\""+transaction.transactionId()+"\"}}";
        var consumer = new LedgerEventConsumer(db, JsonMapper.builder().findAndAddModules().build());
        tx.executeWithoutResult(s -> { try { consumer.consume(event); } catch (Exception e) { throw new RuntimeException(e); } });
        tx.executeWithoutResult(s -> { try { consumer.consume(event); } catch (Exception e) { throw new RuntimeException(e); } });
        assertThat(db.queryForObject("SELECT count(*) FROM ledger_event_projection WHERE event_id=?", Integer.class, eventId)).isEqualTo(1);
    }
}
