# zLedger: the backend of a grocery chain, tested by breaking it

**Code:** [backend](https://github.com/ridwanafazn/zLedger), [frontend](https://github.com/ridwanafazn/finledger-pos) ·
**Stack:** Java 21, Spring Boot 4.2, Spring Cloud Gateway, PostgreSQL, Oracle, Redis, Kafka, Elasticsearch, Next.js

Kiosq is a demo grocery chain: one company, 500 stores, some of them franchised, and five distribution centers. zLedger is
its backend. It sells goods, holds stock, moves money and points, buys from suppliers, and pays franchise owners.

It is a portfolio project with made-up data and no real customers. All figures below were measured on one laptop, and the commands to
repeat them are in [the test notes](../05_LOAD_TEST_PROOFS.md).

## The problem

A customer taps "Pay" and the connection drops. Were they charged? A thousand people want the last hundred bags of rice.
Who gets one? A supplier reports a bad batch. Which shelves is it on, and who already bought it?

Each question has an easy answer on a quiet day. The work went into keeping the answer right when requests arrive twice, arrive
together, or never get a reply.

## Results

| Test | Result |
|---|---|
| 1,000 buyers, 200 at a time, for 100 items | 100 paid, 900 told it was sold out, no other failures |
| App, PostgreSQL, Redis or Kafka killed or frozen while 20 buyers keep paying | Seven outages, 6,673 paid orders, none charged twice; money, points and stock all match |
| 20 orders per second, 500 stores, 5,000 products, 2 CPU cores, 1 GB | Payment p95 27 ms, median 20 ms |
| Recomputing 529,415 stock balances from 705,884 movements | About 3 seconds, no differences |

About 470 automated backend tests run in CI on every pull request. The integration tests use real PostgreSQL, Oracle, Redis and
Elasticsearch in containers, and an in-memory Kafka broker.

## Five decisions

### 1. Keep the history, and check balances against it

Money is a double-entry ledger and stock is a list of movements. Neither is ever edited; a mistake is fixed with a new entry.
Balances are stored for speed, and a reconciliation recomputes each one from its history. This is why the tests
above can say "no differences" instead of "no errors in the log".

### 2. A missing answer is not a failure

Orders, stock and money live in separate services with separate databases, so one transaction cannot cover them. A saga runs the steps
and treats each reply as one of three: done, refused, or unknown. Refused means undo the earlier steps now. Unknown means ask again with
the same key until it is clear, because guessing either loses the customer's money or gives goods away.

**Cost:** each step is saved in its own transaction. Median payment time went from 11 to 20 ms, and forced disk writes went up
about 2.4 times. I kept it, because a slower payment is easier to live with than an unexplained one.

[ADR-014](../ADR/014-order-saga.md)

### 3. One codebase, one process or three services

The public server has 4 GB of memory, too little for several JVMs plus Oracle. The same jar runs as a single process there, or as
ledger, order and inventory services behind a gateway. Business code does not know which; calls between modules become HTTP only
when the other module runs elsewhere. Both modes are tested.

**Cost:** once the separate services have written data, there is no automated way back to one process.

[ADR-013](../ADR/013-service-split.md)

### 4. Oracle for inventory, without a second set of rules

Inventory runs on Oracle or PostgreSQL from one set of queries. Only four operations differ, and they sit behind one small interface. The
same tests run against both, so a stock rule cannot be right on one database and wrong on the other.

[ADR-015](../ADR/015-oracle-inventory.md)

### 5. Search, cache and events may fail; selling may not

If Elasticsearch is down, PostgreSQL answers the search. If Kafka is down, points arrive later. If Redis is down, shopping goes on, about two
seconds slower per request. Only losing PostgreSQL stops sales, and then the customer is told to try again within five seconds.

**Cost:** while Redis is down, an access token that was revoked works again until it expires, at most 60 minutes later. The
[runbook](../09_RUNBOOK.md) says how to cut that short.

## What the tests found

- **The gateway broke at 25 users.** Its default limit of 25 requests at a time per service made the circuit breaker treat a
  healthy service as a failed one. The first load test failed completely.
- **A fast query became slow after a few runs.** PostgreSQL switched to a general plan that compared 1,000 product codes one by one.
  Rewriting one condition took it from 138 to 4 ms.
- **Login said "wrong password" when the database was down.** Customers would have reset passwords that were fine. It now says the
  service is unavailable.
- **Two orders got the same number.** Six random characters were not enough at 35,000 orders a day. There are now eight.
- **Tuning the JVM did not help.** I compared the current settings with G1, a larger young generation and virtual threads. None was better on
  a 1 GB server, so nothing changed.

## From groceries to a vehicle supply chain

The store is a grocery chain on purpose, but the supply chain part is not specific to food.

| In Kiosq | The same problem in vehicle manufacturing |
|---|---|
| Batches, nearest expiry first | Parts and cells by production lot |
| Recall: find a batch everywhere, then pull it in one step | Tracing a faulty component to plants, warehouses and customers |
| Gas cylinders tracked by serial number through each swap | Battery packs tracked through service and replacement |
| Restock suggestions from stock events | Replenishing parts for the production line |
| Receiving, transfers, and counts approved by a second person | Inbound logistics and warehouse control |

This is a comparison, not a claim: the system has never handled vehicle parts.

## Limits

- The public demo runs as a single process with one store. The separate services, Oracle and Elasticsearch run only locally and in CI.
- All load figures come from one laptop. They show that the results are correct under pressure, not what a data center would reach.
- One store takes its payments one at a time, because they all credit the same account. At about 100 payments per second to a single
  store, p95 rose to 600 ms. Splitting that account is the next step if one store ever needs more.
- A full disk and the loss of the server were not simulated. Backups are checked by restoring them.
