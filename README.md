# zLedger

The backend of [Kiosq](https://github.com/ridwanafazn/finledger-pos), a demo grocery chain: one company, many
stores, some of them franchised. It records every sale in a double-entry ledger, awards loyalty points
through Kafka, and pays stores for what they sold.

[Try the app](https://finledger-pos.vercel.app) · [API docs](https://zledger.191-222-34-92.sslip.io/swagger-ui/index.html) · [Front-end code](https://github.com/ridwanafazn/finledger-pos)

The public server still runs an earlier version; the stock, order and supply chain parts below are not deployed yet.

[![Java 21](https://img.shields.io/badge/Java-21%20LTS-007396?logo=java)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F?logo=spring-boot)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-336791?logo=postgresql)](https://www.postgresql.org/)
[![Redis](https://img.shields.io/badge/Redis-7-DC382D?logo=redis)](https://redis.io/)
[![Apache Kafka](https://img.shields.io/badge/Kafka-3.5-231F2D?logo=apache-kafka)](https://kafka.apache.org/)
[![CI](https://img.shields.io/github/actions/workflow/status/ridwanafazn/zLedger/ci.yml?label=CI)](https://github.com/ridwanafazn/zLedger/actions/workflows/ci.yml)

This is a portfolio project with made-up data.

## What it does

- **Checkout with two tenders.** A customer pays with Rupiah, points, or both. Debits equal credits in every journal.
- **Safe retries.** Sending the same `X-Idempotency-Key` again returns the first answer instead of charging twice.
- **Orders that hold stock.** The server prices the basket and holds the goods for 15 minutes. A saga keeps stock, order
  and ledger in step without a shared transaction: a lost answer is retried until it is known, a refusal is undone. 1,000
  buyers after 100 items end in exactly 100 paid orders.
- **Supply chain.** Purchase orders, receiving by batch, transfers from center to store, stock counts with approval, and
  restock suggestions driven by stock events. The batch closest to expiry leaves first.
- **Recalls.** Trace a batch to every place and order it reached, then pull it from all shelves in one step.
- **Limited vouchers.** A row lock on the voucher keeps a quota of 5 at exactly 5, even with 20 people redeeming at once.
- **Points through Kafka.** Checkout writes an event to an outbox table in the same transaction. A relay publishes it
  in order per customer, and a consumer credits 1 point per Rp1,000. Messages that keep failing go to a dead-letter
  topic, where an admin can list and replay them.
- **Refunds** are new journals that reverse the original, including the points it earned. Orders can be
  refunded item by item, and the parts always add up to what was paid. Entries are never edited.
- **Store settlement.** Sales minus refunds minus the royalty in the store's franchise agreement, per period, paid out through the ledger.
- **Reconciliation** compares every account balance with its ledger entries.
- **Search that forgives typos.** Elasticsearch, filled from Kafka and rebuilt without downtime. PostgreSQL answers when it is down.
- **Payment proofs** stored on disk or in S3, with file type and checksum checks.

## Architecture

One codebase that runs as a single process or as three services. The public demo uses the single process, because its server is
small. Package rules are enforced by ArchUnit tests.

```mermaid
flowchart LR
    C[Clients] --> G[Spring Cloud Gateway]
    G --> O[order + catalog] & I[inventory + purchasing] & L[ledger + accounts]
    O -- saga over HTTP --> I & L
    O --> P1[(PostgreSQL)]
    I --> ORA[(Oracle)]
    L --> P2[(PostgreSQL)]
    O & I & L <-- outbox --> K[Kafka]
    K -- catalog-events --> O
    O --> ES[(Elasticsearch)]
```

```
com.kiosq.zledger
├── controller      REST API, documented with OpenAPI
├── service         business rules
├── repository      Spring Data JPA
├── domain          entities and enums
├── catalog, order, inventory, procurement, asset, franchise   modules that call each other through ports
├── remote          turns ports into HTTP calls when a module runs elsewhere
└── infrastructure  Kafka, outbox, security, idempotency, storage, errors
```

| Layer | Technology |
|---|---|
| Language, framework | Java 21, Spring Boot 4.2, Hibernate 7 |
| Database | PostgreSQL 16; Oracle 23ai for inventory when split; migrations with Flyway |
| Between services | Spring Cloud Gateway, Resilience4j |
| Search | Elasticsearch 9 (optional) |
| Cache, tokens, idempotency | Redis 7 |
| Events | Apache Kafka 3.5 (KRaft) |
| Tests | JUnit, Mockito, Testcontainers, ArchUnit, k6 |
| Monitoring | Prometheus, Grafana, OpenTelemetry traces |

Decisions and their trade-offs are in [docs/ADR](docs/ADR/). Start with the [case study](docs/portfolio/case-study.en.md); what to do when
something breaks is in the [runbook](docs/09_RUNBOOK.md) (Indonesian).

## Run it locally

You need Java 21, Maven 3.9 or newer, and Docker.

```bash
git clone https://github.com/ridwanafazn/zLedger.git && cd zLedger
cp .env.example .env
docker compose up -d        # PostgreSQL, Redis, Kafka, S3Mock, Prometheus, Grafana
mvn spring-boot:run
```

| What | Where |
|---|---|
| API | http://localhost:8080/api/v1 |
| Swagger UI | http://localhost:8080/swagger-ui.html |
| Health and metrics | http://localhost:8081/actuator/health and `/actuator/prometheus` |
| Prometheus, Grafana | http://localhost:9090, http://localhost:3000 (`admin` / `admin`) |

The app starts without Kafka too. Checkout keeps working, and points arrive once Kafka is reachable.

To keep payment proofs in S3Mock instead of on disk, set `STORAGE_TYPE=s3`,
`STORAGE_ENDPOINT=http://localhost:9091`, `STORAGE_ACCESS_KEY=foo` and `STORAGE_SECRET_KEY=bar`.

### As separate services

```bash
docker compose -f deploy/compose.split.yaml up -d --build   # needs about 5.5 GB for Docker
bash deploy/seed-local.sh http://localhost:8090
```

The gateway, with one Swagger UI for all services, is at http://localhost:8090/swagger-ui.html and traces are at
http://localhost:16686.

## Roles

```bash
curl -X POST http://localhost:8080/api/v1/auth/login -H "Content-Type: application/json" \
  -d '{"username":"customer","password":"customer123"}'
```

Send the `accessToken` as `Authorization: Bearer <token>`.

| Role | Tied to | Can do today |
|---|---|---|
| `CUSTOMER` | own wallet | Order, pay, ask for refunds, redeem vouchers, see own transactions |
| `FRANCHISE_OWNER` | franchised stores | See stock, sales, royalty and payouts of their stores |
| `STORE_STAFF` | stores | Prepare and hand over orders; receive transfers; count stock; swap gas cylinders and water gallons |
| `DC_STAFF` | distribution centers | Receive purchases by batch; dispatch transfers; count stock |
| `PROCUREMENT` | nothing | Products, places, suppliers, purchase orders, transfers, restock rules, recalls; approve stock counts |
| `ADMIN` | everything | Users, vouchers, refunds, settlement, reconciliation, operations |

Stock on hand drops when goods are handed over; until then a paid order keeps them reserved.

Demo accounts: `customer` / `customer123`, `merchant` / `merchant123` (a franchise owner who can also shop) and
`admin` / `admin123`. On the public server `admin` is read-only: it can open everything and run the two proof
tests, and any other write returns `403 READ_ONLY_ACCOUNT`. The owner has a separate admin account.

- Passwords are hashed with BCrypt. Refresh tokens work once and live in Redis.
- Disabling a user or changing their roles revokes their tokens at once.
- Ten wrong passwords in five minutes for one username and IP address return `429`.
- Public sign-up always creates a `CUSTOMER` with a demo wallet.

## API

Everything is under `/api/v1`. Full request and response shapes are in Swagger and
[docs/03_API_CONTRACTS.md](docs/03_API_CONTRACTS.md).

| Area | Endpoints | Who |
|---|---|---|
| Sign-in | `POST /auth/register`, `/login`, `/refresh`, `/logout`, `/change-password`, `GET /auth/me` | public; `/me` needs a token |
| Ledger | `POST /ledger/checkout`, `GET /ledger/accounts`, `/accounts/{id}`, `/accounts/{id}/balance`, `/accounts/{id}/mutations`, `/transactions`, `/transactions/{id}` | customer (own data), admin |
| Ledger changes | `POST /ledger/accounts`, `PATCH /ledger/accounts/{id}/status`, `POST /ledger/redeem`, `/ledger/transactions/{id}/reverse` | admin |
| Orders | `POST /orders`, `/orders/{id}/pay`, `/cancel`, `/refunds`; `GET /orders`, `/orders/{id}` | customer (own); admin can read |
| Store orders | `GET /store-orders`, `POST /store-orders/{id}/status` | store staff (own stores), admin |
| Refund decisions | `GET /refunds`, `POST /refunds/{id}/approve`, `/reject` | admin |
| Vouchers | `GET /vouchers`, `/vouchers/mine`, `/vouchers/{id}`, `POST /vouchers/{id}/redeem` | signed in |
| Voucher management | `POST /vouchers`, `PATCH /vouchers/{id}/status` | admin |
| Payment proofs | `POST /payment-proofs`, `/presign`, `/{id}/complete`, `GET /payment-proofs`, `/{id}`, `/{id}/content` | customer (own data), admin |
| Users | `GET /users`, `/users/{id}`, `POST /users`, `PUT /users/{id}/roles`, `PATCH /users/{id}/status`, `POST /users/{id}/password-reset` | admin |
| Catalog | `GET /products`, `/products/{sku}`, `/products/{sku}/availability` | signed in |
| Catalog changes | `POST /products`, `PATCH /products/{sku}` | procurement, admin |
| Locations | `GET /locations`, `/locations/search`, `/locations/{id}` | signed in |
| Location changes | `POST /locations`, `PATCH /locations/{id}` | procurement, admin |
| Stock | `GET /stock`, `/stock/movements` | staff and franchise owners (own places), procurement, admin |
| Stock changes | `POST /stock/opening`; `POST /stock/reconciliation` | procurement, admin; admin only |
| Suppliers, restock | `/suppliers`, `/replenishment/rules`, `/replenishment/suggestions` | procurement, admin |
| Purchase orders | `/purchase-orders`, `/{id}/place`, `/cancel`, `/close`; `/{id}/receipts` | procurement, admin; center staff receive |
| Transfers | `/stock-transfers`, `/{id}/cancel`; `/{id}/dispatch`; `/{id}/receive` | procurement, admin; center staff send; store staff receive |
| Batches, recalls | `GET /stock/lots`, `/stock/quarantine`; `/lots`, `/lots/{id}/trace`, `/recalls` | same as stock; procurement, admin |
| Stock counts | `/stock-counts`, `/{id}/items`, `/submit`; `/{id}/approve`, `/reject` | staff; procurement, admin |
| Cylinders, gallons | `/assets`, `/assets/swaps`, `/returns`, `/refills`, `/moves`, `/retirements` | staff, procurement, admin |
| Franchise | `GET /franchise/stores/{id}`, `/{id}/settlements`; `POST /franchise/agreements` | owner (own stores), admin; admin |
| Settlement | `GET /settlements/preview`, `/settlements`, `/settlements/{id}`, `POST /settlements`, `/{id}/pay`, `/{id}/cancel` | admin |
| Reconciliation | `POST /reconciliation/runs`, `GET /reconciliation/runs`, `/runs/{id}` | admin |
| Operations | `GET /admin/metrics`, `/admin/outbox`, `/admin/outbox/summary`, `/admin/idempotency`, `/admin/dead-letters`, `POST /admin/dead-letters/replay`, `/admin/search/rebuild`, `/admin/proofs/voucher-race` | admin |

- Money-moving requests need an `X-Idempotency-Key`. The same key with a different body, or while the first request is
  still running, returns `409`.
- Errors use RFC 7807 (`application/problem+json`) with an `errorCode`.
- Every response carries an `X-Request-ID`, which also appears in the logs.

## Tests

```bash
mvn test      # unit tests, no Docker needed
mvn verify    # adds integration tests; PostgreSQL, Redis, Kafka and S3Mock start by themselves
```

Load tests live in [loadtest/](loadtest/) and measured results in
[docs/05_LOAD_TEST_PROOFS.md](docs/05_LOAD_TEST_PROOFS.md).

## Deploy

GitHub Actions tests every push. On `main` it also builds the image, scans it for known vulnerabilities and
publishes it to GitHub Container Registry. Deploying is a manual workflow that runs `deploy/release.sh` on the
server: back up, test the backup by restoring it, switch versions, and go back if the new one is not healthy.
See [deploy/README.md](deploy/README.md).

## More documentation

| Document | Contents (mostly in Indonesian) |
|---|---|
| [docs/02_ARCHITECTURE_DB.md](docs/02_ARCHITECTURE_DB.md) | Architecture and database |
| [docs/03_API_CONTRACTS.md](docs/03_API_CONTRACTS.md) | API contract |
| [docs/05_LOAD_TEST_PROOFS.md](docs/05_LOAD_TEST_PROOFS.md) | Load test results |
| [docs/07_PROGRESS_LOG.md](docs/07_PROGRESS_LOG.md) | Progress log |
| [docs/08_EXPANSION_DESIGN.md](docs/08_EXPANSION_DESIGN.md) | Design of the current scope |
| [docs/events](docs/events/) | Event contracts |
| [docs/ADR](docs/ADR/) | Decisions |

Made by Ridwan.
