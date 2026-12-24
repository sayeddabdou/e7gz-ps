package ps.e7gz.identity.api;

import java.util.UUID;
import ps.e7gz.common.command.CommandContext;

/**
 * The Booking side of an account deletion / anonymisation, O19 (E7-127; PCR-016): in the command that anonymised the
 * User ({@code iam.anonymise_user}), after it, every open Online Booking of that Customer ends {@code CANCELLED} with
 * reason {@code ACCOUNT_DELETED} at the command instant:
 * <ul>
 *   <li>{@code PENDING}, {@code VENUE_RESPONSE_EXPIRED}, {@code AWAITING_CUSTOMER_CONFIRMATION} and {@code CONFIRMED}
 *       before its start - the room or the Late Confirm hold and the commitment released, no refund, no charge and no
 *       ledger row (NOT_APPLICABLE), and the Venue alone is told;</li>
 *   <li>a started booking continues, a finished one keeps its reason, and a Manual Booking is not the Customer's.</li>
 * </ul>
 * A booking that cannot be cancelled is a data defect and rolls the whole deletion back.
 *
 * <p>Declared here and implemented by the Booking module, which depends on Identity (CLAUDE.md section 3), as
 * {@link AccountDeletionTournaments} is by the Tournament module. The command must name the User in its lock set, so
 * that {@code begin_command} locks every booking of theirs. Running it twice changes nothing the second time.
 */
public interface AccountDeletionBookings {

    void accountDeleted(CommandContext command, UUID userId);
}
