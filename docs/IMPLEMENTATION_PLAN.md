# SlotSync — December 2026 implementation plan

## Immediate core milestone — 17 November 2026

The core is needed for resume demonstrations within the next ten days; December
is the extension/hardening phase. Build a working Java/Spring/PostgreSQL/React
slice with seeded roles, database-enforced conflict checks, idempotent bookings,
approval/cancel flow, basic configurable duration/approval policy, resource CSV
preview/apply and audit/UAT evidence. Core work is scheduled on 7, 9, 13 and
16 November, with final acceptance on 17 November. Richer mapping/policy rules,
load testing and full v1 hardening follow afterwards. A health endpoint alone
is not the resume-ready core. The detailed table below describes full v1
capabilities; partial core slices do not automatically complete every v1 item.

## Current extension — XS01

Current main adds [versioned UTC weekly opening hours and booking horizon](WEEKLY_POLICY.md):
admin configuration, prospective booking enforcement, historical policy/replay
preservation and executable HTTP/browser regressions. v0.1.0 was accepted
18 November; its tag is unchanged. Exception calendars, campus-local time zones,
split/overnight windows and full v1 acceptance remain outside this increment.

## Starting point and purpose

### XS05 concurrency and rollback regression gates - 7 December

S05/S06 now have five additional real PostgreSQL integration cases. Tests gate
independent sessions on a held actor row and observe all waiting transactions
before release, then check identical-key replay or conflicting-key outcomes.
A final request-key failure rolls back already inserted booking/audit rows;
cancel/approval audit failures preserve pending state and retry once.
These checks verify existing transactional behavior without changing application
code, migrations or dependencies. See [scope and evidence](CONCURRENCY.md).
Multi-JVM load, throughput measurement and full S17/v1 gates remain open.

### XS04 audit diffs and traceability - 3 December

S14 now has an executable [requirement/config/UAT/issue handover](AUDIT_HANDOVER.md)
and admin-only JSON export. A bounded latest 1-1000-row query combines both audit
tables with exact entity filtering, structured details and explicit truncation.
New policy events retain before/after and changed business fields without
rewriting legacy rows or migrations. Five new PostgreSQL cases, a React case,
actual browser download and export equality across app restart provide evidence.
This is not full-history archiving, a stable multi-request snapshot, immutable
account naming or a complete v1 handover. Broader release gates remain open.

### XS03 bounded list filters and pagination — 27 November

Resource, requester booking and approval lists now support bounded keyset
traversal with stable unique tie breakers and query/actor-bound cursors.
Resource substring/type filters and booking status filters execute in SQL;
ownership and current account roles remain server-enforced. All three React
screens use 20-row pages, filter resets and aborted stale requests. Mutations
refresh the filtered first page. Existing API array shapes remain, with default
100/max100 and a next-cursor header. See [the contract and checks](BROWSING.md).
This extends S09/S10 without changing migrations/dependencies; live pages are
not a snapshot export, arbitrary sorting/date filters or full v1 acceptance.

### XS02 mapped CSV preview, apply and reconciliation — 23 November

