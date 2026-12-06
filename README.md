# LedgerForge

[![LedgerForge CI](https://github.com/Venkat-Manoj/LedgerForge/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Venkat-Manoj/LedgerForge/actions/workflows/ci.yml)

LedgerForge is an educational transaction and ledger service built to make idempotency, database concurrency, and event publication visible. It is a local engineering project, not a payment processor or production banking system.

## Architecture

```mermaid
flowchart LR
  C[Authenticated client] --> A[Spring Boot API]
  A --> R[Redis fixed-window rate limit]
  A --> P[(PostgreSQL source of truth)]
  P --> O[Transactional outbox]
  O --> K[Kafka at-least-once publication]
  K --> D[Idempotent consumer]
  D --> P
  A --> M[Actuator / Prometheus]
  M --> PR[Prometheus]
  PR --> G[Grafana]
```

- Account balances and append-only double-entry ledger rows update in one PostgreSQL transaction. Transfers lock both accounts in UUID order to avoid lock-order deadlocks. A database constraint independently prevents negative balances.
- `Idempotency-Key` is scoped to the authenticated owner. Replays with the same canonical request hash return the stored result; reusing the key with different input is a conflict. The key, entries, balance changes, and outbox event share one transaction.
- Outbox publication is at least once. A crash after Kafka acknowledges but before PostgreSQL records `published_at` can publish the event again. Consumers insert `event_id` into a unique processed-event table in the same database transaction as their projection effect, making that effect idempotent. There is no exactly-once transport claim.
- Redis only enforces a per-authenticated-user request limit. It is not used for balances, locking, idempotency, or transaction durability. If Redis is unavailable, the API fails closed with 503.
- The demo authentication is HTTP Basic with one configured user. It is for local evaluation; production requires TLS, a real identity provider, hashed/rotated credentials, secret management, account authorization policy, and independent security review.

## Local stack

Install Docker Desktop and Java 21. During local development, Docker and Maven were unavailable, so the full Compose stack and local database integration tests were not run on that machine. GitHub Actions separately verified the Maven build and PostgreSQL-backed integration tests; see the CI verification record below.

```powershell
Copy-Item .env.example .env
docker compose --profile app up --build -d
curl.exe -u demo:local-demo-change-me http://localhost:8080/actuator/health
curl.exe http://localhost:8080/actuator/prometheus
```

Services: API `:8080`, Prometheus `:9090`, Grafana `:3000`, PostgreSQL `:5432`, Kafka `:9092`, Redis `:6379`. Grafana credentials are supplied in `.env`; change them even for shared development. Compose defaults are local-only. Do not expose these ports publicly.

Example workflow:

```powershell
$a = curl.exe -s -u demo:local-demo-change-me -H "Content-Type: application/json" -d '{"currency":"INR"}' http://localhost:8080/api/v1/accounts | ConvertFrom-Json
$b = curl.exe -s -u demo:local-demo-change-me -H "Content-Type: application/json" -d '{"currency":"INR"}' http://localhost:8080/api/v1/accounts | ConvertFrom-Json
curl.exe -u demo:local-demo-change-me -H "Content-Type: application/json" -H "Idempotency-Key: seed-account-1" -d '{"direction":"CREDIT","amount":1000.00}' "http://localhost:8080/api/v1/accounts/$($a.id)/entries"
curl.exe -u demo:local-demo-change-me -H "Content-Type: application/json" -H "Idempotency-Key: transfer-1" -d "{\"sourceAccountId\":\"$($a.id)\",\"destinationAccountId\":\"$($b.id)\",\"amount\":25.00}" http://localhost:8080/api/v1/transfers
```

The database initializes with `schema.sql`; ledger rows reject SQL update/delete operations. Account ownership is tied to the configured authenticated user in this educational version.

## Tests and performance

```powershell
mvn -B verify
k6 run --vus 1 --duration 30s load/k6-transfers.js
```

### GitHub Actions verification

[Run #6](https://github.com/Venkat-Manoj/LedgerForge/actions/runs/47616274269) passed on GitHub Actions with Temurin JDK 21 and PostgreSQL 18.7. The workflow ran `mvn -B verify`, compiled 11 application source files and 2 test source files, passed 3 API safety tests and 6 PostgreSQL-backed integration tests, and packaged the Spring Boot JAR. Total: **9 passed, 0 failed, 0 errors, 0 skipped**.

This CI run does not verify the full local Docker Compose stack. Kafka, Redis, Prometheus, and Grafana have not been operationally verified as part of this run.

The integration suite uses PostgreSQL Testcontainers and skips when Docker is unavailable. It covers idempotent replay and key misuse, double-entry transfers, insufficient-funds rollback, concurrent debits, append-only enforcement, outbox failure/retry, and consumer redelivery deduplication. CI runs the PostgreSQL tests on GitHub-hosted Linux. Kafka broker outage/recovery and Redis fail-closed behavior still need container-level integration coverage.

No throughput or latency numbers are published yet. Run the k6 scenario against the same local stack after startup and record host, container limits, account count, warm-up, duration, and exact k6 version before drawing performance conclusions. The current script is a smoke/load harness, not a benchmark result.

## Operational notes

- `/actuator/health/liveness`, `/actuator/health/readiness`, and `/actuator/prometheus` are exposed. Restrict metrics to a trusted network before deployment.
- Outbox events are retried on later polling passes after send failure. Failed-event details log the event UUID and exception class only; payloads and account identifiers are not logged.
- The local Kafka configuration is a single-node KRaft broker, without replication or high availability.
- PostgreSQL volume data persists across Compose restarts. `docker compose down -v` deletes that local volume and is destructive; export anything you need first.
- No cloud deployment or paid hosting has been configured.
