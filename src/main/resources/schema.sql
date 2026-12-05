CREATE TABLE IF NOT EXISTS accounts (
  id UUID PRIMARY KEY, owner_id VARCHAR(120) NOT NULL, currency CHAR(3) NOT NULL,
  balance NUMERIC(19,2) NOT NULL DEFAULT 0 CHECK (balance >= 0), created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_accounts_owner_created ON accounts(owner_id, created_at DESC);
CREATE TABLE IF NOT EXISTS ledger_entries (
  id UUID PRIMARY KEY, transaction_id UUID NOT NULL, account_id UUID NOT NULL REFERENCES accounts(id),
  direction VARCHAR(6) NOT NULL CHECK (direction IN ('CREDIT','DEBIT')),
  amount NUMERIC(19,2) NOT NULL CHECK (amount > 0), currency CHAR(3) NOT NULL,
  counterparty_account_id UUID, created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_ledger_account_created ON ledger_entries(account_id, created_at DESC, id);
CREATE INDEX IF NOT EXISTS idx_ledger_transaction ON ledger_entries(transaction_id);
CREATE OR REPLACE FUNCTION reject_ledger_entry_mutation() RETURNS trigger AS $$
BEGIN
  RAISE EXCEPTION 'ledger_entries are append-only';
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS ledger_entries_append_only ON ledger_entries;
CREATE TRIGGER ledger_entries_append_only BEFORE UPDATE OR DELETE ON ledger_entries
  FOR EACH ROW EXECUTE FUNCTION reject_ledger_entry_mutation();
CREATE TABLE IF NOT EXISTS idempotency_keys (
  owner_id VARCHAR(120) NOT NULL, key VARCHAR(160) NOT NULL, request_hash CHAR(64) NOT NULL,
  transaction_id UUID, response_json TEXT, created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY(owner_id, key)
);
CREATE TABLE IF NOT EXISTS outbox_events (
  id UUID PRIMARY KEY, aggregate_id UUID NOT NULL, event_type VARCHAR(100) NOT NULL,
  payload JSONB NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), published_at TIMESTAMPTZ,
  attempts INTEGER NOT NULL DEFAULT 0, last_error VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS idx_outbox_pending ON outbox_events(created_at) WHERE published_at IS NULL;
CREATE TABLE IF NOT EXISTS processed_events (
  event_id UUID PRIMARY KEY, processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS ledger_event_projection (
  event_id UUID PRIMARY KEY, transaction_id UUID NOT NULL, event_type VARCHAR(100) NOT NULL,
  received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
