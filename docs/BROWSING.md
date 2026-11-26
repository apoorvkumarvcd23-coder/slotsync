# Bounded browsing — XS03

`GET /api/resources`, `/api/bookings` and `/api/approvals` still return JSON
arrays. Each query returns at most `limit + 1` rows to the application, which
returns at most `limit` in the HTTP response. This does not bound database scan
or sort work for a substring search.
`limit` is an integer from 1 to 100, default 100 for existing API clients; the
React screens request 20. No total-count or offset scan is required.

If another page exists, `X-Next-Cursor` contains an opaque URL-safe token. Send
it as `after` with the same filters and limit; the last page omits the header.
All successful lists use `Cache-Control: no-store`. Invalid limits, unsupported
filter values, oversized search text or invalid/mismatched cursors return 400.

| Endpoint | Access | Filters | Order |
| --- | --- | --- | --- |
| `/api/resources` | Public, active resources only | `type=ROOM` or `EQUIPMENT`; `q` | Resource code, then UUID, ascending |
| `/api/bookings` | Current enabled requester, own rows only | `status=PENDING`, `APPROVED`, `CANCELLED` or `REJECTED`; `q` | UTC start and UUID, both descending |
| `/api/approvals` | Current enabled approver, pending requests other than their own | `q` | UTC start and UUID, both ascending |

`q` is a trimmed, literal, case-insensitive substring of resource code, name or
location. It is at most 100 characters with no control characters. SQL values
are bound parameters; `%` and `_` are ordinary search text, not wildcards.
No owner-ID query can override requester ownership. Role and enabled-state
checks read current account state on each private list, even for an old session.
Approvers intentionally see eligible requests from other users; requester
booking lists do not expose them.

Cursors bind the collection, filters, limit and private actor. Reset to the
first page after changing filters or account. Tokens encode a query fingerprint
and position; they are not signed authorization credentials. A client may
reposition its own query, but SQL still applies ownership/role/status rules.
Stable unique tie breakers prevent duplicates or skipped tied timestamps on an
unchanged dataset. An insertion before the anchor does not shift the next page.
These are live queries, not a cross-request snapshot: later insertions, edits or
status changes may change later pages. Refresh starts a new traversal.

The catalogue, own bookings and approval screens provide previous/next controls
and resource search; own bookings also filter status. Filter changes and writes
restart the traversal. A create/cancel/decision refreshes server-filtered results
rather than inserting a row into a view it might no longer match. Requests are
aborted on query/account changes, and late responses cannot replace the current
actor's rows. The selected catalogue resource remains available in the booking
form while browsing another resource page. Counts describe the current page.

## Verification

Five real PostgreSQL cases in `BookingIT` cover 105-resource caps/filtering,
literal search/inactive rows, tied-time requester traversal and foreign-actor
cursor denial, approval eligibility/current-role denial, malformed bounds and
cursors, disabled users and an insertion before a resource anchor. The existing
transaction/race, policy and mapped CSV checks remain required.

`usePagedList.test.tsx` checks cursor navigation, filter resets, late responses
after an actor change, malformed pages and retry. The actual Chromium scenario
`frontend/e2e/zz-pagination.spec.ts` imports 30 synthetic resources, creates 25
own bookings and one stranger booking with tied starts, and checks catalogue,
requester and approver page sizes, filter reset and mutation refresh through
React/Spring/PostgreSQL. Its `pagination.json` and two screenshots are retained
with the existing workflow/UAT/restart evidence in CI. Fault adapters or React
mocks are not substitutes for that full application run. The [native report](browsing-native-2026-11-27.json)
records PostgreSQL 18/Java 21 checks separately from Linux PostgreSQL 17 CI.

This increment does not add arbitrary sorting, date-range filtering, total
counts, snapshot exports, a production-scale load claim or full December release
acceptance. Schema migrations V1–V5 and dependencies are unchanged.
