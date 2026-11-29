import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { components } from "@e7gz/api-client";
import type { ApiClient } from "../../api";
import { messages, MessagesContext } from "../../i18n";
import { TournamentDetailScreen } from "./TournamentDetailScreen";

const base: components["schemas"]["VenueTournamentDetail"] = {
  activity: "PLAYSTATION", approvalExpiresAt: null, businessDate: "2026-11-30", capacity: 16, capacityOccupiedCount: 9,
  checkpointAt: "2026-11-30T15:45:00Z", createdAt: "2026-11-28T12:00:00Z", creatorParticipates: true,
  creatorUsername: "player01", durationMinutes: 120, endAt: "2026-11-30T18:00:00Z", entryFee: { amount: "25.00", currency: "EGP" },
  hostType: "PLAYER", inviteCode: "ABC12345", participants: [{ joinedAt: "2026-11-28T12:00:00Z", status: "INELIGIBLE", userId: "u-1", username: "blocked-player" }],
  playMode: "SINGLE", prize: { amount: "100.00", currency: "EGP" }, rooms: [{ consoleType: "PS5", hourlyPrice: { amount: "150.00", currency: "EGP" }, name: "Room 1", resourceId: "r-1" }],
  startAt: "2026-11-30T16:00:00Z", status: "WAITING_FOR_PLAYERS", terminalReason: null, tournamentId: "t-1", venueCost: { amount: "300.00", currency: "EGP" }, visibility: "PRIVATE",
};

