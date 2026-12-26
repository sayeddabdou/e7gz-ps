package ps.e7gz.admin.api;

import java.util.List;
import java.util.UUID;
import ps.e7gz.common.codes.MarketplaceStatus;

/**
 * What the Platform Admin's Dashboard and Global Search read about venues (FR-ADM-01; E7-99, PO decision 2 Dec 2026).
 * Declared here and implemented by Venue, which already depends on Admin.
 */
public interface AdminVenueFigures {

    /** Venues with Marketplace Status ACTIVE. */
    int activeVenues();

    /** Venues whose name contains {@code text}, case-insensitive: an exact name first, then a prefix, then the rest. */
    List<Found> search(String text, int limit);

    record Found(UUID venueId, String name, String areaName, MarketplaceStatus marketplaceStatus) {
    }
}
