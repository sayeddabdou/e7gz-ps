package ps.e7gz.admin.api;

/**
 * The open operational work on the Platform Admin's Dashboard (FR-ADM-01; E7-99, PO decision 2 Dec 2026). Declared here
 * and implemented by Operations, which already depends on Admin. Each count is its list's default filter.
 */
public interface AdminOperationsFigures {

    /** {@code GET /admin/emergencies}: ACTIVE or AWAITING_CONFIRMATION. */
    int unresolvedEmergencies();

    /** {@code GET /admin/owner-reviews}: not resolved. */
    int openOwnerReviews();
}
