package ps.e7gz.admin.api;

/**
 * The open moderation work on the Platform Admin's Dashboard (FR-ADM-01; E7-99, PO decision 2 Dec 2026). Declared here
 * and implemented by Review, so Admin never depends on Review.
 */
public interface AdminReviewFigures {

    /** {@code GET /admin/review-reports?resolved=false}. */
    int openReports();
}
