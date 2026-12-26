/**
 * Abuse signals (NFR-31, arch 11 section 5.6; E7-100): surfaced to the Platform Admin, never acted on. This package
 * reads in a read-only transaction and its only output is an admin alert; {@code AbuseSignalBoundaryTest} fails the
 * build if it ever depends on a Trust, Venue or Booking command.
 */
package ps.e7gz.admin.internal.abuse;
