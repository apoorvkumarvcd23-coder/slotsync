# Audit export and traceability - XS04

The administration workspace offers **Download audit JSON**. It calls the same
authenticated origin as the application, with no credentials embedded in a URL.
The download contains live stored events; only synthetic demo examples and
verification summaries belong in this public repository.

## Export contract

`GET /api/admin/audit/export?limit=1000&entityId=<optional-exact-id>` requires an
enabled current administrator. A stale session role cannot bypass that check.
The response is an attachment named `slotsync-audit.json`, with JSON content
type and `Cache-Control: no-store`. Limits are integers 1-1000, default 1000;
the optional exact entity ID is trimmed, at most 100 characters and bound as a
SQL parameter. It does not accept arbitrary SQL, action expressions or dates.

The version1 envelope has `schemaVersion`, `generatedAt`, `limit`, `returned`,
`truncated`, `entityId` and `events`. Empty exports explicitly contain zero rows.
One extra row determines `truncated`; the API returns at most the chosen limit.
There is no hidden promise of complete history: older events can be omitted and
there is no pagination/archive facility in this increment. Entity filtering can
isolate a booking UUID, policy version or import batch UUID. Each request uses a
single ordered statement; `generatedAt` is generation time, not an as-of cutoff
or stable snapshot across requests. Sorting can scan more rows than returned.

Events combine booking and administrator audit tables, ordered by timestamp
descending, UUID ascending, then category. `category` plus `id` identifies a
source event across both tables. `actor` is the joined current username,
`action` names the stored transition, `entityId` links the business record,
`createdAt` is UTC, and `details` is a JSON object rather than an escaped string.
No session tokens, passwords, raw CSV or idempotency credentials are exported.
The older `/api/admin/audit` array/latest 200 UI remains compatible.

## Configuration diffs

New `POLICY_CHANGED` details retain `previousVersion` and legacy `policy`, and
add `before`, `after` and `changes`. The changes map includes only changed
duration, approval, horizon, weekday or opening/closing-time fields, each with
`from`/`to`. A no-op save emits no event; failed transactional changes leave no
partial policy/audit. Older stored details remain readable and are exported as
stored. Missing historical before-values are not reconstructed or invented.
Booking details retain their status `from`/`to`; imports retain reconciled counts.

## Requirement to configuration, execution and issue links

| Requirement | Configuration/API and code | Executable evidence | Observed boundary / issue |
| --- | --- | --- | --- |
| AUD01 administrator can download traceable events | `AuditExportService`, `/api/admin/audit/export`; UI download link | `WorkflowIT.auditExportContainsPolicyBeforeAfterAndOnlyChangedFieldsWithoutWriting`, `frontend/e2e/audit.spec.ts`; artifact `audit-export.json` | EXP01 resolved: export was absent; download now has schema/limits/provenance and explicit truncation |
| AUD02 export is bounded, exact-filtered and read-only | Limit1-1000; exact `entityId`; two-table ordered query | `WorkflowIT.auditExportIsBoundedFilteredStableAndExplicitlyTruncated` uses 1002 tied-time events; invalid/empty tests | No complete-history, cross-request snapshot or total DB scan bound claim |
| AUD03 current roles govern access | Current enabled admin checked in transaction | `WorkflowIT.auditExportRejectsWrongRolesAndRevokedAdminSessions`; actual browser requester/anonymous denials | Current role/enablement is authoritative, including stale sessions |
| CFG01 prospective policy has a verifiable diff | Versioned duration, approval and weekly schedule; `AdminService.policyChanges` | New diff test plus existing `WorkflowIT.policyIsProspectiveAndSnapshotsAreRetained`, UAT01/UAT05 | DIFF01 resolved for new events; old stored details are preserved without fabricated before-values |
| IMP01 imports reconcile without duplicate resources | Mapped preview/apply; immutable batches and current audit counts | [mapped CSV contract](ADMIN_WORKFLOWS.md#mapped-source-columns--xs02), UAT02/UAT05 | Create-only resources; replay adds no resource/import event |
| BOOK01 conflicts/transitions remain transactional | PostgreSQL exclusion constraint, actor-key replay, approval/cancel API | [formal UAT03/UAT04/UAT05](CORE_UAT.md), PostgreSQL integration suite | No booking/audit partial-write or exactly-once network claim |
| OPS01 stored audit export survives app restart | `scripts/check_persistence.py` records and compares typed export after removing only generation time | Actual app-process restart step and `workflow-restart.json` | Same database and exact event details/IDs preserved; this is not a backup/restore drill |

Five new PostgreSQL cases cover the export/diff boundaries, and one new React
case verifies the visible download. The actual browser case downloads/parses the
file, checks before/after values and entity filtering, denies other roles and
verifies credentials are absent. Existing PostgreSQL/React/browser, five-case
UAT, weekly-policy and all-role restart gates remain required. The native
[evidence summary](audit-native-2026-12-03.json) distinguishes Windows PG18 from
clean Linux PG17/Testcontainers CI. The core release tag is unchanged; complete
S01-S17/v1 acceptance, deeper concurrency/recovery and full handover remain open.

## Development dependency repair

The same verification found locked `ws` 8.22.1 in development tooling. It was
updated to 8.23.1 without changing direct package versions; npm audit reports zero
advisories at verification time. [GHSA-37g9-w4hg-h9qr](https://github.com/advisories/GHSA-37g9-w4hg-h9qr)
describes the affected automatic-pong memory exhaustion issue and patched 8.23.0.
This is a dependency repair, not proof that the application has no vulnerabilities.
