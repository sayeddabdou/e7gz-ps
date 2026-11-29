import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { createAdminApiClient } from "../../api";
import { TournamentAbuseAlertsScreen, TournamentDetailScreen, TournamentsScreen, tournamentStatusLabels, tournamentTerminalReasonLabels } from "./TournamentsScreen";

afterEach(cleanup);
const meta = { correlationId: "c-1", serverTime: "2026-11-29T10:00:00Z" };
const json = (data: unknown) => new Response(JSON.stringify({ data, meta }), { status: 200, headers: { "Content-Type": "application/json" } });
const errorJson = (code: string, status = 500) => new Response(JSON.stringify({ error: { code }, meta }), { status, headers: { "Content-Type": "application/json" } });
const tournament = { tournamentId: "11111111-1111-4111-8111-111111111111", venueId: "22222222-2222-4222-8222-222222222222", venueName: "Level Up", creatorUserId: "33333333-3333-4333-8333-333333333333", creatorUsername: "omar", hostType: "PLAYER", activity: "PLAYSTATION", visibility: "PUBLIC", capacity: 8, capacityOccupiedCount: 3, startAt: "2026-12-01T18:00:00Z", endAt: "2026-12-01T20:00:00Z", createdAt: "2026-11-29T08:00:00Z", status: "WAITING_FOR_PLAYERS", terminalReason: null };
const venue = { id: tournament.venueId, areaId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", name: tournament.venueName, addressLine: "Nasr City", latitude: 30.05, longitude: 31.33, marketplaceStatus: "ACTIVE", createdAt: tournament.createdAt };

describe("Admin tournaments", () => {
  it("lists tournaments and sends contract filters", async () => {
    const requests: Request[] = [];
    let finishFilter!: (response: Response) => void;
    const filterResponse = new Promise<Response>((resolve) => { finishFilter = resolve; });
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async (request: Request) => {
      requests.push(request);
      if (request.url.includes("/admin/venues")) return json({ items: [venue], nextCursor: null });
      if (request.url.includes("status=ACTIVE")) return filterResponse;
      return json({ items: [tournament], nextCursor: null });
    });
    render(<MemoryRouter><TournamentsScreen api={api} /></MemoryRouter>);
    expect(await screen.findByRole("link", { name: "View" })).toBeTruthy();
    expect(screen.getAllByText("Waiting for players").length).toBeGreaterThan(0);
    expect(screen.getByRole("option", { name: "Level Up" })).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Status"), { target: { value: "ACTIVE" } });
    expect(screen.getByRole("status").textContent).toContain("Loading");
    await waitFor(() => expect(requests.at(-1)!.url).toContain("status=ACTIVE"));
    finishFilter(json({ items: [], nextCursor: null }));
    expect(await screen.findByText("No tournaments found.")).toBeTruthy();
  });

  it("keeps loaded tournaments visible when Load more fails", async () => {
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async (request: Request) => {
      if (request.url.includes("/admin/venues")) return json({ items: [venue], nextCursor: null });
      if (request.url.includes("cursor=next")) return errorJson("INTERNAL_ERROR");
      return json({ items: [tournament], nextCursor: "next" });
    });
    render(<MemoryRouter><TournamentsScreen api={api} /></MemoryRouter>);
    expect(await screen.findByRole("link", { name: "View" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Load more" }));
    expect(await screen.findByText(/Could not load more tournaments/)).toBeTruthy();
    expect(screen.getAllByText("Level Up").length).toBeGreaterThan(0);
  });

  it("shows loading and recovers when a failed list refresh is retried", async () => {
    let tournamentReads = 0;
    let finishRetry!: (response: Response) => void;
    const retryResponse = new Promise<Response>((resolve) => { finishRetry = resolve; });
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async (request: Request) => {
      if (request.url.includes("/admin/venues")) return json({ items: [venue], nextCursor: null });
      tournamentReads += 1;
      return tournamentReads === 1 ? errorJson("INTERNAL_ERROR") : retryResponse;
    });
    render(<MemoryRouter><TournamentsScreen api={api} /></MemoryRouter>);
    const retry = await screen.findByRole("button", { name: "Retry" });
    fireEvent.click(retry);
    expect(screen.getByRole("status").textContent).toContain("Loading");
    finishRetry(json({ items: [tournament], nextCursor: null }));
    expect(await screen.findByRole("link", { name: "View" })).toBeTruthy();
  });

  it("shows all detail facts, reserved capacity, full names and requires a cancel reason", async () => {
    const requests: Request[] = [];
    const participantId = "44444444-4444-4444-8444-444444444444";
    const detail = { ...tournament, businessDate: "2026-12-01", approvalExpiresAt: null, checkpointAt: "2026-12-01T17:30:00Z", creationFee: { amount: "25.00", currency: "EGP" }, creatorParticipates: false, durationMinutes: 120, entryFee: { amount: "50.00", currency: "EGP" }, participants: [{ userId: participantId, username: "mona", status: "INELIGIBLE", joinedAt: "2026-11-29T09:00:00Z" }], playMode: "SINGLE", prize: { amount: "500.00", currency: "EGP" }, roomNames: ["Room 1", "Room 2"], venueCost: { amount: "300.00", currency: "EGP" } };
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async (request: Request) => {
      requests.push(request);
      if (request.url.includes("/users/")) { const creator = request.url.includes(String(detail.creatorUserId)); return json({ user: { userId: creator ? detail.creatorUserId : participantId, username: creator ? "omar" : "mona", fullName: creator ? "Omar Khaled" : "Mona Ali", phone: "+201000000001", phoneVerified: true, email: "o@example.com", deleted: false, joinedAt: detail.createdAt, completedBookings: 12, consecutiveNoShows: 0, penaltyStage: 0, banned: false, verifiedPlayerStatus: "VERIFIED" }, emailVerified: true, verifiedPlayerQualification: "QUALIFIED", currentThreshold: 3, activeBan: null, pointsBalance: 0, walletBalance: { amount: "0", currency: "EGP" }, referralCode: "X", termsAcceptance: null }); }
      if (request.method === "POST") return json({ tournamentId: detail.tournamentId, status: "CANCELLED", terminalReason: "ADMIN_CANCELLED" });
      return json(detail);
    });
    render(<MemoryRouter initialEntries={[`/tournaments/${detail.tournamentId}`]}><Routes><Route path="/tournaments/:tournamentId" element={<TournamentDetailScreen api={api} />} /></Routes></MemoryRouter>);
    expect(await screen.findByRole("heading", { name: "Level Up tournament" })).toBeTruthy();
    expect(await screen.findByText("Omar Khaled")).toBeTruthy();
    expect(await screen.findByText("Mona Ali")).toBeTruthy();
    expect(screen.getByText("Player · organizer only")).toBeTruthy();
    expect(screen.getByText("3 places occupied or reserved · 5 available")).toBeTruthy();
    expect(screen.getByText("Room 1, Room 2")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Cancel tournament" }));
    expect(screen.getByRole("button", { name: "Confirm cancellation" }).hasAttribute("disabled")).toBe(true);
    fireEvent.change(screen.getByLabelText("Cancellation reason"), { target: { value: "Policy breach confirmed" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm cancellation" }));
    await waitFor(() => expect(requests.some((request) => request.method === "POST")).toBe(true));
    const post = requests.find((request) => request.method === "POST")!;
    expect(post.headers.get("Idempotency-Key")).toBeTruthy();
    expect(await post.clone().json()).toEqual({ reason: "Policy breach confirmed" });
  });

  it("does not offer cancellation for terminal tournaments", async () => {
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async () => json({ ...tournament, businessDate: "2026-12-01", approvalExpiresAt: null, checkpointAt: tournament.startAt, creationFee: { amount: "0", currency: "EGP" }, creatorParticipates: true, durationMinutes: 120, entryFee: { amount: "0", currency: "EGP" }, participants: [], playMode: "SINGLE", prize: { amount: "0", currency: "EGP" }, roomNames: [], venueCost: { amount: "0", currency: "EGP" }, status: "COMPLETED" }));
    render(<MemoryRouter initialEntries={[`/tournaments/${tournament.tournamentId}`]}><Routes><Route path="/tournaments/:tournamentId" element={<TournamentDetailScreen api={api} />} /></Routes></MemoryRouter>);
    await screen.findByRole("heading", { name: "Level Up tournament" });
    expect(screen.queryByRole("button", { name: "Cancel tournament" })).toBeNull();
  });

  it("guards double cancellation and refreshes after ADMIN_ACTION_NOT_ALLOWED", async () => {
    const detail = { ...tournament, businessDate: "2026-12-01", approvalExpiresAt: null, checkpointAt: tournament.startAt, creationFee: { amount: "0", currency: "EGP" }, creatorParticipates: false, durationMinutes: 120, entryFee: { amount: "0", currency: "EGP" }, participants: [], playMode: "SINGLE", prize: { amount: "0", currency: "EGP" }, roomNames: [], venueCost: { amount: "0", currency: "EGP" } };
    let detailReads = 0;
    let posts = 0;
    let finishPost!: (response: Response) => void;
    const postResponse = new Promise<Response>((resolve) => { finishPost = resolve; });
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async (request: Request) => {
      if (request.method === "POST") { posts += 1; return postResponse; }
      if (request.url.includes("/users/")) return errorJson("NOT_FOUND", 404);
      detailReads += 1;
      return json(detail);
    });
    render(<MemoryRouter initialEntries={[`/tournaments/${detail.tournamentId}`]}><Routes><Route path="/tournaments/:tournamentId" element={<TournamentDetailScreen api={api} />} /></Routes></MemoryRouter>);
    await screen.findByRole("heading", { name: "Level Up tournament" });
    fireEvent.click(screen.getByRole("button", { name: "Cancel tournament" }));
    fireEvent.change(screen.getByLabelText("Cancellation reason"), { target: { value: "State changed elsewhere" } });
    const confirm = screen.getByRole("button", { name: "Confirm cancellation" });
    fireEvent.click(confirm);
    fireEvent.click(confirm);
    await waitFor(() => expect(posts).toBe(1));
    finishPost(errorJson("ADMIN_ACTION_NOT_ALLOWED", 409));
    expect(await screen.findByText("This action is no longer allowed. Refresh and look again.")).toBeTruthy();
    await waitFor(() => expect(detailReads).toBe(2));
  });

  it("shows tournament abuse alerts without mutation actions", async () => {
    const requests: Request[] = [];
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async (request: Request) => { requests.push(request); return json({ items: [{ id: "a-1", kind: "TOURNAMENT_CANCELLATION_ABUSE", severity: "RISK", subjectType: "VENUE", subjectId: tournament.venueId, payload: { tournamentId: tournament.tournamentId, cancellationCount: 4 }, correlationId: "c-1", createdAt: tournament.createdAt, acknowledgedAt: null, acknowledgedByAdminId: null }], nextCursor: null }); });
    render(<MemoryRouter><TournamentAbuseAlertsScreen api={api} /></MemoryRouter>);
    expect(await screen.findByText("Tournament cancellation abuse")).toBeTruthy();
    expect(requests[0]!.url).toContain("kind=TOURNAMENT_CANCELLATION_ABUSE");
    expect(screen.queryByRole("button", { name: /acknowledge|cancel|change/i })).toBeNull();
  });

  it("keeps abuse alerts visible when Load more fails", async () => {
    const alert = { id: "a-1", kind: "TOURNAMENT_CANCELLATION_ABUSE", severity: "RISK", subjectType: "VENUE", subjectId: tournament.venueId, payload: { tournamentId: tournament.tournamentId }, correlationId: "c-1", createdAt: tournament.createdAt, acknowledgedAt: null, acknowledgedByAdminId: null };
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async (request: Request) => request.url.includes("cursor=next") ? errorJson("INTERNAL_ERROR") : json({ items: [alert], nextCursor: "next" }));
    render(<MemoryRouter><TournamentAbuseAlertsScreen api={api} /></MemoryRouter>);
    expect(await screen.findByText("Tournament cancellation abuse")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Load more" }));
    expect(await screen.findByRole("alert")).toBeTruthy();
    expect(screen.getByText("Tournament cancellation abuse")).toBeTruthy();
  });

  it("maps every API tournament status and terminal reason", async () => {
    const contract = await import("../../../../../packages/api-client/openapi.json");
    const schemas = contract.default.components.schemas;
    expect(Object.keys(tournamentStatusLabels).sort()).toEqual([...schemas.TournamentStatus.enum].sort());
    expect(Object.keys(tournamentTerminalReasonLabels).sort()).toEqual([...schemas.TournamentTerminalReason.enum].sort());
  });
});
