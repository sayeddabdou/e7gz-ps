package ps.e7gz.identity.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Customers as the Platform Admin's Dashboard, Global Search and Global Bookings read them (FR-ADM-01, FR-ADM-06;
 * E7-99, PO decision 2 Dec 2026). Never for a customer or venue surface: it returns names and phones.
 */
public interface CustomerDirectory {

    /** Customers who registered in {@code [from, to)}. */
    int registeredBetween(Instant from, Instant to);

    /** Account deletion requests not completed yet ({@code GET /admin/users/account-deletion-requests}). */
    int openDeletionRequests();

    /**
     * Customers whose username or full name contains {@code text}, or whose phone is {@code text} in any form
     * registration accepts; case-insensitive. An exact username or phone first, then a prefix, then the rest.
     */
    List<Found> search(String text, int limit);

    /** The E.164 form of a phone number typed in any form registration accepts; empty when it is not one. */
    Optional<String> phone(String text);

    /** @param phone E.164; {@code null} for an anonymised account (FR-ACC-10) */
    record Found(UUID userId, String username, String fullName, String phone) {
    }
}
