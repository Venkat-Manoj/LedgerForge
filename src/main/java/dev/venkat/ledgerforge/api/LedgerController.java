package dev.venkat.ledgerforge.api;

import dev.venkat.ledgerforge.service.LedgerService;
import dev.venkat.ledgerforge.service.LedgerService.Account;
import dev.venkat.ledgerforge.service.LedgerService.EntryView;
import dev.venkat.ledgerforge.service.LedgerService.Transaction;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.core.Authentication;

@RestController
@RequestMapping("/api/v1")
public class LedgerController {
    private final LedgerService ledger;
    public LedgerController(LedgerService ledger) { this.ledger = ledger; }
    @PostMapping("/accounts")
    public Account create(@Valid @RequestBody Requests.CreateAccount body, Authentication auth) {
        return ledger.createAccount(auth.getName(), body.currency());
    }
    @GetMapping("/accounts/{id}")
    public Account account(@PathVariable UUID id, Authentication auth) { return ledger.getAccount(auth.getName(), id); }
    @GetMapping("/accounts/{id}/entries")
    public List<EntryView> history(@PathVariable UUID id, Authentication auth,
            @RequestParam(defaultValue="100") int limit) {
        return ledger.history(auth.getName(), id, Math.max(1, Math.min(limit, 500)));
    }
    @PostMapping("/accounts/{id}/entries")
    public Transaction entry(@PathVariable UUID id, @RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody Requests.Entry body, Authentication auth) {
        return ledger.postEntry(auth.getName(), key, id, body);
    }
    @PostMapping("/transfers")
    public Transaction transfer(@RequestHeader(value="Idempotency-Key", required=false) String key,
            @Valid @RequestBody Requests.Transfer body, Authentication auth) {
        return ledger.transfer(auth.getName(), key, body);
    }
}
