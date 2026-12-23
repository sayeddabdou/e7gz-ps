# E7GZ PS
# API ARCHITECTURE & CONTRACT MAP v1.1

**Updated:** 25 September 2026 — names and mechanics aligned to physical model v1.1.27 (`04`, `ADR-026`–`ADR-028`).
**Updated:** 2 October 2026 — Venue/Admin browser session in an HttpOnly cookie (`§2`, `ADR-029`); Sprint 1 contract decisions (E7-22): venue marketplace status actions, venue account creation, resource creation, Activities view-only, three new error codes (`§1.5`, `§4.2`, `§5`).
**Updated:** 5 October 2026 — Sprint 2 contract decisions (E7-39): `BOOKING_STATE_CHANGED` (`§1.5`), booking price quote (`§3.3`), device revoke (`§3.4`), venue booking detail, Web Push subscription routes and stream authentication (`§4.1`).
**Updated:** 10 October 2026 — E7-43 decisions: admin "try again" for a dead-lettered notification delivery (`§5`) and `NOTIFICATION_DELIVERY_NOT_DEAD_LETTER` (`§1.5`).
**Updated:** 11 October 2026 — Sprint 3 contract decisions (E7-54): phone change confirm route, password reset by phone OTP, email routes kept as stubs (`§3.1`); venue-side Late Confirm codes (`§4.1`).
**Updated:** 12 October 2026 — E7-58 decision: the neutral Late Confirm failure records `LATE_CONFIRM_FAILED_BOOKING_LIMIT` only for the 4-commitment limit; a ban or deactivated account records no booking event (`§4.1`).
**Updated:** 15 October 2026 — E7-56 decisions: admin alert list and acknowledge routes (`§5`) and `ADMIN_ALERT_ALREADY_ACKNOWLEDGED` (`§1.5`).
**Updated:** 16 October 2026 — E7-57: `verify-phone` takes `password` for a code from `otp/send` (`§3.1`).
**Updated:** 17 October 2026 — Sprint 4 contract decisions (E7-65): `ADMIN_ACTION_NOT_ALLOWED` (`§1.5`); admin users, trust, ban, attendance, wallet, points, referral and points-settings routes (`§5`); global rules joined on 20 October 2026 (`§5`).
**Updated:** 19 November 2026 — Sprint 5 contract decisions (E7-77): `OPERATIONAL_STATE_CHANGED` (`§1.5`); venue lists of closures, maintenance and emergencies, preview + commit for closures and for emergency extend and convert, an Emergency's opening-hours change through the hours commit (`§4.2`); read-only admin owner-review and emergency lists, the venue-account list, and the `Idempotency-Key` on venue-account disable and enable (`§5`). Details: `packages/api-client/SPRINT-5-CONTRACT.md`.
**Updated:** 2 December 2026 — Sprint 7 contract (E7-98): the routes E7-102, E7-103 and E7-104 built before the contract are listed — review author blocks and the customer's own review (`§3.2`, `§3.4`), the deletion-request read (`§3.1`), the admin review detail and the two reports (`§5`); the admin Dashboard, Global Bookings, booking remediation, No-show Records, notifications and Global Search are defined, and Settings has no route of its own (`§5`); Product Owner decisions of 2 December 2026. Details: `packages/api-client/SPRINT-7-CONTRACT.md`.

**Style.** REST + JSON over HTTPS, base `/api/v1`, OpenAPI 3.1 generated from code, typed TypeScript clients generated for all three surfaces (`ADR-012`).

---

# 1. CONVENTIONS

## 1.1 Three surface-scoped route groups

| Group | Principal | Notes |
|---|---|---|
| `/api/v1/customer/**` | Customer | capability decided by account state — Unverified / Verified / Banned (`FRS §2.11`) |
| `/api/v1/venue/**` | Venue Account | one shared account; `DISABLED` blocks every ordinary action (`FR-VEN-08`) |
| `/api/v1/admin/**` | Platform Admin | reserved actions per `FRS §2.10` |

**Separate DTOs per group, always.** A customer DTO and a venue DTO for the same booking are different Java types with different fields. This is how `NFR-18` (contact visibility) and `NFR-19` (neutral Late Confirm errors) become structural: the venue DTO has no field that could carry the customer's other commitments, so it cannot leak one.

## 1.2 Request rules

| Rule | Detail |
|---|---|
| Auth | `Authorization: Bearer <access JWT>` on everything except registration, login, OTP and public discovery |
| Idempotency | `Idempotency-Key: <uuid>` **required** on every commitment-strengthening, money- or points-moving write (`ADR-015`) |
| Correlation | `X-Correlation-Id` accepted; generated when absent; echoed on every response and written to every audit record (`NFR-32`) |
| Owner Password | supplied in the **request body** of the protected command, never a header, never a token (`ADR-011`) |
| Time | every instant is RFC 3339 UTC with `Z`. Clients never send "remaining seconds" and never receive them |
| Money | decimal string with 2 places plus `"currency": "EGP"` — never a float (`NFR-25`) |
| Paging | cursor-based: `?cursor=&limit=` with `nextCursor` in the response |
| Language | `Accept-Language` is accepted and **ignored for content** — the backend returns codes only (`ADR-021`) |

## 1.3 Response envelope

```jsonc
// success
{ "data": { ... }, "meta": { "correlationId": "018f…", "serverTime": "2026-09-19T17:04:11Z" } }

// failure
{ "error": {
    "code": "BOOKING_LEAD_TIME_TOO_SHORT",   // closed ApiErrorCode enum — never a reason code
    "field": "startAt",                       // when a specific input is at fault
    "details": { "minimumLeadMinutes": 15 }   // machine-readable, never prose
  },
  "meta": { "correlationId": "018f…", "serverTime": "…" } }
```

**No user-facing sentence ever appears in a response.** Each surface owns its message catalogue keyed by `code` (`ADR-021`, `NFR-33`, `NFR-34`).

## 1.4 Status codes

| Code | Used for |
|---|---|
| `200` / `201` | success |
| `400` | malformed request |
| `401` / `403` | unauthenticated / not permitted for this actor or account state |
| `404` | not found, or not visible to this principal |
| `409` | **the slot or commitment was taken between display and commit** — `FR-AVL-11`'s expected failure |
| `422` | a Product predicate refused the action — the large majority of domain failures |
| `423` | Owner Password required or invalid for a protected action |
| `429` | rate limited — OTP, Owner Password, login, general |
| `500` | unexpected; carries only a correlation ID |

`409` and `422` are deliberately distinct: `409` means *try another slot*, `422` means *this request can never succeed as written*.

## 1.5 The error code enum (`ADR-016`)

`ApiErrorCode` is a **third, separate** closed enum, distinct from `BookingTerminalReason` and `BookingEventType` (`FR-AUD-13`).

Representative members, each traced:

