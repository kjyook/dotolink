# ADR 0018: Static Web Saved-place Detail v2 Routing

## Status

Accepted

## Date

2026-09-06

## Context

Reviewed ADR 0017 makes Next.js a build-time-only Web framework and fixes relative same-origin
`/api/v1/**` routing at a trusted edge. Saved-place card detail v2 adds an authenticated
`/api/v2/saved-place-cards/{cardId}` client and must open arbitrary canonical card identifiers at
`/archive/{cardId}`. Next.js 16 static export cannot emit an unbounded set of dynamic paths, while
embedding one generated parameter in the exported App Router tree would incorrectly make that
sentinel the card identity.

The Approved `saved-place-card-detail-client-v2` contract keeps Backend authority, host-only
cookies, credentialed-CORS-off, strict Shared parsing, zero identifier telemetry and static-only
delivery. This ADR records the narrow routing mechanism selected by that contract.

## Decision

### One route-agnostic detail shell

- `[cardId]/page.tsx` statically emits exactly one invalid sentinel
  `__pinpop-detail-shell__`. The embedded framework parameter is never application identity.
- The trusted edge internally serves that one byte-identical object for exact, empty-query,
  one-raw-segment `/archive/{segment}` document requests. It does not redirect or derive a cache or
  filesystem key from the segment, so the browser address remains unchanged.
- The hydrated client snapshots `window.location.pathname`, extracts one raw segment, calls
  `decodeURIComponent` exactly once, and passes the unchanged result to the Shared canonical
  validator. It does not trim, case-fold, normalize or decode again.
- Exact `/archive` remains the existing list document. `/archive/`, extra segments, non-empty detail
  queries, backslash and NUL are 404. Malformed percent encoding is a fixed empty 400.

### Additive same-origin API routing

- This ADR supersedes only ADR 0017's v1-only route sentence: browser API namespaces are now exact
  relative same-origin `/api/v1/**` and `/api/v2/**` descendants.
- Wrong Host is rejected first. API descendants are forwarded to one configured numeric-loopback
  Backend before the static-document GET/HEAD guard, preserving method, raw query, body and
  end-to-end headers while removing Referer and hop-by-hop headers. Backend remains method, status,
  schema and authorization authority.
- Static documents accept GET/HEAD only. Detail shell and fixed edge errors are `no-store` and
  `no-referrer`; errors have an empty body and no content type.
- Backend origins, arbitrary upstreams, cross-origin credential fallback, raw identifier logs,
  storage and per-card static objects are forbidden.

### Navigation, source and deployment boundary

- Archive cards use plain anchors so arbitrary details perform a document navigation through the
  edge shell. Browser chrome Back remains native; the detail App Bar Back always document-navigates
  to exact `/archive`.
- Next runtime, Route Handlers, middleware, rewrites, Server Actions and production infrastructure
  remain absent. The repository emulator and fixed Backend double are loopback verification tools,
  not production servers.
- Actual CDN/origin configuration and deployment remain a separate high-risk Reviewed closure and
  human-approved execution boundary.

## Consequences

- Any number of canonical card IDs can use one deterministic static detail artifact without
  rebuilding or revealing identifiers in object keys.
- Application identity comes from the visible browser path and Shared validation, not the exported
  router tree. Invalid-but-decodable segments reach one indistinguishable in-app local failure with
  zero Backend detail request.
- v1 and v2 keep the same host-only cookie and CORS-off boundary, while Backend remains the only
  private API authority.
- Static edge behavior must be verified together with build inventory; a successful Next export by
  itself is not production deployment evidence.
