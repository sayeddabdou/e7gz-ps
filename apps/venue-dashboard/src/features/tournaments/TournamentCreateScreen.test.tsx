import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { ApiClient } from "../../api";
import { messages, MessagesContext } from "../../i18n";
import { TournamentCreateScreen } from "./TournamentCreateScreen";

const resources = [{ activity: "PLAYSTATION", baseState: "ACTIVE", consoleType: "PS5", id: "r-1", name: "Room 1", operationalRestriction: "NONE" }];

afterEach(() => cleanup());

describe("venue tournament creation", () => {
  it("uses friendly date/time controls and submits a Cairo instant", async () => {
    const post = vi.fn().mockResolvedValue({ data: { data: { tournamentId: "t-new" }, meta: { correlationId: "c", serverTime: "2026-11-28T10:00:00Z" } } });
    const created = vi.fn();
    const { container } = render(<MessagesContext.Provider value={messages.en}><TournamentCreateScreen api={{ GET: vi.fn().mockResolvedValue({ data: { data: resources } }), POST: post } as unknown as ApiClient} onCancel={vi.fn()} onCreated={created} /></MessagesContext.Provider>);
    await screen.findByText("Room 1");
    fireEvent.click(screen.getByRole("checkbox"));
    fireEvent.change(container.querySelector('input[type="date"]')!, { target: { value: "2026-11-30" } });
    fireEvent.change(container.querySelector('input[type="time"]')!, { target: { value: "18:00" } });
    fireEvent.change(screen.getByText(messages.en.tournaments.fields.entryFee).parentElement!.querySelector("input")!, { target: { value: "25" } });
    fireEvent.click(screen.getByRole("button", { name: messages.en.tournaments.form.submit }));
    await waitFor(() => expect(created).toHaveBeenCalledWith("t-new"));
    expect(post.mock.calls[0]![1].body).toMatchObject({ activity: "PLAYSTATION", capacity: 8, durationMinutes: 60, entryFee: { amount: "25.00", currency: "EGP" }, playMode: "SINGLE", resourceIds: ["r-1"], startAt: "2026-11-30T16:00:00.000Z", visibility: "PUBLIC" });
  });

  it("reuses a key for unchanged network retry and changes it after the payload changes", async () => {
    const post = vi.fn().mockRejectedValue(new Error("offline"));
    const { container } = render(<MessagesContext.Provider value={messages.en}><TournamentCreateScreen api={{ GET: vi.fn().mockResolvedValue({ data: { data: resources } }), POST: post } as unknown as ApiClient} onCancel={vi.fn()} onCreated={vi.fn()} /></MessagesContext.Provider>);
    await screen.findByText("Room 1"); fireEvent.click(screen.getByRole("checkbox"));
    fireEvent.change(container.querySelector('input[type="date"]')!, { target: { value: "2026-11-30" } });
    fireEvent.change(container.querySelector('input[type="time"]')!, { target: { value: "18:00" } });
    const submit = screen.getByRole("button", { name: messages.en.tournaments.form.submit });
    fireEvent.click(submit); await waitFor(() => expect(post).toHaveBeenCalledTimes(1));
    fireEvent.click(submit); await waitFor(() => expect(post).toHaveBeenCalledTimes(2));
    expect(post.mock.calls[0]![1].params.header["Idempotency-Key"]).toBe(post.mock.calls[1]![1].params.header["Idempotency-Key"]);
    fireEvent.change(screen.getByRole("spinbutton"), { target: { value: "16" } });
    fireEvent.click(submit); await waitFor(() => expect(post).toHaveBeenCalledTimes(3));
    expect(post.mock.calls[2]![1].params.header["Idempotency-Key"]).not.toBe(post.mock.calls[1]![1].params.header["Idempotency-Key"]);
    fireEvent.change(screen.getByRole("spinbutton"), { target: { value: "8" } });
    fireEvent.click(submit); await waitFor(() => expect(post).toHaveBeenCalledTimes(4));
    expect(post.mock.calls[3]![1].params.header["Idempotency-Key"]).not.toBe(post.mock.calls[0]![1].params.header["Idempotency-Key"]);
  });
});