The admin UI and preview endpoint accept an explicit five-field source-header
mapping with bounded extra columns. Source-row/source-column diagnostics and
accepted/rejected counts reconcile; immutable previews bind the CSV and mapping
to actor-scoped replay identity. Reordered mapping keys reuse one batch, while
changed field assignments create distinct previews. Atomic apply/replay and
legacy stored previews remain compatible without changing migrations V1–V5.
This extends S12/S13 within create-only resource imports; it does not implement
resource updates, booking/user imports or arbitrary transformations. See
[the contract and checks](ADMIN_WORKFLOWS.md#mapped-source-columns--xs02).

### Core acceptance — 17 November 2026

The [bounded core acceptance/claim ledger](CORE_ACCEPTANCE.md) records the clean
clone, real PostgreSQL/browser/UAT evidence and precise remaining December scope.
Only a reviewed acceptance commit whose full CI passes may receive v0.1.0.
The earlier dated slices below remain historical; they do not imply full v1.0.0.

### Implemented core slices — 13 November 2026

The requester workflow now extends to versioned duration/approval configuration,
approver decisions, bounded create-only CSV preview/atomic apply/replay and admin
audit browsing. See [workflow contracts](ADMIN_WORKFLOWS.md) and the
[claim-to-code/check ledger](CLAIM_EVIDENCE.md). [Formal CORE10 UAT](CORE_UAT.md)
is verified on 16 November; final 17 November acceptance remains. Broader December policy/mapping/recovery features
are not counted complete. The following starting-point text is historical.

No SlotSync repository or implementation was found in the connected GitHub
account on 7 November. This is a greenfield build plan derived from the existing
resource-booking commitments, not evidence of delivered Java or customer work.

Build a campus room/equipment booking application. A requester finds a resource,
submits a time slot, gets an approval decision and can cancel. An administrator
changes policies and imports resources without source-code edits.

## Bounded v1

Use **Java 21, Spring Boot, Spring Security, JPA/Flyway, PostgreSQL 17, React and
TypeScript**. Pin a compatible stable Spring Boot release and Maven wrapper in
the first task; the current official requirements support Java 21. Use one
backend, one database and a simple frontend, with same-origin routing in Docker.
Avoid microservices, Kubernetes, payments, external calendars and notifications.

Roles: requester, approver and administrator. Use local accounts with hashed
passwords, generated ignored seed credentials and server sessions with secure
cookie settings and CSRF protection. Scope object access by actor/role; a role
check alone must not permit access to another user's booking.

Core records:

- `users`, `roles`, `resources`, `resource_types`, `policy_versions`;
- `bookings` with owner, resource, UTC start/end, status and policy snapshot;
- `idempotency_requests` with actor/key uniqueness, canonical payload hash and
  stored response; `audit_events`; `import_batches` and import rows.

Reservations use timezone-aware half-open intervals `[start,end)`, with
`start < end`. PostgreSQL must enforce non-overlap per resource using a GiST
exclusion constraint and `btree_gist`; pending and approved bookings hold a slot.
Rejected/cancelled bookings do not. Adjacent slots are allowed. Store UTC and
display the user's explicit time zone; never silently assume UTC for naive input.

State transitions: `PENDING -> APPROVED | REJECTED | CANCELLED`, and
`APPROVED -> CANCELLED`. Repeated transitions return the existing result where
appropriate; invalid transitions fail without partial writes. Approval rules
must specify whether self-approval is forbidden. All booking changes and audit
events commit together. Map database conflicts to a stable HTTP 409 response.

## Interfaces and workflow

Provide session/login/logout, resources/availability, create/list/cancel bookings,
approval decisions, policy configuration, CSV preview/apply and audit endpoints.
Publish OpenAPI with permission and conflict examples. Screens: login, resource
list/availability, booking form and own bookings, approval queue, admin settings,
CSV preview/errors and audit history.

Configuration includes resource type, maximum duration, booking horizon,
opening hours and approval requirement. Validate policy edits and retain a
version reference on existing bookings. Apply changes prospectively by default;
do not silently cancel existing reservations.

CSV v1 imports resource metadata only. Map columns, validate rows and show
accepted/rejected counts before applying. Reject an invalid batch atomically;
replaying an already applied batch must not duplicate resources. Record who
applied it and reconcile input/output counts. Do not import bookings or users
in this version.

## Task sequence and acceptance

| ID | Work unit | Observable acceptance |
| --- | --- | --- |
| S01 | Maven/Spring/React skeleton, PostgreSQL Compose, Flyway and CI | Clean checkout builds; health check detects database readiness; versions pinned |
| S02 | Resource/booking schema and range constraint | Real PostgreSQL rejects overlapping active intervals; adjacent intervals pass |
| S03 | Accounts, sessions and three roles | Anonymous, wrong-role and wrong-owner requests are denied; no credentials committed |
| S04 | Transactional create/cancel API | Cancel frees a slot; validation and conflict responses match OpenAPI |
| S05 | Actor-scoped idempotency | Same key/payload replays one result; changed payload returns 409; simultaneous replay is safe |
| S06 | Concurrency, audit and rollback | Concurrent overlapping submissions yield one booking; injected failure leaves no partial audit/booking |
| S07 | Versioned resource policy API | Admin edits are validated and affect new requests; old bookings retain policy version |
| S08 | Approval/rejection transitions | Forbidden self/wrong-role decisions fail; duplicate approvals produce one transition |
| S09 | Requester React screens | Browser can log in, find availability, book, see 409 feedback and cancel |
| S10 | Approver React screens | Queue and decisions reflect persisted state and permission failures |
| S11 | Administrator configuration UI | Resource/policy edits work through UI and survive restart |
| S12 | CSV mapping and preview | Malformed values, duplicate IDs and missing columns have row-level errors and counts |
| S13 | Atomic import apply/replay | Invalid batch changes nothing; valid replay does not duplicate resources |
| S14 | Requirements/workflow/UAT pack | Each requirement maps to config/API, UAT case, execution result and issue resolution |
| S15 | Browser end-to-end suite | Requester/approver/admin flows and a booking conflict pass against real PostgreSQL |
| S16 | Clean-clone Docker and recovery | Generated seed users, migrations, volume restart and documented reset work from scratch |
| S17 | Release gate, measurement and handover | All tests/UAT pass; bounded concurrency report records hardware, workload and actual observations |

## Release evidence

`./mvnw verify` (or `mvnw.cmd verify`) runs JUnit and Testcontainers PostgreSQL
integration checks. Frontend checks build and execute browser tests against the
real service/database. CI uses synthetic data, not employer systems. Include a
five-minute demo: configure a resource, reject an invalid import, import a valid
batch, submit concurrent/conflicting bookings, approve and cancel.

`v1.0.0` requires S01–S17 acceptance, setup/runbook, architecture/ER diagram,
requirements-to-UAT matrix, a resolved issue log and real screenshots. Expected
completion is late December; no production scale or business savings are claimed.

Design reference: [PostgreSQL range constraints](https://www.postgresql.org/docs/current/rangetypes.html#RANGETYPES-CONSTRAINT)
and [Spring Boot system requirements](https://docs.spring.io/spring-boot/system-requirements.html).
