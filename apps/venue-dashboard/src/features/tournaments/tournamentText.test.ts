import type { components } from "@e7gz/api-client";
import { describe, expect, it } from "vitest";
import openApi from "../../../../../packages/api-client/openapi.json";
import { messages, type Language } from "../../i18n";
import {
  tournamentErrorMessage,
  tournamentParticipantStatusText,
  tournamentStatusText,
  tournamentTerminalReasonText,
} from "./tournamentText";

type TournamentStatus = components["schemas"]["TournamentStatus"];
type TerminalReason = components["schemas"]["TournamentTerminalReason"];
type ParticipantStatus = components["schemas"]["TournamentParticipantStatus"];

const statuses = openApi.components.schemas.TournamentStatus.enum as TournamentStatus[];
const reasons = openApi.components.schemas.TournamentTerminalReason.enum as TerminalReason[];
const participantStatuses = openApi.components.schemas.TournamentParticipantStatus.enum as ParticipantStatus[];
const languages: Language[] = ["en", "ar"];

describe("venue tournament copy", () => {
  it.each(languages)("matches every tournament enum in the generated contract for %s", (language) => {
    const copy = messages[language].tournaments;
    expect(Object.keys(copy.statuses).sort()).toEqual([...statuses].sort());
    expect(Object.keys(copy.terminalReasons).filter((key) => key !== "fallback").sort()).toEqual([...reasons].sort());
    expect(Object.keys(copy.participantStatuses).sort()).toEqual([...participantStatuses].sort());
  });

  it.each(languages)("renders localized contract values instead of raw codes for %s", (language) => {
    const copy = messages[language];
    statuses.forEach((status) => expect(tournamentStatusText(status, copy)).not.toBe(status));
    reasons.forEach((reason) => expect(tournamentTerminalReasonText(reason, copy)).not.toBe(reason));
    participantStatuses.forEach((status) => expect(tournamentParticipantStatusText(status, copy)).not.toBe(status));
  });

  it.each(languages)("does not invent an ineligibility cause for %s", (language) => {
    const value = tournamentParticipantStatusText("INELIGIBLE", messages[language]);
    expect(value.toLowerCase()).not.toContain("ban");
    expect(value).not.toContain("حظر");
  });

  it.each(languages)("maps the required action and validation errors for %s", (language) => {
    const copy = messages[language];
    const unknown = tournamentErrorMessage("UNKNOWN_SERVER_CODE", copy);
    [
      "DEADLINE_PASSED",
      "OPERATIONAL_STATE_CHANGED",
      "OWNER_PASSWORD_REQUIRED",
      "OWNER_PASSWORD_INVALID",
      "TOURNAMENT_RESOURCE_CONFLICT",
      "TOURNAMENT_CREATION_CUTOFF_PASSED",
      "INTERVAL_NOT_WITHIN_ONE_SESSION",
      "IDEMPOTENCY_KEY_REUSED",
    ].forEach((code) => expect(tournamentErrorMessage(code, copy)).not.toBe(unknown));
  });
});
