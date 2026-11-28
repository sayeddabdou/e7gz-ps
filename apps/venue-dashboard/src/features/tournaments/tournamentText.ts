import type { components } from "@e7gz/api-client";
import type { Messages } from "../../i18n";

type TournamentStatus = components["schemas"]["TournamentStatus"];
type TerminalReason = components["schemas"]["TournamentTerminalReason"];
type ParticipantStatus = components["schemas"]["TournamentParticipantStatus"];

export function tournamentStatusText(status: TournamentStatus, messages: Messages): string {
  return messages.tournaments.statuses[status];
}

export function tournamentTerminalReasonText(
  reason: TerminalReason | string | null | undefined,
  messages: Messages,
): string | undefined {
  if (!reason) return undefined;
  return messages.tournaments.terminalReasons[reason as TerminalReason]
    ?? messages.tournaments.terminalReasons.fallback;
}

export function tournamentParticipantStatusText(status: ParticipantStatus, messages: Messages): string {
  return messages.tournaments.participantStatuses[status];
}

export function tournamentErrorMessage(code: string | undefined, messages: Messages): string {
  if (!code) return messages.tournaments.errors.unexpected;
  return messages.tournaments.errors[code as keyof typeof messages.tournaments.errors]
    ?? messages.tournaments.errors.unexpected;
}
