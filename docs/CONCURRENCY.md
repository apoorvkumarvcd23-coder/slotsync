# PostgreSQL transaction boundaries - XS05

The existing application code, migrations V1-V5 and dependencies are unchanged.
Five additional integration cases verify behavior that weaker request-only
concurrency tests could miss. They run through Spring MockMvc, real security
sessions and real PostgreSQL transactions, with no mocked database or service.
They use only the dedicated synthetic slotsync_test database selected by
FoundationIT; the normal test reset and test-only trigger cleanup still apply.

| Case | Observable acceptance |
| --- | --- |
| Four sessions, identical actor/key/payload | Hold that actor's row in a separate transaction; observe four blocked application queries in pg_stat_activity before release. Exactly one201 and three200 responses have identical full bodies and correct replay headers; one booking/audit/key commits |
| Two sessions, one actor/key, different resources | Observe both blocked transactions, then release. One201 and one409 REQUEST_KEY_REUSED; exactly one booking/audit/key |
| Failure at final idempotency insert | A test-only BEFORE INSERT trigger on idempotency_requests verifies that booking and CREATED audit already exist within the transaction, then raises. HTTP503 STORAGE_UNAVAILABLE leaves all three tables empty; the same key can retry201 and replay200 with one publication |
| Cancellation audit failure | Fail after the status UPDATE but before audit insertion. Status remains PENDING and only the creation audit/key remain. Retry plus repeat cancellation creates one transition audit |
| Approval audit failure | Same rollback check through the actual decision endpoint with APPROVED JSON. Retry plus repeat approval creates one transition audit |

The final-key trigger uses a test sequence as a nontransactional witness: value2
means it observed both earlier rows before raising. After the request transaction
rolls back, those rows must be absent. This witness is a test mechanism, not a
production persistence mechanism. Test functions, sequences and triggers are
removed in finally blocks. No runtime fault-injection endpoint was introduced.

The lock gate uses independent login sessions and a separate JDBC connection.
It polls actual PostgreSQL wait state with a ten-second deadline; it does not
assume that launching threads or sleeping briefly proves overlap. Gate release
and executor cleanup run even if an assertion fails. The requests share one
application context but use separate database transactions. This is not a
multi-JVM deployment, saturation test, fairness guarantee or throughput result.

Run all checks with Java21 and Docker:

```powershell
./mvnw.cmd -B -ntp verify
```

Linux uses `./mvnw -B -ntp verify`. Testcontainers starts PostgreSQL17;
native verification separately uses an owned PostgreSQL18 cluster. An explicit
SLOTSYNC_TEST_DB_URL must end in /slotsync_test and select a disposable database:
the suite resets its synthetic tables and installs temporary failure triggers.
Do not point it at an application database.

Current native observations are [recorded separately](concurrency-native-2026-12-07.json).
CI retains standard Failsafe XML/text reports for every new case, alongside the
existing actual browser/UAT/restart evidence. Valid replay continues to return
the originally stored create response after cancellation or approval; it is not
a fresh booking-status query. Existing role/ownership, overlap, bounded whole-
transaction deadlock retries and restart gates remain required.

These are regression gates for S05/S06. Full S17 resource/load measurement,
multi-process races, larger contention matrices, broader recovery and v1 release
acceptance remain open. No new benchmark result or production scale is claimed.
