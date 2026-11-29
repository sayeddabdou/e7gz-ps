import { describe, expect, it } from "vitest";
import { approvalSecondsRemaining, clockOffsetFrom } from "./tournamentTime";

describe("venue tournament approval clock", () => {
  it("uses server time when the device clock is ten minutes fast", () => {
    const deviceNow = Date.parse("2026-11-28T12:10:00Z");
    const offset = clockOffsetFrom("2026-11-28T12:00:00Z", deviceNow);
    expect(approvalSecondsRemaining("2026-11-28T12:01:05Z", offset, deviceNow)).toBe(65);
  });

  it("returns zero for missing and elapsed deadlines", () => {
    const now = Date.parse("2026-11-28T12:00:00Z");
    expect(approvalSecondsRemaining(null, 0, now)).toBe(0);
    expect(approvalSecondsRemaining("2026-11-28T11:59:59Z", 0, now)).toBe(0);
  });

  it("rounds a partial final second up", () => {
    const now = Date.parse("2026-11-28T12:00:00.250Z");
    expect(approvalSecondsRemaining("2026-11-28T12:00:01Z", 0, now)).toBe(1);
  });
});
