# E7GZ PS — PRODUCT CHANGE REQUEST PCR-017
# Open sessions and early end of a Manual Booking

**Status:** DRAFT — built from the Product Owner's answers of 27 December 2026; waits for the Product Owner's review of this text.\
**Date:** 27 December 2026\
**Applies to:** Product Specification v5.0 §§4.3, 4.4, 5.8, 19, 26.3, 30.2 (item 14), 30.4, 31.7, 40, 41, 43; FRS v1.1 F-16, `FR-MAN-02`, `FR-MAN-04`, `FR-MAN-08`; `PCR-007`; Out-of-scope ("No generic End Active Booking Early action")

## Why

In Egypt many PlayStation customers do not book from one time to another. They say "open" (أوبن), play, and pay on the way out for the time they played. Today the venue can only record a walk-in with a fixed duration of 1 to 6 hours, so an open customer is either not recorded (and the app shows a busy room as free) or recorded with a guessed duration and a wrong amount.

## Change

### A. Open session

1. **What it is — NEW.** An Open session is a Manual Booking (`source = MANUAL`) with no chosen duration. Only the venue starts it, from the Venue Dashboard, and it starts **now**: there is no future Open session. Customers cannot book Open in the Customer App. The conditions of §30.2 still apply, except the duration (item 14).
2. **The room is closed in the app — NEW.** From the start, the room is unavailable up to the session's **limit**. The limit is fixed at the start and is the earliest of:
   - the start of the room's next reservation (a booking in any blocking state, a tournament hold, maintenance or a closure);
   - the end of the current Operating Session (the venue's closing time);
   - when the session starts outside published hours: 6 hours after the start.

   The days after are bookable as usual.
3. **A later booking on the room — NEW.** Open is allowed, and the venue is told the limit before it starts ("booked at 9:00"). The next booking starts normally. If less than 30 minutes remain before the next reservation, Open is refused with `SLOT_NO_LONGER_AVAILABLE`, because the minimum charge is 30 minutes.
4. **The limit does not move — NEW.** If the next booking is cancelled later, the Open session still ends at its limit. The venue may then start a new one.
5. **Staff end it — NEW.** The venue ends the session by hand, without the Owner Password. The booking becomes COMPLETED, the amount is calculated (part C), and the room is free in the app from that instant.
6. **At the limit — NEW.** A session nobody ended is ended by the system at its limit, charged up to the limit, and marked as ended automatically.
7. **Single to multiplayer — NEW.** The play mode does not change inside a session. The venue ends the session and starts a new one. Each has its own amount and its own 30-minute minimum.
8. **Opened by mistake.** The venue cancels it as `PCR-007` allows. Nothing is charged and nothing enters revenue.

### B. Early end of a fixed Manual Booking

9. **NEW.** The venue may end an ACTIVE Manual Booking with a fixed duration before its end. The customer pays for the time played (part C), never more than the original price, and the room is free from that instant. The booking becomes COMPLETED. The planned times stay in history (§17.1).
10. **Online Bookings are unchanged.** §26.3 still holds for them: no ordinary early end.

### C. How the amount is calculated

These rules apply to an Open session, and to a fixed Manual Booking that is ended early.

11. **Time — NEW.** Seconds are dropped, then the minutes are rounded to the nearest 5: 2:37 is charged as 2:35, and 2:38 as 2:40. The minimum is 30 minutes.
12. **Money — NEW.** `hourly price × charged minutes ÷ 60`, rounded to the nearest EGP 5 (a half rounds up). The hourly price is the one in force when the booking was created.

| Played | Charged time | At EGP 170/hour | Amount |
|---|---|---|---|
| 0:20 | 0:30 | 85.00 | **EGP 85** |
| 2:10 | 2:10 | 368.33 | **EGP 370** |
| 2:37 | 2:35 | 439.17 | **EGP 440** |
| 2:38 | 2:40 | 453.33 | **EGP 455** |

13. **Unchanged.** Online Bookings, Tournaments, and Manual Bookings that run to their planned end keep the price of §4.3, with 2 decimals.

### D. Emergencies and revenue

14. **Emergency during an Open session — NEW.** When a Venue Emergency Closure, a Resource Emergency Outage or `OWNER_REVIEW_REQUIRED` stops an ACTIVE Open session, it ends at that instant as COMPLETED, and the time played is charged and enters revenue. A fixed Manual Booking keeps today's rule: CANCELLED, with no revenue.
15. **Revenue — NEW.** An ended Open session, and a fixed Manual Booking ended early, add their charged amount to Manual Booking Revenue on their `businessDate`. A running Open session adds nothing.
16. **Unchanged.** Attendance is NOT_APPLICABLE; there are no points, no Trust effect and no Booking Fee. E7GZ still does not collect or track the payment (§50.3).

## Traceability

| Item | Change |
|---|---|
| §4.3, §4.4 | Part C is the exception for Open sessions and Manual Bookings ended early |
| §19, §30.2 item 14, `FR-MAN-02` | The 1–6 hour duration applies to fixed Manual Bookings only |
| §26.3; Out-of-scope "End Active Booking Early" | Still true for Online Bookings; Manual Bookings follow items 5 and 9 |
| §30.4, `FR-MAN-04` | No new status: Open is ACTIVE → COMPLETED or CANCELLED |
| §31.7, §40, §41, §43 | Item 14 for Open sessions |
| §5.8 | Item 15 |
| `PCR-007`, `FR-MAN-08` | Unchanged; cancel also covers an Open session |
| API | `POST /venue/bookings` accepts an Open session; new `POST /venue/bookings/{bookingId}/end`; venue and admin booking views show the billing mode, limit, and charged time and amount |
| Database | Migration: billing mode on the Booking and a write-once record of how a Manual Booking ended and what it charged; `.dbm` and change report |
| Build plan | E7-131 (contract and amount rule, Platform); E7-132 (migration, start, end and limit, Engine); E7-133 (emergencies, revenue and reads, Engine); E7-134 (Dashboard and Admin screens, Clients) |
