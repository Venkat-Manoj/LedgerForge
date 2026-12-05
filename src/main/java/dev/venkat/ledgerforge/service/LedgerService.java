package dev.venkat.ledgerforge.service;

import tools.jackson.databind.ObjectMapper;
import dev.venkat.ledgerforge.api.Requests;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    public LedgerService(JdbcTemplate db, ObjectMapper json) { this.db = db; this.json = json; }

    public record Account(UUID id, String ownerId, String currency, BigDecimal balance) {}
    public record Transaction(UUID transactionId, String status, List<EntryView> entries, boolean replayed) {}
    public record EntryView(UUID id, UUID transactionId, UUID accountId, String direction, BigDecimal amount, String currency, UUID counterpartyAccountId, java.time.OffsetDateTime createdAt) {}
    private static final RowMapper<Account> ACCOUNT = (rs, n) -> new Account(rs.getObject("id", UUID.class), rs.getString("owner_id"), rs.getString("currency"), rs.getBigDecimal("balance"));
    private static final RowMapper<EntryView> ENTRY = (rs, n) -> new EntryView(rs.getObject("id", UUID.class), rs.getObject("transaction_id", UUID.class), rs.getObject("account_id", UUID.class), rs.getString("direction"), rs.getBigDecimal("amount"), rs.getString("currency").trim(), rs.getObject("counterparty_account_id", UUID.class), rs.getObject("created_at", java.time.OffsetDateTime.class));

    @Transactional
    public Account createAccount(String owner, String currency) {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO accounts(id, owner_id, currency) VALUES (?,?,?)", id, owner, currency);
        return getAccount(owner, id);
    }
    @Transactional(readOnly=true)
    public Account getAccount(String owner, UUID id) {
        return db.query("SELECT id, owner_id, currency, balance FROM accounts WHERE id=? AND owner_id=?", ACCOUNT, id, owner)
            .stream().findFirst().orElseThrow(() -> new LedgerException(HttpStatus.NOT_FOUND, "Account was not found."));
    }
    @Transactional(readOnly=true)
    public List<EntryView> history(String owner, UUID accountId, int limit) {
        getAccount(owner, accountId);
        return db.query("SELECT e.* FROM ledger_entries e JOIN accounts a ON a.id=e.account_id WHERE a.owner_id=? AND e.account_id=? ORDER BY e.created_at DESC, e.id DESC LIMIT ?", ENTRY, owner, accountId, limit);
    }

    @Transactional
    public Transaction postEntry(String owner, String key, UUID accountId, Requests.Entry request) {
        String hash = hash("entry|"+accountId+"|"+request.direction()+"|"+request.amount().toPlainString());
        Transaction replay = reserveOrReplay(owner, key, hash);
        if (replay != null) return replay;
        Account account = lockAccount(owner, accountId);
        UUID transactionId = UUID.randomUUID();
        BigDecimal newBalance = request.direction() == Requests.Direction.CREDIT
            ? account.balance().add(request.amount()) : account.balance().subtract(request.amount());
        if (newBalance.signum() < 0) throw new LedgerException(HttpStatus.CONFLICT, "Insufficient funds.");
        db.update("UPDATE accounts SET balance=? WHERE id=?", newBalance, accountId);
        db.update("INSERT INTO ledger_entries(id,transaction_id,account_id,direction,amount,currency) VALUES (?,?,?,?,?,?)",
            UUID.randomUUID(), transactionId, accountId, request.direction().name(), request.amount(), account.currency());
        Transaction response = new Transaction(transactionId, "COMPLETED", history(owner, accountId, 100), false);
        writeOutbox(transactionId, "AccountEntryPosted", Map.of("transactionId", transactionId, "accountId", accountId, "direction", request.direction(), "amount", request.amount(), "currency", account.currency()));
        saveIdempotentResult(owner, key, transactionId, response);
        return response;
    }

    @Transactional
    public Transaction transfer(String owner, String key, Requests.Transfer request) {
        if (request.sourceAccountId().equals(request.destinationAccountId()))
            throw new LedgerException(HttpStatus.BAD_REQUEST, "Source and destination accounts must differ.");
        String hash = hash("transfer|"+request.sourceAccountId()+"|"+request.destinationAccountId()+"|"+request.amount().toPlainString());
        Transaction replay = reserveOrReplay(owner, key, hash);
        if (replay != null) return replay;
        List<UUID> ids = List.of(request.sourceAccountId(), request.destinationAccountId()).stream().sorted().toList();
        List<Account> locked = db.query("SELECT id, owner_id, currency, balance FROM accounts WHERE owner_id=? AND id IN (?,?) ORDER BY id FOR UPDATE", ACCOUNT, owner, ids.get(0), ids.get(1));
        if (locked.size() != 2) throw new LedgerException(HttpStatus.NOT_FOUND, "One or both accounts were not found.");
        Map<UUID, Account> byId = locked.stream().collect(java.util.stream.Collectors.toMap(Account::id, a -> a));
        Account source = byId.get(request.sourceAccountId()), target = byId.get(request.destinationAccountId());
        if (!source.currency().equals(target.currency())) throw new LedgerException(HttpStatus.CONFLICT, "Transfer accounts must use the same currency.");
        if (source.balance().compareTo(request.amount()) < 0) throw new LedgerException(HttpStatus.CONFLICT, "Insufficient funds.");
        UUID transactionId = UUID.randomUUID();
        db.update("UPDATE accounts SET balance=balance-? WHERE id=?", request.amount(), source.id());
        db.update("UPDATE accounts SET balance=balance+? WHERE id=?", request.amount(), target.id());
        db.update("INSERT INTO ledger_entries(id,transaction_id,account_id,direction,amount,currency,counterparty_account_id) VALUES (?,?,?,?,?,?,?),(?,?,?,?,?,?,?)",
            UUID.randomUUID(), transactionId, source.id(), "DEBIT", request.amount(), source.currency(), target.id(),
            UUID.randomUUID(), transactionId, target.id(), "CREDIT", request.amount(), target.currency(), source.id());
        Transaction response = new Transaction(transactionId, "COMPLETED", history(owner, source.id(), 100), false);
        writeOutbox(transactionId, "FundsTransferred", Map.of("transactionId", transactionId, "sourceAccountId", source.id(), "destinationAccountId", target.id(), "amount", request.amount(), "currency", source.currency()));
        saveIdempotentResult(owner, key, transactionId, response);
        return response;
    }

    private Account lockAccount(String owner, UUID id) {
        return db.query("SELECT id, owner_id, currency, balance FROM accounts WHERE id=? AND owner_id=? FOR UPDATE", ACCOUNT, id, owner)
            .stream().findFirst().orElseThrow(() -> new LedgerException(HttpStatus.NOT_FOUND, "Account was not found."));
    }
    private Transaction reserveOrReplay(String owner, String key, String hash) {
        if (key == null || key.isBlank() || key.length() > 160) throw new LedgerException(HttpStatus.BAD_REQUEST, "A valid Idempotency-Key header is required.");
        int inserted = db.update("INSERT INTO idempotency_keys(owner_id,key,request_hash) VALUES (?,?,?) ON CONFLICT(owner_id,key) DO NOTHING", owner, key, hash);
        if (inserted == 1) return null;
        var stored = db.queryForMap("SELECT request_hash,response_json FROM idempotency_keys WHERE owner_id=? AND key=? FOR UPDATE", owner, key);
        if (!hash.equals(stored.get("request_hash"))) throw new LedgerException(HttpStatus.CONFLICT, "Idempotency key was already used for a different request.");
        Object body = stored.get("response_json");
        if (!(body instanceof String raw) || raw.isBlank()) throw new LedgerException(HttpStatus.CONFLICT, "A request with this idempotency key is still being processed.");
        try {
            Transaction value = json.readValue(raw, Transaction.class);
            return new Transaction(value.transactionId(), value.status(), value.entries(), true);
        } catch (RuntimeException e) { throw new IllegalStateException("Stored idempotency result is invalid", e); }
    }
    private void saveIdempotentResult(String owner, String key, UUID transactionId, Transaction response) {
        try { db.update("UPDATE idempotency_keys SET transaction_id=?, response_json=? WHERE owner_id=? AND key=?", transactionId, json.writeValueAsString(response), owner, key); }
        catch (RuntimeException e) { throw new IllegalStateException("Could not encode transaction response", e); }
    }
    private void writeOutbox(UUID aggregate, String type, Object event) {
        try { db.update("INSERT INTO outbox_events(id,aggregate_id,event_type,payload) VALUES (?,?,?,?::jsonb)", UUID.randomUUID(), aggregate, type, json.writeValueAsString(event)); }
        catch (RuntimeException e) { throw new IllegalStateException("Could not encode outbox event", e); }
    }
    private String hash(String request) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(request.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