function renderDetail(detail: components["schemas"]["VenueTournamentDetail"], post = vi.fn().mockResolvedValue({ data: { data: {}, meta: {} } })) {
  const get = vi.fn().mockResolvedValue({ data: { data: detail, meta: { correlationId: "c", serverTime: "2026-11-28T12:00:00Z" } } });
  render(<MessagesContext.Provider value={messages.en}><TournamentDetailScreen api={{ GET: get, POST: post } as unknown as ApiClient} onBack={vi.fn()} tournamentChangeVersion={0} tournamentId="t-1" /></MessagesContext.Provider>);
  return { get, post };
}

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("venue tournament detail", () => {
  it("renders occupied capacity and participant status without inventing a cause", async () => {
    renderDetail(base);
    await screen.findByText(/9\/16/u);
    expect(screen.getByText((_text, element) => element?.tagName === "LI" && element.textContent?.includes("blocked-player — Ineligible") === true)).toBeTruthy();
    expect(screen.getByText(messages.en.tournaments.detail.moneyNotice)).toBeTruthy();
  });

  it("cancels WAITING without an Owner PIN", async () => {
    const { post } = renderDetail(base);
    await screen.findByText(/9\/16/u);
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.cancel }));
    expect(screen.queryByText(messages.en.tournaments.fields.ownerPin)).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.confirmCancel }));
    await waitFor(() => expect(post).toHaveBeenCalledOnce());
    expect(post.mock.calls[0]![1].body).toEqual({});
  });

  it("requires and clears the PIN for CONFIRMED cancellation failures", async () => {
    const post = vi.fn().mockRejectedValue(new Error("offline"));
    renderDetail({ ...base, status: "CONFIRMED" }, post);
    await screen.findByText(/9\/16/u); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.cancel }));
    const pin = screen.getByLabelText(messages.en.tournaments.fields.ownerPin) as HTMLInputElement;
    fireEvent.change(pin, { target: { value: "1234" } }); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.confirmCancel }));
    await screen.findByText(messages.en.tournaments.errors.network); expect(pin.value).toBe("");
    expect(post.mock.calls[0]![1].body).toEqual({ ownerPassword: "1234" });
    const firstKey = post.mock.calls[0]![1].params.header["Idempotency-Key"];
    fireEvent.change(pin, { target: { value: "1234" } }); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.confirmCancel }));
    await waitFor(() => expect(post).toHaveBeenCalledTimes(2));
    expect(post.mock.calls[1]![1].params.header["Idempotency-Key"]).toBe(firstKey);
    await waitFor(() => expect(pin.value).toBe(""));
    fireEvent.change(pin, { target: { value: "4321" } }); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.confirmCancel }));
    await waitFor(() => expect(post).toHaveBeenCalledTimes(3));
    expect(post.mock.calls[2]![1].params.header["Idempotency-Key"]).not.toBe(firstKey);
  });

  it("requires PIN and reason for ACTIVE operational termination", async () => {
    const { post } = renderDetail({ ...base, status: "ACTIVE" });
    await screen.findByText(/9\/16/u); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.terminate }));
    fireEvent.change(screen.getByLabelText(messages.en.tournaments.fields.ownerPin), { target: { value: "1234" } });
    fireEvent.change(screen.getByLabelText(messages.en.tournaments.fields.terminationReason), { target: { value: "Power failure" } });
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.confirmTerminate }));
    await waitFor(() => expect(post).toHaveBeenCalledOnce());
    expect(post.mock.calls[0]![1].body).toEqual({ ownerPassword: "1234", reason: "Power failure" });
  });

  it("limits the termination reason and shows its character count", async () => {
    renderDetail({ ...base, status: "ACTIVE" });
    await screen.findByText(/9\/16/u); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.terminate }));
    const reason = screen.getByLabelText(messages.en.tournaments.fields.terminationReason) as HTMLTextAreaElement;
    expect(reason.maxLength).toBe(500);
    expect(screen.getByText(messages.en.tournaments.detail.reasonCount(0))).toBeTruthy();
    fireEvent.change(reason, { target: { value: "Power failure" } });
    expect(screen.getByText(messages.en.tournaments.detail.reasonCount(13))).toBeTruthy();
  });

  it("keeps only digits in the Owner PIN", async () => {
    renderDetail({ ...base, status: "CONFIRMED" });
    await screen.findByText(/9\/16/u); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.cancel }));
    const pin = screen.getByLabelText(messages.en.tournaments.fields.ownerPin) as HTMLInputElement;
    fireEvent.change(pin, { target: { value: "1a2b34" } });
    expect(pin.value).toBe("1234");
  });

  it("closes a protected action dialog when a refresh changes the tournament status", async () => {
    const get = vi.fn()
      .mockResolvedValueOnce({ data: { data: { ...base, status: "CONFIRMED" }, meta: { correlationId: "c", serverTime: "2026-11-28T12:00:00Z" } } })
      .mockResolvedValueOnce({ data: { data: { ...base, status: "ACTIVE" }, meta: { correlationId: "c", serverTime: "2026-11-28T12:00:01Z" } } });
    const api = { GET: get, POST: vi.fn() } as unknown as ApiClient;
    const rendered = render(<MessagesContext.Provider value={messages.en}><TournamentDetailScreen api={api} onBack={vi.fn()} tournamentChangeVersion={0} tournamentId="t-1" /></MessagesContext.Provider>);
    await screen.findByText(/9\/16/u); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.cancel }));
    expect(screen.getByLabelText(messages.en.tournaments.fields.ownerPin)).toBeTruthy();

    rendered.rerender(<MessagesContext.Provider value={messages.en}><TournamentDetailScreen api={api} onBack={vi.fn()} tournamentChangeVersion={1} tournamentId="t-1" /></MessagesContext.Provider>);
    await waitFor(() => expect(get).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByRole("button", { name: messages.en.tournaments.detail.confirmCancel })).toBeNull());
  });

  it("clears the PIN and fails closed when secure fingerprinting is unavailable", async () => {
    const original = globalThis.crypto;
    vi.stubGlobal("crypto", { getRandomValues: original.getRandomValues.bind(original), randomUUID: original.randomUUID.bind(original) });
    const { post } = renderDetail({ ...base, status: "CONFIRMED" });
    await screen.findByText(/9\/16/u); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.cancel }));
    const pin = screen.getByLabelText(messages.en.tournaments.fields.ownerPin) as HTMLInputElement;
    fireEvent.change(pin, { target: { value: "1234" } }); fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.detail.confirmCancel }));
    await screen.findByText(messages.en.tournaments.errors.unexpected);
    expect(pin.value).toBe(""); expect(post).not.toHaveBeenCalled();
  });
});