| Code | HTTP | Source |
|---|---|---|
| `PHONE_VERIFICATION_REQUIRED` | 403 | `FR-ACC-03` |
| `OTP_INVALID` · `OTP_EXPIRED` · `OTP_ATTEMPTS_EXCEEDED` · `OTP_RESEND_TOO_SOON` · `OTP_HOURLY_LIMIT_REACHED` | 422 / 429 | `FR-ACC-04` |
| `USERNAME_TAKEN` · `USERNAME_COOLDOWN_ACTIVE` | 422 | `FR-ACC-06`, `FR-ACC-07` |
| `PHONE_TAKEN` | 422 | `FR-ACC-01` — Phone is unique; Product Owner decision, 30 Sep 2026 (E7-13). Database: `uq_user_account_phone_e164` |
| `ACCOUNT_BANNED_FOR_THIS_ACTION` | 403 | `FR-ACC-17` |
| `BOOKING_LEAD_TIME_TOO_SHORT` | 422 | `FR-BOK-02` |
| `BOOKING_DURATION_INVALID` | 422 | `FR-BOK-01` |
| `COMMITMENT_LIMIT_REACHED` | 422 | `FR-BOK-03` |
| `OVERLAPPING_COMMITMENT` | 422 | `FR-BOK-04` |
| `INTERVAL_NOT_WITHIN_ONE_SESSION` | 422 | `FR-BOK-05` |
| `ONLINE_INTAKE_WINDOW_CLOSED` | 422 | `FR-BOK-09` |
| `VENUE_NOT_ELIGIBLE_FOR_NEW_ACTIVITY` | 422 | `FR-BOK-11`, category A |
| `RESOURCE_NOT_ELIGIBLE` | 422 | `FR-AVL-06` |
| `VENUE_SELLING_BLOCK_ACTIVE` · `RESOURCE_SELLING_BLOCK_ACTIVE` | 422 | `FR-AVL-07` |
| `SLOT_NO_LONGER_AVAILABLE` | **409** | `FR-AVL-11` |
| `DEADLINE_PASSED` | 422 | `FR-AVL-15` |
| `CUSTOMER_NOT_ELIGIBLE_FOR_LATE_CONFIRM` | 422 | **the neutral code** — `FR-LCF-05`, `NFR-19` |
| `LATE_CONFIRM_RESOURCE_CONFLICT` · `LATE_CONFIRM_CUSTOMER_CONFLICT` | 409 | `FR-LCF-16`, `FR-LCF-17` |
| `MANUAL_BOOKING_PRICING_CONFIGURATION_MISSING` | 422 | `FR-MAN-10` — **error code only**, never an event or reason |
| `MANUAL_BOOKING_BACKDATING_NOT_ALLOWED` | 422 | `FR-MAN-05` |
| `CHECK_IN_WINDOW_CLOSED` · `LATE_PRESENT_NOT_AVAILABLE` · `NO_SHOW_NOT_AVAILABLE` | 422 | `FR-ATT-02`…`FR-ATT-04` |
| `ATTENDANCE_REVERSAL_REQUIRES_ADMIN` | 403 | `FR-ATT-11` |
| `OWNER_PASSWORD_REQUIRED` · `OWNER_PASSWORD_INVALID` | 423 | `FR-VEN-02`, `FR-VEN-03` |
| `OWNER_PASSWORD_LOCKED` | 423 | PCR-012 — the long lock: 3 short lockouts within 24 hours lock every Owner-PIN action of the venue until the Platform Admin resets the Owner PIN; the same answer for a right and a wrong PIN. The 15-minute lockout keeps `RATE_LIMITED` (PO decision 16 Nov 2026; E7-121) |
| `RESOURCE_HAS_BLOCKING_RESERVATIONS` | 422 | `FR-VEN-14` |
| `TOURNAMENT_CONFLICT_BLOCKS_SAVE` | 422 | `FR-VEN-27`, `FR-VEN-32` |
| `AFFECTED_SET_CHANGED_REFRESH_PREVIEW` | 409 | `FR-VEN-26` |
| `CLOSURE_OVERLAPS_ACTIVE_SESSION` | 422 | `FR-VEN-31` |
| `MAINTENANCE_OVERLAPS_RESERVATION` | 422 | `FR-OPS-02` |
| `EMERGENCY_EXPECTED_END_OUT_OF_SESSION` | 422 | `FR-OPS-07` |
| `EMERGENCY_CANNOT_END_RESOURCE_NOT_OPERATIONAL` | 422 | `FR-OPS-20`, `FR-OPS-21` |
| `CONVERSION_TARGET_NOT_ALLOWED` | 422 | `FR-OPS-23` |
| `OWNER_REVIEW_RESOLUTION_BLOCKED` | 422 | `FR-OPS-33`, `FR-OPS-43` |
| `TOURNAMENT_CREATION_CUTOFF_PASSED` | 422 | `FR-TRN-03` |
| `VERIFIED_PLAYER_REQUIRED` | 403 | `FR-TRN-02` |
| `PENDING_TOURNAMENT_REQUEST_EXISTS` · `TOURNAMENT_RETRY_COOLDOWN_ACTIVE` | 422 | `FR-TRN-11` |
| `TOURNAMENT_CAPACITY_REACHED` · `TOURNAMENT_JOIN_WINDOW_CLOSED` | 422 | `FR-TRN-12`, `FR-TRN-26` — capacity uses `capacityOccupiedCount(now)`, so a pre-start `INELIGIBLE/BAN` reserved slot still occupies capacity |
| `TOURNAMENT_RESOURCE_CONFLICT` | 409 | `FR-TRN-08` |
| `REVIEW_COOLDOWN_ACTIVE` | 422 | `FR-REV-07` |
| `REVIEW_REPORT_ALREADY_OPEN` | 422 | `FR-REV-11` — one unresolved report per reporter per Review |
| `AREA_HAS_ACTIVE_VENUES` · `AREA_INACTIVE` | 422 | `FR-VEN-47` |
| `AREA_NAME_TAKEN` | 422 | `FR-VEN-12` — another area already has this name, trimmed and case-insensitive. Database: `ux_area_name_normalized`. Product Owner decision, 2 Oct 2026 (E7-23) |
| `VENUE_LOGIN_IDENTIFIER_TAKEN` | 422 | `FR-VEN-01`, `FR-ADM-02` — Product Owner decision, 2 Oct 2026 (E7-22). Database: `ux_venue_login_normalized` |
| `VENUE_ACCOUNT_ALREADY_EXISTS` | 422 | `FR-VEN-01` — one shared account per venue; Product Owner decision, 2 Oct 2026 (E7-22). Database: `uq_venue_account_venue` |
| `MARKETPLACE_STATUS_CHANGE_NOT_ALLOWED` | 422 | `FR-VEN-07` — the venue's current status does not allow the change (e.g. completing onboarding twice, or moving to the status it already has); Product Owner decision, 2 Oct 2026 (E7-22) |
| `VENUE_ACTIVITY_IN_USE` | 422 | `FR-ADM-02` — an activity removed from a venue still has rooms, prices or availability. Database: `fk_resource_venue_activity`, `fk_default_price_venue_activity`, `fk_venue_activity_availability_venue_activity`. Product Owner decision, 2 Oct 2026 (E7-23) |
| `VENUE_IMAGE_NOT_ACCEPTED` | 422 | PCR-005 — the photo is not JPEG, PNG or WebP, or is larger than the configured maximum (5 MB); `error.field` names `contentType` or `sizeBytes`. Product Owner decision, 2 Oct 2026. Also at confirm, without a field, when the picture is larger than the configured maximum of 50 megapixels (PO decision 3 Oct 2026) |
| `VENUE_IMAGE_LIMIT_REACHED` | 422 | PCR-005 — the venue already has the configured maximum of visible photos (10). Product Owner decision, 2 Oct 2026 |
| `VENUE_IMAGE_NOT_UPLOADED` | 422 | PCR-005 — confirm was called before the file reached object storage, or the stored file does not match the declared type/size. Product Owner decision, 2 Oct 2026 |
| `ACCOUNT_DELETED` | 403 | `FR-ACC-10` — any command against an anonymised account |
| `REVIEW_ALREADY_EXISTS` | 422 | `FR-REV-03` |
| `REVIEW_REMOVED_NOT_RESTORABLE` | 422 | `FR-REV-04` |
| `IDEMPOTENCY_KEY_REUSED` | 422 | `ADR-015` |
| `BOOKING_STATE_CHANGED` | **409** | the booking is no longer in the state the action needs (e.g. the customer cancelled a second before the venue's Accept): refresh and look again. Used by customer cancel, venue accept / reject / reject after expiry and cancel manual. Product Owner decision, 5 Oct 2026 (E7-39) |
| `NOTIFICATION_DELIVERY_NOT_DEAD_LETTER` | **409** | admin "try again" on a delivery that is not `DEAD_LETTER` (already sent, or still being retried by the system): there is nothing to retry. Product Owner decision, 10 Oct 2026 (E7-43) |
| `ADMIN_ALERT_ALREADY_ACKNOWLEDGED` | **409** | an admin acknowledges an alert another admin already acknowledged (one acknowledgement per alert, `admin.acknowledge_alert`); the same admin acknowledging again returns the alert. Product Owner decision, 15 Oct 2026 (E7-56) |
| `CUSTOMER_NOT_ELIGIBLE` | 422 | `FR-BOK-14` — the venue's Accept fails the always-on customer check (banned, deleted or restricted); the booking stays PENDING, nothing is cancelled. Neutral: the venue is never told why. Product Owner decision D9, 10 Oct 2026 (E7-47) |
| `ADMIN_ACTION_NOT_ALLOWED` | **409** | a Platform Admin trust, Verified Player, attendance or referral action the target's current state no longer allows (a ban no longer `ACTIVE`, a Verified Player status that does not allow the transition, a referral already `INVALID`, evidence that does not exist, a ban still supported by trust history): refresh and look again. One general code for all of them. Product Owner decision D5, 17 Oct 2026 (E7-65) |
| `OPERATIONAL_STATE_CHANGED` | **409** | a venue action on an Emergency or an Owner Review that is no longer in the state it needs (extending, ending or converting an Emergency another staff member already ended or converted, resolving an Owner Review already resolved): refresh and look again. One general code for both. Product Owner decision, 19 Nov 2026 (E7-77) |

**General codes** — Product Owner decision, 29 Sep 2026 (E7-12). Used only where no more specific code above applies:

| Code | HTTP | Used for |
|---|---|---|
| `VALIDATION_FAILED` | 400 | malformed or invalid request (unreadable body, bad parameter, failed validation, unsupported method or media type); `error.field` names the input when exactly one is at fault, otherwise `details.fields` lists them |
| `UNAUTHENTICATED` | 401 | missing, invalid or expired access token |
| `FORBIDDEN` | 403 | not permitted for this actor or account state |
| `NOT_FOUND` | 404 | not found, or not visible to this principal |
| `RATE_LIMITED` | 429 | a request rate limit of §6 other than the OTP limits, which keep their `OTP_*` codes |

There is **no public code for `500`**: its body is `{ "meta": { "correlationId", "serverTime" } }` only — no code, message, SQL or stack trace.

**Database guard exceptions** (`ADR-026`). The database re-asserts many of these rules. The API layer maps each guard exception to the matching code above (for example the Online intake guard → `ONLINE_INTAKE_WINDOW_CLOSED`, the username guard → `USERNAME_COOLDOWN_ACTIVE`, the OTP guard → the `OTP_*` codes, `ex_no_double_booking` → `SLOT_NO_LONGER_AVAILABLE`). A guard exception the application did not anticipate is a defect: it returns `500` with the correlation ID and raises a Sev-2 alert.

The mapping never reads message text. A Product guard raises SQLSTATE `P0001` with a stable identifier in the PostgreSQL diagnostic field `CONSTRAINT` (`gd_…`, physical model v1.1.28); an exclusion or unique constraint reports its own name with `23P01` / `23505`. The table from identifier to code is `ps.e7gz.common.error.DatabaseErrorCodes`; the full list is in the v1.1.28 section of the physical model change report. SQLSTATE `40001` is retried by the command runner; once its retries are exhausted it is an unexpected `500`, never a slot conflict.

---

# 2. AUTHENTICATION

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant A as API
    participant DB as PostgreSQL
    participant S as SMS provider

    C->>A: POST /customer/auth/register {fullName, username, phone, email, password, referralCode?}
    A->>DB: uniqueness on normalised username + phone (FR-ACC-01, FR-ACC-06)
    A->>DB: INSERT user_account (phone_verified = false)
    A->>DB: INSERT otp_challenge (code hashed, 5-min validity)
    A-->>C: 201 {userId, otpChallengeId}
    Note over A,S: SMS dispatched via the outbox, AFTER commit (FR-NTF-12)

    C->>A: POST /customer/auth/verify-phone {challengeId, code}
    A->>DB: attempts < 5 · not expired · not superseded (FR-ACC-04)
    A->>DB: phone_verified = true  →  ACCOUNT VERIFIED (FR-ACC-02)
    A->>DB: referral becomes eligible, reward value read NOW (FR-PTS-06, FR-PTS-07)
    A-->>C: 200 {accessToken, refreshToken}

    C->>A: POST /customer/auth/refresh {refreshToken}
    A->>DB: rotate — old token revoked · reuse of a rotated token revokes the chain
    A-->>C: 200 {accessToken, refreshToken}
```

**Email verification is a separate track** and never activates an account for marketplace actions (`FR-ACC-02`, `FR-ACC-05`).
**Password reset** uses verified phone OTP or email verification and does not require the old password (`FR-ACC-09`).
**Venue and admin** use the same token model; there is **no venue self-service forgot-password flow** (`FR-ADM-03`, `Out-of-Scope §3`).

**Venue Dashboard and Platform Admin run in a browser, so their refresh token travels in a cookie, never in a body** (`ADR-029`, Product Owner decision 2 Oct 2026). The Customer app is unchanged (the flow above).

| Operation | Request | Response |
|---|---|---|
| `POST /{venue\|admin}/auth/login` | `{loginIdentifier \| email, password}` | `200 {accessToken}` + `Set-Cookie` |
| `POST /{venue\|admin}/auth/refresh` | no body; the cookie + CSRF proof | `200 {accessToken}` + rotated `Set-Cookie`; any refusal `401 UNAUTHENTICATED` and the cookie is cleared |
| `POST /{venue\|admin}/auth/logout` | no body; the cookie + CSRF proof | `204`, session revoked, cookie cleared |

- Cookie `e7gz_venue_refresh` / `e7gz_admin_refresh`: `HttpOnly; Secure; SameSite=Strict; Path=/api/v1/{venue|admin}/auth; Max-Age` = the audience's refresh lifetime (Security `§2.3`).
- CSRF proof on refresh and logout: an `Origin` in the allowed list **and** `X-Requested-With: e7gz`. Either missing → `403 FORBIDDEN`, nothing changes.
- CORS only on `/venue/**` and `/admin/**`, only for the configured Dashboard and Admin origins (`E7GZ_CORS_ALLOWED_ORIGINS`, exact origins, no wildcard), with credentials. The customer routes have no CORS.
- The page keeps the access token in memory only and restores the session on load by calling refresh.

---

# 3. CUSTOMER API

## 3.1 Auth and profile

| Method | Path | Auth | FR |
|---|---|---|---|
| `POST` | `/customer/auth/register` — optional `referralCode`: the inviting friend's code (E7-67) | — | `FR-ACC-01`, `FR-ACC-06`, `FR-PTS-06` |
| `POST` | `/customer/auth/otp/send` | — | `FR-ACC-04` |
| `POST` | `/customer/auth/verify-phone` `{otpChallengeId, code, password?}` — `password` is required for a code from `otp/send` (not the registration's own): it replaces the old password and revokes every session (Sprint 0 review, E7-57) | — | `FR-ACC-02`, `FR-ACC-04` |
| `POST` | `/customer/auth/login` · `/refresh` · `/logout` | mixed | — |
| `POST` | `/customer/auth/password-reset/request` · `/complete` | — | `FR-ACC-09` |
| `GET` `PATCH` | `/customer/profile` | customer | `FR-ACC-07` |
| `POST` | `/customer/profile/username` | customer | `FR-ACC-07` — 30-day cooldown |
| `POST` | `/customer/profile/phone` · `/email` | customer | `FR-ACC-07` — verification-gated |
| `POST` | `/customer/profile/phone/verify` | customer | `FR-ACC-07` — confirms the new phone; Product Owner decision, 11 Oct 2026 (E7-54) |
| `POST` | `/customer/profile/email/verify` | customer | `FR-ACC-05` |
| `GET` | `/customer/account-standing` | customer | `FR-TRS-15`, `FR-ACC-11` |
| `GET` | `/customer/account/deletion-request` | customer | `FR-ACC-10`, PCR-015 — the open request, if any, and the Wallet and Points balances that deletion loses (E7-103) |
| `POST` | `/customer/account/deletion-request` | customer | `FR-ACC-10` — create/reuse unresolved request; no hard delete |

`GET /customer/account-standing` returns **exactly one current ban** plus penalty stage, current consecutive count, current threshold, ban start, ban until and remaining time (`FR-TRS-15`), and Verified Player qualification progress and operational status as **two separate fields** (`FR-ACC-11`).

**Sprint 3 contract decisions** (Product Owner, 11 Oct 2026, E7-54):
- **Phone change** is two calls: `POST /customer/profile/phone {phone}` sends a code to the new phone and returns `{otpChallengeId}`; `POST /customer/profile/phone/verify {otpChallengeId, code}` makes it the account's phone.
- **Email**: `POST /customer/profile/email {email}` → `{otpChallengeId}` and `POST /customer/profile/email/verify {otpChallengeId, code}` verify the current email or change it to a new one. Both stay `501` stubs until email verification (deferred 30 Sep 2026) is decided.
- **Password reset** is by phone OTP only while email verification is deferred: `request {phone}` → `{otpChallengeId}` (an unknown or never-verified phone is `404 NOT_FOUND`, like `otp/send`); `complete {otpChallengeId, code, password}` → `204`, and every refresh token of the account is revoked, so the customer logs in again.

> Account deletion is initiated with `POST /customer/account/deletion-request`. It creates/reuses the durable request; it is **not** a destructive `DELETE /customer/account`. Completion remains the audited O19 Admin/Support anonymisation path (`FR-ACC-10`, PCR-002).

## 3.2 Discovery

| Method | Path | Notes | FR |
|---|---|---|---|
| `GET` | `/customer/areas` | active areas | `FR-VEN-12` |
| `GET` | `/customer/venues?areaId=&activity=&lat=&lng=&cursor=` | manual area is a **hard filter** even with location on | `FR-DIS-01`, `FR-DIS-02` |
| `GET` | `/customer/venues/map?bounds=&activity=` | markers under the **same eligibility rules as the list** | `FR-DIS-10` |
| `GET` | `/customer/venues/{id}?activity=` | details, incl. opening hours and *Closed Now / Opens at* state | `FR-DIS-06`, `FR-DIS-11` |
| `GET` | `/customer/venues/{id}/reviews` | current usernames only; readable without sign-in, and a signed-in customer's blocks apply (Product Owner decision, 2 Dec 2026, E7-128) | `FR-REV-02`, PCR-014 |
| `POST` | `/customer/reviews/{reviewId}/report` | signed-in customer; `{reason, details?}`; report only, no moderation side effect | `FR-REV-11` |
| `POST` | `/customer/reviews/{reviewId}/block-author` | signed-in customer; hides every Review by that author from this customer only; the block is addressed by its own `blockId`, no user id is answered (E7-102) | PCR-014 |
| `GET` | `/customer/blocked-users?cursor=&limit=` · `POST /customer/blocked-users/{blockId}/unblock` | signed-in customer; unblock sets `unblockedAt`, nothing is deleted (E7-102) | PCR-014 |
| `GET` | `/customer/find-available?areaId=&activity=&date=&startTime=&durationMinutes=` | whole-interval availability; **no price filter** | `FR-DIS-12` |

**Venue card payload** (`FR-DIS-03`): `image · name · area · distance · startingPrice · nearestAvailableAt · averageRating · reviewCount`. `nearestAvailableAt` comes from the projection and is explicitly a snapshot (`FR-AVL-11`).

Venues with marketplace `ONBOARDING`, `INACTIVE` or `SUSPENDED` are absent from the list; a **deep-linked venue page remains viewable with booking actions disabled** (`FR-DIS-08`) — so `GET /customer/venues/{id}` returns `200` with `"bookingEnabled": false` rather than `404`.

## 3.3 Bookings

| Method | Path | Idem. | FR |
|---|---|---|---|
| `POST` | `/customer/bookings` | **yes** | `FR-BOK-11` — the 20 conditions |
| `GET` | `/customer/bookings/quote?resourceId=&playMode=&startAt=&durationMinutes=` | — | `FR-BOK-06`, `FR-BOK-07`, `FR-PTS-13` — the price the booking would snapshot now; not an availability check, holds nothing. Product Owner decision, 5 Oct 2026 (E7-39). Since PCR-010 it also carries `bookingFeePayment`: the Points, Wallet and left-to-pay split the booking would make now |
| `GET` | `/customer/bookings?bucket=upcoming\|completed\|cancelled` | — | `FR-BOK-19` |
| `GET` | `/customer/bookings/{id}` | — | `FR-BOK-20`, `FR-PTS-20` |
| `POST` | `/customer/bookings/{id}/cancel` | **yes** | `FR-BOK-31`, `FR-BOK-32` |
| `POST` | `/customer/bookings/{id}/late-confirm/accept` | **yes** | `FR-LCF-13`, `FR-LCF-14` |
| `POST` | `/customer/bookings/{id}/late-confirm/decline` | **yes** | `FR-LCF-13` — **works while paused** (`FR-OPS-41`) |

**Booking detail payload.**

```jsonc
{
  "bookingId": "018f…",
  "status": "AWAITING_CUSTOMER_CONFIRMATION",
  "displayBucket": "upcoming",                  // FR-BOK-19
  "terminalReason": null,                       // exactly one when terminal — NFR-26
  "venue": { "id": "…", "name": "…", "phone": "+2010…" },   // omitted when retention expired — FR-PTS-20
  "resource": { "name": "Room 3", "consoleType": "PS5", "playMode": "MULTIPLAYER" },
  "startAt": "2026-09-19T20:00:00Z",
  "endAt":   "2026-09-19T22:00:00Z",
  "nominalBookedMinutes": 120,
  "venuePriceTotal": { "amount": "160.00", "currency": "EGP" },
  "bookingFee":      { "amount": "0.00",   "currency": "EGP", "displayAsFree": true },  // FR-PTS-13
  "bookingFeePayment": {                        // PCR-010: how the fee was paid at creation
    "pointsUsed":   0,
    "paidByPoints": { "amount": "0.00", "currency": "EGP" },
    "paidByWallet": { "amount": "0.00", "currency": "EGP" },     // PCR-009
    "leftToPay":    { "amount": "0.00", "currency": "EGP" }      // collected by the payment provider (ADR-018)
  },
  "totalAmount":     { "amount": "160.00", "currency": "EGP" },
  "lateConfirm": {
    "expiresAt": "2026-09-19T19:31:00Z",        // an INSTANT, never a countdown — NFR-10
    "paused": false,                             // FR-OPS-41
    "pauseCauseCode": null
  },
  "attendanceResult": null,                      // independent field — FR-ATT-07
  "history": [ { "at": "…", "code": "BOOKING_CREATED" },
               { "at": "…", "code": "VENUE_RESPONSE_EXPIRED" },
               { "at": "…", "code": "LATE_CONFIRM_REQUESTED" } ]   // append-only — FR-AUD-05
}
```

`venue.phone` is **absent from the serialized payload** when the retention rule says it is no longer visible — not `null`, not masked (`NFR-18`, `FR-PTS-20`):

| Case | Visible until |
|---|---|
| terminal **before** start | `terminalAt + 2h` |
| terminal **at or after** start, including `NO_SHOW` | original `endAt + 2h` |
| `VENUE_RESPONSE_EXPIRED` | `venueResponseExpiredAt + 2h`, unless a Late Confirm reopens it |
| `AWAITING_CUSTOMER_CONFIRMATION` | reopened for the whole period; fully restored on Accept (`FR-LCF-18`) |

## 3.4 Tournaments, rewards, reviews, notifications

| Method | Path | FR |
|---|---|---|
| `GET` | `/customer/tournaments?areaId=&activity=` — public Discover only | `FR-TRN-06`, `FR-TRN-07` |
| `GET` | `/customer/tournaments/mine?ended=` — the tournaments the customer created or joined · `/customer/tournaments/{id}` — detail, visible to the creator and participants (any state) and to anyone for an accepted public tournament, otherwise `NOT_FOUND`; `inviteCode` and `participants` to the creator only. Product Owner decision, 26 Nov 2026 (E7-88) | `FR-TRN-06`, `FR-TRN-07`, `FR-TRN-12` |
| `POST` | `/customer/tournaments/join-private {inviteCode}` | `FR-TRN-06` |
| `POST` | `/customer/tournaments` — player-hosted create | `FR-TRN-02`, `FR-TRN-03` |
| `POST` | `/customer/tournaments/{id}/join` · `/leave` — Join evaluates Tournament Capacity Occupancy, not checkpoint Active Participant count | `FR-TRN-12`, `FR-TRN-26` |
| `POST` | `/customer/tournaments/{id}/participants/{userId}/remove` — organizer | `FR-TRN-12` |

**Participant cause is not a new public status.** The alignment does not add a customer- or venue-facing status token. Domain logic and audit retain `BAN | ACCOUNT_DELETED` as the cause of `INELIGIBLE`; a surface must not invent a new enum member or response status to represent either cause.
| `POST` | `/customer/tournaments/{id}/cancel` — creator, before the checkpoint only | `FR-TRN-21` |
| `GET` | `/customer/points` · `/customer/referrals` — a Points item's `cause` includes `BOOKING_FEE_PAYMENT` (spent on a Booking Fee) and `BOOKING_FEE_REFUND` (given back by its refund), PCR-010 | `FR-PTS-01`, `FR-PTS-06`, PCR-010 |
| `GET` | `/customer/wallet` — balance + transactions, read-only | `FR-PTS-10`, `FR-PTS-11` as amended by PCR-004 and PCR-009 |
| `GET` `POST` `PATCH` `DELETE` | `/customer/venues/{id}/review` — `GET` is the customer's own review in any status, so the author sees *Pending Review* (E7-102) | `FR-REV-01`…`FR-REV-07` |
| `GET` `POST` | `/customer/notifications` · `/{id}/read` · `/devices` | `FR-NTF-02` |
| `POST` | `/customer/notifications/devices/{id}/revoke` — revoked, never deleted (`08 §4`) | Product Owner decision, 5 Oct 2026 (E7-39) |

> The customer wallet is **read-only** at launch (PCR-004): no top-up, no withdrawal. `POST /admin/wallet/adjust` still does not exist (`FR-PTS-11`). Since PCR-009 the Wallet pays the Booking Fee of a new Online Booking inside `POST /customer/bookings` (no new route or request field); since PCR-010 Points pay first and the Wallet pays what Points leave, only when it holds all of it; a Wallet item's `amount` is how much moved and its `cause` (`BOOKING_FEE_REFUND` or `BOOKING_FEE_PAYMENT`) whether it was credited or spent.

---

# 4. VENUE API

## 4.1 Requests, bookings, attendance

| Method | Path | Owner Pw | Idem. | FR |
|---|---|---|---|---|
| `GET` | `/venue/overview` | — | — | `FR-VEN-35` |
| `GET` | `/venue/requests/pending` | — | — | `FR-VEN-34` |
| `GET` | `/venue/requests/missed` | — | — | `FR-BOK-20`, `FR-VEN-34` |
| `POST` | `/venue/bookings/{id}/accept` | **no** | yes | `FR-BOK-14`, `FR-VEN-04` |
| `POST` | `/venue/bookings/{id}/reject` `{reasonText}` | **no** | yes | `FR-BOK-17` — reason text **mandatory** |
| `POST` | `/venue/bookings/{id}/reject-after-expiry` | **no** | yes | `FR-BOK-21` |
| `POST` | `/venue/bookings/{id}/late-confirm` | **no** | yes | `FR-LCF-06`, `FR-VEN-04` |
| `POST` | `/venue/bookings/{id}/cancel-confirmed` `{ownerPassword}` | **yes** | yes | `FR-VEN-03` |
| `POST` | `/venue/bookings` — manual | **no** | yes | `FR-MAN-02` |
| `POST` | `/venue/bookings/{id}/cancel-manual` | **no** | yes | `FR-MAN-08` |
| `POST` | `/venue/bookings/{id}/check-in` | **no** | yes | `FR-ATT-01`, `FR-ATT-02` |
| `POST` | `/venue/bookings/{id}/late-present` | **no** | yes | `FR-ATT-03` |
| `POST` | `/venue/bookings/{id}/no-show` | **no** | yes | `FR-ATT-04` |
| `GET` | `/venue/bookings?from=&to=&activity=&source=&resourceId=&status=&q=` | — | — | `FR-VEN-38` |
| `GET` | `/venue/availability?date=` | — | — | `FR-VEN-37` |
| `GET` | `/venue/revenue?from=&to=&breakdown=activity` | — | — | `FR-VEN-36`, `FR-AUD-08` |
| `GET` | `/venue/bookings/{id}` — one booking with its history | — | — | `FR-VEN-34`; Product Owner decision, 5 Oct 2026 (E7-39) |
| `GET` | `/venue/stream` — SSE; ordinary Bearer header, read with `fetch()` (never `EventSource`, no token in the URL) | — | — | `ADR-014`; authentication: Product Owner decision, 5 Oct 2026 (E7-39) |
| `GET` | `/venue/push-subscriptions/vapid-public-key` | — | — | `ADR-014`, `01 §14` A6 |
| `POST` | `/venue/push-subscriptions` `{endpoint, keys {p256dh, auth}, userAgent?}` · `/{id}/revoke` — revoked, never deleted (`08 §4`) | — | — | `ADR-014`, `01 §14` A6; routes: Product Owner decision, 5 Oct 2026 (E7-39) |
| `GET` | `/venue/notifications` — the venue's in-Dashboard list, newest first, cursor paging, same shape as `/customer/notifications` | — | — | `FR-NTF-09`, `08 §4.4`; Product Owner decision, 12 Oct 2026 (E7-55) |
| `POST` | `/venue/notifications/{id}/read` → 204; already read changes nothing; another venue's is `NOT_FOUND` | — | — | `FR-NTF-09`; Product Owner decision, 12 Oct 2026 (E7-55) |

**The neutral Late Confirm failure** (`NFR-19`, `FR-LCF-05`):

```jsonc
// 422 — the ONLY ineligibility code the venue surface ever returns for this action
{ "error": { "code": "CUSTOMER_NOT_ELIGIBLE_FOR_LATE_CONFIRM" } }
```

No `details`, no field, no hint. Only the 4-commitment limit is recorded internally, as `LATE_CONFIRM_FAILED_BOOKING_LIMIT` (`FR-LCF-05`); a banned or deactivated customer gets the same code and records **no** booking event (Product Owner decision, 12 Oct 2026, E7-58). The customer's schedule conflict is never checked here, only on accept (`FR-LCF-15`). No cause is ever returned on this route. A contract test asserts that this endpoint can emit no other ineligibility code.

The venue- and room-side failures of the same route (`FR-LCF-02`, `FR-LCF-03`) reuse existing codes (Product Owner decision, 11 Oct 2026, E7-54): the venue not inside an operating session now, or the original interval no longer within the opening hours → `INTERVAL_NOT_WITHIN_ONE_SESSION`; an inactive area → `AREA_INACTIVE`; selling blocks → `VENUE_SELLING_BLOCK_ACTIVE` / `RESOURCE_SELLING_BLOCK_ACTIVE`; a room no longer eligible → `RESOURCE_NOT_ELIGIBLE`; the interval taken → `409 LATE_CONFIRM_RESOURCE_CONFLICT`.

**Availability schedule payload** (`FR-VEN-37`) uses exactly these display states: `FREE · PENDING · AWAITING_CUSTOMER_CONFIRMATION · CONFIRMED · ACTIVE · MANUAL · TOURNAMENT_HOLD · MAINTENANCE · CLOSURE`.

**Revenue payload** (`FR-VEN-36`) aggregates online, manual and tournament revenue on `businessDate` with an optional activity breakdown, and carries **no payment method, no cash/card split and no reconciliation fields** — the Dashboard is explicitly not a POS or accounting system.

## 4.2 Configuration and operations

| Method | Path | Owner Pw | FR |
|---|---|---|---|
| `GET` | `/venue/resources` · `/{id}` | — | `FR-VEN-13` |
| `POST` | `/venue/resources` `{activity, consoleType?, ownerPassword}` — name assigned (Room *n* / Pool Table *n* / Table *n*) | **yes** | `FR-VEN-41`, `FRS §2.4` "protected resource configuration" — Product Owner decision, 2 Oct 2026 |
| `POST` | `/venue/resources/{id}/disable` · `/re-enable` · `/archive` · `/restore` | **yes** | `FR-VEN-03`, `FR-VEN-14` |
| `POST` | `/venue/resources/{id}/console` `{consoleType, ownerPassword}` | **yes** | `FR-VEN-15` — clears overrides |
| `GET` `PUT` | `/venue/pricing` | **yes** on write | `FR-VEN-03`, `FR-VEN-43`, `FR-VEN-44` |
| `PUT` `DELETE` | `/venue/resources/{id}/price-override` | **yes** | `FR-VEN-03`, `FR-VEN-43` |
| `GET` | `/venue/opening-hours` | — | `FR-VEN-17` |
| `POST` | `/venue/opening-hours/preview` → `{previewToken, affected[]}` | — | `FR-VEN-23` steps 1–5 |
| `POST` | `/venue/opening-hours/commit` `{proposal, previewToken, ownerPassword?, emergencyId?}` — with `emergencyId` the change also converts that venue Emergency (`FR-OPS-23`; Product Owner decision D5, 19 Nov 2026, E7-77) | conditional | `FR-VEN-23` steps 6–9, `FR-VEN-25`, `FR-VEN-26` |
| `GET` | `/venue/closures` · `/venue/maintenance?resourceId=` — rows not yet ended, each with its id (Product Owner decision D1, 19 Nov 2026, E7-77) | — | `FR-VEN-30`, `FR-OPS-02` |
| `POST` | `/venue/closures/preview` `{closureId?, proposal}` → `{previewToken, affected[], ownerPasswordRequired}` (Product Owner decision D2, 19 Nov 2026, E7-77) | — | `FR-VEN-30` |
| `POST` `PATCH` `DELETE` | `/venue/closures` — create and edit send `{proposal, previewToken, ownerPassword?}`; `409 AFFECTED_SET_CHANGED_REFRESH_PREVIEW` when the set grew | conditional | `FR-VEN-30` |
| `POST` `PATCH` `DELETE` | `/venue/maintenance` | conditional | `FR-OPS-03`, `FR-OPS-04` |
| `GET` | `/venue/emergencies` — ACTIVE and AWAITING_CONFIRMATION, each with its id (D1) | — | `FR-OPS-19` |
| `POST` | `/venue/emergencies/venue-closure` `{reason, expectedEndAt}` | **no** | `FR-OPS-06`, `FR-OPS-07` |
| `POST` | `/venue/emergencies/resource-outage` `{resourceId, reason, expectedReturnAt}` | **no** | `FR-OPS-11` |
| `POST` | `/venue/emergencies/{id}/extend/preview` `{expectedEndAt}` → impact preview · `/extend` `{expectedEndAt, previewToken}` (D2) · `/end` | **no** | `FR-OPS-19`…`FR-OPS-22` |
| `POST` | `/venue/emergencies/{id}/convert/preview` `{target, closure?, maintenance?}` · `/convert` `{conversion, previewToken, ownerPassword?}` — CLOSURE (venue) or MAINTENANCE · DISABLED · ARCHIVED (resource); an opening-hours change goes through the hours commit (D2, D5) | conditional — the target action's own rule | `FR-OPS-23`, `FR-OPS-24` |
| `GET` | `/venue/owner-reviews` | — | `FR-OPS-43` |
| `POST` | `/venue/owner-reviews/{resourceId}/resolve` `{action, maintenance?, ownerPassword}` | **yes** | `FR-OPS-33` |
| `POST` | `/venue/owner-password` `{current, next}` | **yes** | `FR-VEN-46` |
| `GET` | `/venue/reviews` — **view only** | — | `FR-VEN-39` |
| `GET` `POST` | `/venue/tournaments` · `/{id}/approve` · `/reject` · `/cancel` · `/operational-termination` | conditional | `FR-TRN-21`, `FR-TRN-23`, `FR-TRN-24` |
| `GET` | `/venue/tournaments?ended=&status=` (cursor paging) · `/venue/tournaments/{id}` — detail with participants and the private invite code. Product Owner decision, 26 Nov 2026 (E7-88) | — | `FR-TRN-06`, `FR-TRN-07`, `FR-TRN-12` |
| `GET` `PATCH` | `/venue/settings` — the venue's profile and language preference; `PATCH {name?, address?, phone?, languagePreference?}` | — | `FR-VEN-40`; editable fields — Product Owner decision, 3 Oct 2026 |
| `GET` | `/venue/images` — visible photos in order, each with a signed GET URL | — | `FR-DIS-03`, PCR-005 |
| `POST` | `/venue/images` `{contentType, sizeBytes}` → `{image, uploadUrl, uploadExpiresAt}` — signed PUT; nothing is visible yet | — | PCR-005, arch 12 §2 |
| `POST` | `/venue/images/{id}/confirm` — the photo becomes visible | — | PCR-005, PCR-006 |
| `PUT` | `/venue/images/order` `{imageIds}` | — | PCR-005, PCR-006 |
| `POST` | `/venue/images/{id}/remove` — hides it (`removed_at`); never hard-deleted | — | PCR-005, PCR-006 |

**Venue photos** (PCR-005, Product Owner decision, 2 Oct 2026) use a two-step upload (arch 12 §2): the API validates type and size and returns a short-lived signed PUT; the client uploads the bytes directly; `confirm` checks the stored object and makes the photo visible. A photo that is never confirmed is never shown. No photo action needs the Owner Password (PCR-006, Product Owner decision, 3 Oct 2026); every change is audited. The Platform Admin routes in §5 work the same way.

**Venue settings** (Product Owner decision, 3 Oct 2026): the venue edits its own **name, address and phone** and its Dashboard language, with no Owner Password, under the same validation as the Platform Admin venue edit. **Area, location, activities, timezone and marketplace status** stay with the Platform Admin (§5) and are read-only on this route.

There is **no `PATCH` on a resource** (Product Owner decision, 2 Oct 2026): names are fixed (`FR-VEN-41`), the activity is fixed per resource, and console and state each have their own protected action above.

**The two-phase opening-hours change** (`FR-VEN-23`, `FR-VEN-26`) is the only place in the API where a token binds two calls. `preview` returns a `previewToken` derived from a checksum of the exact affected set. `commit` recomputes the set; if it grew, it returns `409 AFFECTED_SET_CHANGED_REFRESH_PREVIEW` with the refreshed preview, and any Owner Password must be re-entered against it. **No booking outside the approved preview may be silently cancelled.**

**Owner-review resolution response** must include, when blocked, the list of blocking commitments (`FR-OPS-43`) — the Dashboard must not present an unavailable conversion as executable:

```jsonc
{ "error": { "code": "OWNER_REVIEW_RESOLUTION_BLOCKED",
             "details": { "blockingReservations": [ {"bookingId":"…","period":"…","kind":"BOOKING_CONFIRMED"} ] } } }
```

## 4.3 The Owner Password body convention

```jsonc
POST /api/v1/venue/pricing
Idempotency-Key: 018f…
{ "defaults": [ … ], "ownerPassword": "••••••" }
```

Rules (`ADR-011`): the Owner Password is a PIN of exactly 4 digits (PCR-006). Body, never header. Verified inside the action's transaction. Never returned, never logged, never echoed. Every attempt — success and failure — writes an audit record (`FR-VEN-05`). A wrong value returns `423 OWNER_PASSWORD_INVALID` and counts against the rate limit. **Two protected actions in a row each demand it separately** — there is no unlock of any duration.

---

# 5. ADMIN API

| Area | Endpoints | FR |
|---|---|---|
| Dashboard | `GET /admin/dashboard` — counts only, each linking to its module: today's bookings by status (business date, Africa/Cairo), PENDING venue requests now, ACTIVE venues, customers registered today, and the open work (unacknowledged alerts, open review reports, open deletion requests, active emergencies, open owner reviews) (Product Owner decision, 2 Dec 2026, E7-98) | `FR-ADM-01` |
| Areas | `GET POST PATCH /admin/areas` · `POST /{id}/activate` · `/deactivate` | `FR-VEN-12`, `FR-VEN-47` |
| Venues & onboarding | `GET POST PATCH /admin/venues` · `GET /admin/venues/{id}` (with its venue account) · `POST /admin/venues/{id}/onboarding/complete` (ONBOARDING → INACTIVE) · `POST /{id}/activate` · `/deactivate` · `/suspend` `{reason}` — while a venue is ONBOARDING, completing onboarding is its only status action (Product Owner decision, 2 Oct 2026); `PATCH` with `activities` replaces the venue's list · `GET POST /admin/venues/{id}/resources` `{activity, consoleType?}` | `FR-ADM-02`, `FR-VEN-07`, `FR-VEN-41` — status actions and admin resource creation: Product Owner decision, 2 Oct 2026 |
| Venue photos | `GET POST /admin/venues/{id}/images` · `POST /admin/venues/{id}/images/{imageId}/confirm` · `PUT /admin/venues/{id}/images/order` `{imageIds}` · `POST /admin/venues/{id}/images/{imageId}/remove` — same two-step upload as §4.2, no Owner Password | `FR-ADM-02`, PCR-005 — Product Owner decision, 2 Oct 2026 |
| Venue accounts | `POST /admin/venues/{id}/venue-account` `{loginIdentifier, password, initialOwnerPassword, languagePreference?}` · `POST /admin/venue-accounts/{id}/disable` · `/enable` — both require the `Idempotency-Key` (Product Owner decision D4, 19 Nov 2026, E7-77) · `/reset-login-password` · `/reset-owner-password` · `GET /admin/venue-accounts?accountStatus=&cursor=&limit=` — read-only, ordered by venue name (E7-37, E7-77) | `FR-ADM-02`, `FR-ADM-03`, `FR-VEN-01` |
| Operations monitors | `GET /admin/owner-reviews?venueId=&resolved=&cursor=&limit=` · `GET /admin/emergencies?venueId=&status=&cursor=&limit=` — **read-only**, newest first, cursor paging; an Owner Review is resolved only by the venue with its Owner Password (Product Owner decision D3, 19 Nov 2026, E7-77) | `FR-OPS-33`, `FR-ADM-03` |
| Activities | `GET /admin/activities` — **view only**: the three activities and how many venues offer each; a venue's activities are set on the venue | `FR-ADM-01` — Product Owner decision, 2 Oct 2026 |
| Users | `GET /admin/users?q=&cursor=&limit=` · `/{id}` — in the Sprint 4 contract (Product Owner decision D4, 17 Oct 2026, E7-65) · `GET /account-deletion-requests` · `POST /{id}/anonymise` — anonymisation can complete a linked Customer request and executes O19, including Tournament `ACCOUNT_DELETED` precedence | `FR-ADM-04`, `FR-ACC-10`, `FR-TRN-26` |
| Verified Players | `GET /admin/verified-players` · `POST /{userId}/suspend` · `/revoke` · `/restore` | `FR-ADM-05`, `FR-ACC-15` |
| Reviews moderation | `GET /admin/reviews?status=&venueId=&userId=&reported=&cursor=&limit=` · `GET /admin/reviews/{id}` (E7-102) · `POST /{id}/approve` · `/hide` · `/restore` · `/remove` · `GET /admin/review-reports` · `POST /admin/review-reports/{id}/resolve` | `FR-REV-08`, `FR-REV-11` |
| Global bookings | `GET /admin/bookings?from=&to=&areaId=&venueId=&activity=&status=&source=&q=&cursor=&limit=` — `from`/`to` are business dates, inclusive; `q` searches the Booking ID, the customer's username, name or phone, and the venue · `/{id}` — **full lifecycle history** (E7-98) | `FR-ADM-06` |
| Booking remediation | `POST /admin/bookings/{id}/cancel` `{reason}` — a non-terminal booking that is not ACTIVE → CANCELLED `ADMIN_CANCELLED` · `/terminate-active` `{reason}` — ACTIVE only → CANCELLED `ADMIN_CANCELLED` · `/correct` `{reason, serviceFailure}` — any non-terminal booking → CANCELLED `ADMIN_CORRECTION`, Booking Fee refunded only when `serviceFailure`. The route decides the reason; all three require the `Idempotency-Key` (Product Owner decision, 2 Dec 2026, E7-98) | `FRS §2.10`, `FRS §2.6` |
| Attendance remediation | `POST /admin/bookings/{id}/attendance/reverse-check-in` · `/reverse-late-present` · `/reverse-no-show` `{reason}` · `/correct` `{correctedOutcome, reason}` — in the Sprint 4 contract (Product Owner decision D1, 17 Oct 2026, E7-65) | `FR-ATT-11`, `FR-ATT-13` |
| No-show records | `GET /admin/no-shows?userId=&venueId=&from=&to=&cursor=&limit=` — newest first, reversed ones included (E7-98) | `FR-ADM-07` |
| Reports | `GET /admin/reports/terminal-reasons?from=&to=&venueId=` · `GET /admin/reports/attendance?from=&to=&venueId=` — business dates, inclusive, at most 366 days (E7-104) | `FR-AUD-11`, `FR-AUD-12` |
| Trust | `POST /admin/users/{id}/trust-adjustment` `{counterAfter, penaltyStageAfter, reason}` · `POST /admin/users/{id}/bans/{banId}/lift` `{reason}` · `/shorten` `{endsAt, reason}` · `/correct` `{reason}` — ban routes sit under the user; `/correct` kept (Product Owner decision D2, 17 Oct 2026, E7-65) | `FR-TRS-27` |
| Tournaments | `GET /admin/tournaments?venueId=&status=&hostType=` · `GET /{id}` — detail with participants, Product Owner decision 26 Nov 2026 (E7-88) · `POST /{id}/cancel` | `FR-ADM-08` |
| Wallet · Points · Referrals | `GET /admin/wallet` · `/points` · `GET /admin/users/{id}/wallet` · `/points` (one user's history) · `POST /points/adjust` `{userId, amount, reason}` · `GET /referrals` · `POST /referrals/{id}/invalidate` `{reason}` | `FR-ADM-09`, `FR-PTS-09`, `FR-PTS-11` |
| Fees | `GET PUT /admin/fees` — global booking fee: its mode (`bookingFeeMode`: `PER_BOOKING` · `PER_HOUR`), the per-booking amount (`bookingFee`) and the per-hour amount (`bookingFeePerHour`); tournament creation fee | `FR-ADM-10`, PCR-010 |
| Points settings | `GET PUT /admin/points/settings` — completed-booking points, referral points, wallet-refund switch, and the Points per fee unit (`pointsPerFeeUnit`, even, from 2; PCR-010), through `loyalty.configure` (Product Owner decision D3, 17 Oct 2026, E7-65) | `FR-PTS-01`, `FR-PTS-07`, `01 §14` A8, PCR-010 |
| Global rules | `GET /admin/global-rules` — **read-only** for the no-show ladder; in the Sprint 4 contract (Product Owner decision D7, 20 Oct 2026, E7-65) | `FR-TRS-13`, `NFR-37` |
| Notifications | `GET /admin/notifications?cursor=&limit=` · `POST /admin/notifications/{id}/read` — the signed-in admin's in-app `ADMIN_*` notifications, the same shape as the customer and venue lists (E7-98); the alerts are `GET /admin/alerts` (E7-56) | `FR-NTF-10` |
| Admin alerts | `GET /admin/alerts?acknowledged=&kind=&severity=&cursor=&limit=` — open alerts by default, newest first, cursor paging · `POST /admin/alerts/{alertId}/acknowledge` `{reason?}` → 200 the alert; the same admin again returns it, another admin → 409 `ADMIN_ALERT_ALREADY_ACKNOWLEDGED` | `NFR-29`, `11 §5.4`, `12 §6` — Product Owner decision, 15 Oct 2026 (E7-56) |
| Notification delivery recovery | `POST /admin/notification-deliveries/{deliveryId}/recover` `{reason}` → 204 — "try again" for one `DEAD_LETTER` delivery through `notification.recover_dead_letter` (audited); an outbox event in `DEAD_LETTER` stays final | `08 §4.3` — Product Owner decisions, 9 and 10 Oct 2026 (E7-41, E7-43) |
| Global search | `GET /admin/search?q=` — at least 2 characters; grouped, up to 5 each: a booking by its exact Booking ID, users by username, name or phone, venues by name (Product Owner decision, 2 Dec 2026, E7-98) | `FR-ADM-01` |
| Settings | no route of its own: the Settings screen groups `GET PUT /admin/fees`, `GET PUT /admin/points/settings` and `GET /admin/global-rules` (Product Owner decision, 2 Dec 2026, E7-98) | `FR-ADM-01` |

**Rules that shape the admin surface:**

- **There is no admin booking-creation endpoint.** All customer booking creation uses the same online predicate; support may assist but cannot bypass validation (`FR-TRS-26`, `Out-of-Scope §5`).
- **`POST /admin/wallet/adjust` does not exist** at launch (`FR-PTS-11`). Points adjustment does, because points are active.
- Every remediation command requires a **mandatory reason** and writes an audit record with admin identity and timestamp (`FR-AUD-06`).
- Every Sprint 4 admin remediation and configuration write (trust, bans, Verified Player, attendance, points, referrals, fees, points settings) requires the `Idempotency-Key` (Product Owner decision D6, 17 Oct 2026, E7-65).
- Every material change to a ban, no-show, attendance result, points, booking status or referral reward emits a **customer notification** (`FR-NTF-11`).
- Attendance correction requires the **chosen outcome** — there is no generic "undo" (`FR-ATT-13`).
- The admin booking detail exposes Booking ID, user, venue, activity, resource, **console**, **play mode**, date, time, duration, venue price, **historical booking fee**, total, source, status and the **full lifecycle history** (`FR-ADM-06`, `FR-AUD-10`).
- Global fee changes affect **future events only** (`FR-ADM-11`); historical stored fees are untouched.

---

# 6. RATE LIMITS AT THE API EDGE

| Limit | Value | Status |
|---|---|---|
| OTP sends per destination per hour | **5** | frozen — `FR-ACC-04` |
| OTP attempts per code | **5** | frozen — `FR-ACC-04` |
| OTP resend delay | **60 s** | frozen — `FR-ACC-04` |
| Owner Password attempts | proposed **5 per venue account per 15 min**, then 15-min lockout | approved (`01 §14` A4) — `NFR-16` |
| Login attempts | proposed **10 per identity per 15 min** | approved (`01 §14` A4) |
| General per-IP | proposed **300 req/min** | approved (`01 §14` A4) |
| Booking creation per customer | proposed **20 per hour** | approved (`01 §14` A4) — abuse control only; the 4-commitment limit is the Product rule |

Full table and rationale in `10 §7`.

---

# 7. API TESTING OBLIGATIONS

| Test | Asserts | Source |
|---|---|---|
| **Enum disjointness** | `ApiErrorCode`, `BookingTerminalReason` and `BookingEventType` share no members | `FR-AUD-13`, `ADR-016` |
| **Removed tokens** | none of the five `FR-AUD-15` tokens appears in any enum | `FR-AUD-15` |
| **Neutral Late Confirm** | the venue endpoint can emit no ineligibility code other than `CUSTOMER_NOT_ELIGIBLE_FOR_LATE_CONFIRM` | `NFR-19` |
| **Contact redaction** | for every booking state × retention case, `venue.phone` and `customer.phone` are **absent** from the payload when the rule says hidden | `NFR-18` |
| **No prose** | no response body field contains a sentence in any language | `ADR-021` |
| **Idempotent replay** | a replayed key returns the stored response and creates nothing | `ADR-015` |
| **Deadline shape** | every timer field is an instant; no endpoint returns remaining seconds | `NFR-10` |
| **Money shape** | every money field is a 2-decimal string with a currency; no floats | `NFR-25` |
| **Capability matrix** | every endpoint × actor × account state matches `FRS §2.10` and `§2.11` exactly | `FR-ACC-17` |
| **Owner Password matrix** | every endpoint in `FRS §2.4`'s protected list requires it; every endpoint in the unprotected list does not | `FR-VEN-03`, `FR-VEN-04` |
| **Excluded endpoints** | no route exists for direct account hard-delete, wallet write/top-up, admin booking create, wallet adjust, auto-accept, back-dated manual booking, tournament brackets or scoring; Account Deletion initiation exists only through the durable request endpoint | `Out-of-Scope` |

---

*End of API Architecture & Contract Map v1.0. Continue to `10 — Security Architecture.md`.*
