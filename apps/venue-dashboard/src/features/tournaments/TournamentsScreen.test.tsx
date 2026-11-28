import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { components } from "@e7gz/api-client";
import type { ApiClient } from "../../api";
import { messages, MessagesContext } from "../../i18n";
import { TournamentsScreen } from "./TournamentsScreen";

const listing: components["schemas"]["VenueTournamentListing"] = {
  activity: "PLAYSTATION", approvalExpiresAt: "2026-11-28T12:01:05Z", businessDate: "2026-11-28",
  capacity: 16, capacityOccupiedCount: 9, checkpointAt: "2026-11-28T11:45:00Z", creatorUsername: "player01",
  endAt: "2026-11-28T14:00:00Z", hostType: "PLAYER", playMode: "SINGLE", roomNames: ["Room 1"],
  startAt: "2026-11-28T12:00:00Z", status: "PENDING_VENUE_APPROVAL", terminalReason: null,
  tournamentId: "t-1", venueCost: { amount: "300.00", currency: "EGP" }, visibility: "PUBLIC",
};

const response = (items = [listing], nextCursor: string | null = null) => ({
  data: { data: { items, nextCursor }, meta: { correlationId: "c-1", serverTime: "2026-11-28T12:00:00Z" } },
});

function view(api: ApiClient, overrides: Partial<Parameters<typeof TournamentsScreen>[0]> = {}) {
  return render(<MessagesContext.Provider value={messages.en}><TournamentsScreen api={api} enableSound={vi.fn()} onCreate={vi.fn()} onOpenTournament={vi.fn()} soundState="disabled" tournamentChangeVersion={0} {...overrides} /></MessagesContext.Provider>);
}

afterEach(() => cleanup());

describe("venue tournament lists", () => {
  it("loads requests, shows the server-clock countdown and opens create/detail", async () => {
    const get = vi.fn().mockResolvedValue(response());
    const open = vi.fn(); const create = vi.fn();
    view({ GET: get, POST: vi.fn() } as unknown as ApiClient, { onCreate: create, onOpenTournament: open });
    expect(screen.getByText(messages.en.tournaments.loading)).toBeTruthy();
    await screen.findByText("player01");
    expect(screen.getByText(/01:0[56]/u)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.create }));
    fireEvent.click(screen.getByRole("button", { name: "player01" }));
    expect(create).toHaveBeenCalledOnce(); expect(open).toHaveBeenCalledWith("t-1");
    expect(get.mock.calls[0]![1]).toEqual({ params: { query: { limit: 50, status: "PENDING_VENUE_APPROVAL" } } });
  });

  it("queries one current status and ended server-side", async () => {
    const get = vi.fn().mockResolvedValue(response([]));
    view({ GET: get, POST: vi.fn() } as unknown as ApiClient);
    await waitFor(() => expect(get).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.tabs.current }));
    await waitFor(() => expect(get.mock.calls.at(-1)![1]).toEqual({ params: { query: { limit: 50, status: "WAITING_FOR_PLAYERS" } } }));
    fireEvent.change(screen.getByRole("combobox"), { target: { value: "ACTIVE" } });
    await waitFor(() => expect(get.mock.calls.at(-1)![1]).toEqual({ params: { query: { limit: 50, status: "ACTIVE" } } }));
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.tabs.ended }));
    await waitFor(() => expect(get.mock.calls.at(-1)![1]).toEqual({ params: { query: { ended: true, limit: 50 } } }));
  });

  it("ignores a late response after the selected tab changes", async () => {
    let resolveOld: ((value: ReturnType<typeof response>) => void) | undefined;
    const old = new Promise<ReturnType<typeof response>>((resolve) => { resolveOld = resolve; });
    const ended = { ...listing, creatorUsername: "ended-player", status: "COMPLETED", approvalExpiresAt: null } as const;
    const get = vi.fn().mockReturnValueOnce(old).mockResolvedValueOnce(response([ended]));
    view({ GET: get, POST: vi.fn() } as unknown as ApiClient);
    await waitFor(() => expect(get).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.tabs.ended }));
    await screen.findByText("ended-player");
    resolveOld?.(response());
    await new Promise((resolve) => window.setTimeout(resolve, 0));
    expect(screen.queryByText("player01")).toBeNull();
  });

  it("reuses a decision key after network failure and refreshes a passed deadline", async () => {
    const post = vi.fn()
      .mockRejectedValueOnce(new Error("offline"))
      .mockResolvedValueOnce({ error: { error: { code: "DEADLINE_PASSED" } } });
    const get = vi.fn().mockResolvedValue(response());
    view({ GET: get, POST: post } as unknown as ApiClient);
    await screen.findByText("player01");
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.approve }));
    await screen.findByText(messages.en.tournaments.errors.network);
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.approve }));
    await screen.findByText(messages.en.tournaments.errors.DEADLINE_PASSED);
    expect(post.mock.calls[0]![1].params.header["Idempotency-Key"]).toBe(post.mock.calls[1]![1].params.header["Idempotency-Key"]);
    expect(get).toHaveBeenCalledTimes(2);
  });
});
