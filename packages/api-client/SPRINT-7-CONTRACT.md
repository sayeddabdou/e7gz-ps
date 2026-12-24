# Sprint 7 contract (E7-98)

Sprint 7 is reviews, account deletion, reports and the remaining admin modules. As in Sprint 6, most of it was **built directly** by the Engine lane before this contract: E7-102 (reviews, reports, moderation, author blocks, #147), E7-103 (account deletion and O19, #153) and E7-104 (reports and `GET /venue/revenue`, #154). E7-106 and E7-107 already use those routes. E7-98 keeps them as they are: it **lists** them, and adds only what was still missing, the **admin modules that had no route** (Product Owner decision, 2 Dec 2026).

**E7-99 has implemented every route below** (24 Dec 2026) and removed the two notification routes (D5). As delivered by E7-98 the new routes were **stubs**: the controller answered `501`, and `openapi.json` described the intended success and error responses. The Admin web builds against `pnpm mock` meanwhile. They sit in their own new controllers, so this contract touches none of the merged controllers nor the files of E7-127 and E7-128. No business logic, persistence or migration is part of E7-98. E7-99 replaced `Sprint7StubHttpTest` with its own tests.

Sources: arch 09 §1, §3.1, §3.2, §3.4, §4.1, §5 · FRS FR-ADM-01, FR-ADM-06, FR-ADM-07, FR-NTF-10, §2.6, §2.10 · Product v5.0 §51, §52.6, §54.4 · PCR-002, PCR-014, PCR-015 · PO decisions of 2 Dec 2026 (below).

## Already built (not changed by E7-98)

| Surface | Endpoint | Task |
|---|---|---|
| Customer | `GET /customer/venues/{venueId}/reviews` · `GET POST PATCH DELETE /customer/venues/{venueId}/review` | E7-102 |
| Customer | `POST /customer/reviews/{reviewId}/report` | E7-102 |
| Customer | `POST /customer/reviews/{reviewId}/block-author` · `GET /customer/blocked-users` · `POST /customer/blocked-users/{blockId}/unblock` | E7-102 (PCR-014) |
| Venue | `GET /venue/reviews` | E7-102 |
| Admin | `GET /admin/reviews` · `GET /admin/reviews/{reviewId}` · `POST /admin/reviews/{reviewId}/approve` · `/hide` · `/restore` · `/remove` | E7-102 |
| Admin | `GET /admin/review-reports` · `POST /admin/review-reports/{reportId}/resolve` | E7-102 |
| Customer | `GET POST /customer/account/deletion-request` (the GET carries the Wallet and Points balances, PCR-015) | E7-103 |
| Admin | `GET /admin/users/account-deletion-requests` · `POST /admin/users/{userId}/anonymise` | E7-103 |
| Admin | `GET /admin/reports/terminal-reasons` · `GET /admin/reports/attendance` | E7-104 |
| Venue | `GET /venue/revenue?from=&to=&breakdown=activity` | E7-104 |

Changes already decided for two of them (2 Dec 2026, their own tasks): `GET /customer/venues/{venueId}/reviews` becomes readable without sign-in and HIDE/REMOVE stop telling the author the admin's reason (E7-128); completing an account deletion cancels the customer's open bookings with `ACCOUNT_DELETED` (PCR-016, E7-127).

## New in E7-98 (implemented by E7-99, 8 operations)

| Module | Endpoint | Controller | Basis |
|---|---|---|---|
| Dashboard | `GET /admin/dashboard` | `admin/web/AdminDashboardController` | arch 09 §5, D1 |
| Global Search | `GET /admin/search?q=` | `admin/web/AdminSearchController` | arch 09 §5, D3 |
| No-show Records | `GET /admin/no-shows?userId=&venueId=&from=&to=&cursor=&limit=` | `attendance/web/AdminNoShowController` | arch 09 §5, FR-ADM-07 |
| Global Bookings | `GET /admin/bookings?from=&to=&areaId=&venueId=&activity=&status=&source=&q=&cursor=&limit=` · `GET /admin/bookings/{bookingId}` | `booking/web/AdminBookingQueryController` | arch 09 §5, FR-ADM-06 |
| Booking remediation | `POST /admin/bookings/{bookingId}/cancel` · `/terminate-active` · `/correct` | `booking/web/AdminBookingRemediationController` | arch 09 §5, FRS §2.10, D4 |

## 1. PO decisions (2 Dec 2026)

| # | Question | Decision | In the contract |
|---|---|---|---|
| D1 | The Dashboard is named but nothing says what it shows | **Today's booking figures and the open work**, counts only, each linking to its module | `AdminDashboard`: `bookingsToday` by status, `pendingVenueRequests`, `activeVenues`, `newCustomersToday`, and `openWork` (unacknowledged alerts, open review reports, open deletion requests, active emergencies, open owner reviews) |
| D2 | arch 09 lists `GET PATCH /admin/settings`, but fees, points settings and global rules already have their own routes | **No Settings route**: the Settings screen groups `GET PUT /admin/fees`, `GET PUT /admin/points/settings` and `GET /admin/global-rules` | No route; arch 09 §5 says so |
| D3 | What Global Search looks in | **Bookings, users and venues**, grouped, up to 5 of each | `AdminSearchResults`: a booking by its exact Booking ID; users by username, full name or phone; venues by name; `q` at least 2 characters |
| D4 | Which reason each remediation route writes (FRS §2.6 has `ADMIN_CANCELLED` and `ADMIN_CORRECTION`) | **The route decides**, the admin does not pick a code | `/cancel` `{reason}` → `ADMIN_CANCELLED`; `/terminate-active` `{reason}` → `ADMIN_CANCELLED`; `/correct` `{reason, serviceFailure}` → `ADMIN_CORRECTION` |
| D5 | (24 Dec 2026, E7-99) The Admin's events (Product v5.0 §52.6) already go to the admin alerts, and nothing writes `ADMIN_*` in-app notifications, so `GET /admin/notifications` would always be empty | **The Notifications module is the Alerts inbox** | `GET /admin/alerts` (E7-56); `GET /admin/notifications` and its `/read` are removed |
| D6 | (24 Dec 2026, E7-99) Who is told when an admin ends an **Online** Booking | The customer gets both `BOOKING_CANCELLED` (In-App + Push) and `ADMIN_BOOKING_CHANGE` (In-App + Email); the venue gets `VENUE_BOOKING_AUTO_CANCELLED`. A Manual Booking tells nobody | No route |

## 2. Conventions (resolved from the documents)

| Topic | Convention and basis |
|---|---|
| Separate DTOs | Every new route uses only `Admin*` schemas (plus the envelope, `Money` and the shared code enums) — arch 09 §1.1. |
| Lists | Cursor paging, `limit` 1–100 (arch 09 §1.2). Bookings: newest `startAt` first. No-shows: newest record first. `from`/`to` are business dates, inclusive. |
| Global Bookings | The filters and search of FR-ADM-06. The detail carries everything §51.6 lists: customer (or walk-in), venue, area, activity, room, console, play mode, business date, times, duration, venue price, the **historical** Booking Fee, total, source, status, the fee treatment once ended, and the **full lifecycle history** (each status transition and booking event, with its reason or detail code). |
| Remediation | `/cancel`: PENDING, VENUE_RESPONSE_EXPIRED, AWAITING_CUSTOMER_CONFIRMATION or CONFIRMED (ACTIVE uses `/terminate-active`); fee treatment FULL. `/terminate-active`: ACTIVE only; the remaining interval is released and the attendance result comes from the evidence. `/correct`: any non-terminal booking; the Booking Fee is refunded only when `serviceFailure`. Each answers the updated `AdminBookingDetail`. A booking whose state does not allow the action is `409 ADMIN_ACTION_NOT_ALLOWED` (as for the attendance remediation, E7-65). All three require the `Idempotency-Key` (ADR-015, CLAUDE.md §5). There is still no admin booking-creation route. |
| No-show Records | One row per recorded no-show, reversed ones included: user, venue, booking, room, business date, consecutive count and penalty stage after it, what it caused (`CREATE` / `EXTEND` a ban, or none) and that ban (FR-ADM-07). Reversing stays on the attendance routes (E7-70). |
| Notifications | The Alerts inbox, `GET /admin/alerts` (D5). |

## 3. For the Clients lane

- **Admin web**: the Dashboard tiles link to the existing lists (alerts, review reports, deletion requests, emergencies, owner reviews) and to Global Bookings. The Settings screen is built from the fees, points-settings and global-rules routes already in the contract. Remediation asks for a reason, and `/correct` also asks whether a service failure is established. Show the booking history in order, with each reason as a label (no status names invented, CLAUDE.md §5).

## 4. Who implements them

**E7-99 (S7-P1, Platform lane)** implemented the eight stubs; `AdminModuleReadsHttpTest` and `AdminBookingRemediationHttpTest` replace `Sprint7StubHttpTest`.
