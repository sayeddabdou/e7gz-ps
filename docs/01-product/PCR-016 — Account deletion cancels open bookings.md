# E7GZ PS — PRODUCT CHANGE REQUEST PCR-016
# Account deletion cancels the Customer's open Bookings

**Status:** APPROVED — Sayed (Product Owner), 2 December 2026.\
**Date:** 2 December 2026\
**Applies to:** `PCR-002` (Customer-Initiated Account Deletion); `PCR-015`; `FR-ACC-10`; `FR-PTS-16`; FRS v1.1 §2.1 (Booking transition matrix) and §2.6 (Booking terminal reason matrix); Product Specification v5.0 §§7.7, 53.5

## Why

`PCR-002` says what account deletion keeps (Booking, financial and audit history) and what it removes (login, personal data, public Reviews), and the Tournament `ACCOUNT_DELETED` consequence (`FR-TRN-26`). No rule said what happens to the Customer's open Bookings. Today they stay open. The Venue keeps a room for an account that no longer exists, a no-show can be recorded against it, and the Venue can still send a Late Confirm to it. This was an open question in E7-103 (#153).

## Change

1. **Open Bookings are cancelled — NEW.** When the Platform Admin completes the anonymisation (O19), the same command cancels every open Online Booking of that Customer with the new reason `ACCOUNT_DELETED`:

   | From | To | Reason | Inventory / commitment effect |
   |---|---|---|---|
   | PENDING | CANCELLED | `ACCOUNT_DELETED` | Release resource and commitment |
   | VENUE_RESPONSE_EXPIRED | CANCELLED | `ACCOUNT_DELETED` | No held reservation; no Late Confirm can follow |
   | AWAITING_CUSTOMER_CONFIRMATION | CANCELLED | `ACCOUNT_DELETED` | Release hold and commitment |
   | CONFIRMED (before Start) | CANCELLED | `ACCOUNT_DELETED` | Release resource and commitment |

2. **ACTIVE continues — NEW (same as a Ban, `FR-TRS-20`).** A Booking already ACTIVE when the account is deleted runs to its normal end, and Attendance resolves as usual. A Booking already terminal keeps its own reason.
3. **New terminal reason `ACCOUNT_DELETED` — NEW.** It joins the §2.6 matrix:

   | Reason | Cause | Trigger | Booking Fee treatment |
   |---|---|---|---|
   | `ACCOUNT_DELETED` | Trust/account | Account deletion cascade (O19) | NOT_APPLICABLE |

   NOT_APPLICABLE means no refund, no charge and no ledger row. The Wallet and the Points are lost at deletion anyway (`PCR-015`), and deletion writes no ledger row (`PCR-015` item 3). This keeps `FR-PTS-16`: every reachable terminal reason has exactly one fee treatment.
4. **Only the Venue is told — NEW.** The Venue gets the same booking-cancelled notification and live update it gets for a Ban-cascade cancellation, so the room shows free at once. The Customer is not notified: the account can no longer sign in or receive messages.
5. **Reports — NEW.** In the terminal-reason report (`FR-AUD-11`), `ACCOUNT_DELETED` counts under the PLATFORM cause, like `USER_BANNED` (Product Owner decision, 2 December 2026, on #154).
6. **The Customer is told first — NEW.** The Delete Account screen says that upcoming Bookings will be cancelled, next to the Wallet and Points balances of `PCR-015` item 2. The Platform Admin's completion screen says the same.
7. **Unchanged.** Manual Bookings (they have no Customer account), Tournaments (`FR-TRN-26`), the Ban cascade (`FR-TRS-20`), and the rest of `PCR-002` and `PCR-015`.

## Traceability

| Item | Change |
|---|---|
| `PCR-002`, `FR-ACC-10` | Amended: completion also cancels the Customer's open Online Bookings with `ACCOUNT_DELETED` |
| FRS §2.1 | Four new rows (item 1); ACTIVE continues |
| FRS §2.6, `FR-PTS-16` | New reason `ACCOUNT_DELETED`, Trust/account, NOT_APPLICABLE |
| `FR-AUD-11` | `ACCOUNT_DELETED` → PLATFORM cause |
| `PCR-015` | Unchanged; item 6 adds the upcoming-Bookings line to the same screen |
| API | No new route; the admin anonymise route gains the cascade; a new reason value in booking DTOs |
| Database | Migration: `ACCOUNT_DELETED` added to the Booking reason list and its fee treatment; `.dbm` and change report |
| Build plan | E7-127 (backend, Engine); E7-129 (Customer App and Admin text, Clients) |
