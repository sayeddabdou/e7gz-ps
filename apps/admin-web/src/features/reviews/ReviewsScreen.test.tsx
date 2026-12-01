import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { createAdminApiClient } from "../../api";
import { ReviewDetailScreen, ReviewsScreen } from "./ReviewsScreen";

afterEach(cleanup);

const meta = { correlationId: "c-1", serverTime: "2026-11-30T09:00:00Z" };
const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const review = {
  reviewId: "11111111-1111-4111-8111-111111111111", venueId: "22222222-2222-4222-8222-222222222222", venueName: "Arena", rating: 4, comment: "Clean rooms", status: "PENDING_MODERATION", createdAt: "2026-11-30T09:00:00Z", updatedAt: "2026-11-30T09:00:00Z", deletedByAuthor: false, openReports: 1,
  author: { userId: "33333333-3333-4333-8333-333333333333", username: "omar", fullName: "Omar Hassan", deleted: false },
};

describe("ReviewsScreen", () => {
  it("clears old rows immediately while a changed filter is loading", async () => {
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, undefined, async (request: Request) => {
      if (new URL(request.url).searchParams.has("status")) return new Promise<Response>(() => undefined);
      return json(200, { data: { items: [review], nextCursor: null }, meta });
    });
    render(<MemoryRouter><ReviewsScreen api={api} /></MemoryRouter>);
    await screen.findByText("Clean rooms");
    fireEvent.change(screen.getByLabelText("Status"), { target: { value: "HIDDEN" } });
    expect(screen.queryByText("Clean rooms")).toBeNull();
    expect(screen.getByRole("status").textContent).toBe("Loading…");
  });
  it.each([
    ["PENDING_MODERATION", ["Approve", "Remove"]],
    ["ACTIVE", ["Hide", "Remove"]],
    ["HIDDEN", ["Restore", "Remove"]],
    ["REMOVED", []],
  ])("offers only valid actions for %s", async (status, actions) => {
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, undefined, async () => json(200, { data: { review: { ...review, status }, moderation: [], reports: [] }, meta }));
    render(<MemoryRouter initialEntries={[`/reviews/${review.reviewId}`]}><Routes><Route path="/reviews/:reviewId" element={<ReviewDetailScreen api={api} />} /></Routes></MemoryRouter>);
    await screen.findByText("Clean rooms");
    for (const name of ["Approve", "Hide", "Restore", "Remove"]) expect(Boolean(screen.queryByRole("button", { name }))).toBe(actions.includes(name));
  });
  it("maps removed-review errors and refreshes detail after a rejected moderation", async () => {
    let gets = 0;
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, undefined, async (request: Request) => {
      if (request.method === "POST") return json(422, { error: { code: "REVIEW_REMOVED_NOT_RESTORABLE" }, meta });
      gets += 1;
      return json(200, { data: { review: { ...review, status: gets === 1 ? "HIDDEN" : "REMOVED" }, moderation: [], reports: [] }, meta });
    });
    render(<MemoryRouter initialEntries={[`/reviews/${review.reviewId}`]}><Routes><Route path="/reviews/:reviewId" element={<ReviewDetailScreen api={api} />} /></Routes></MemoryRouter>);
    fireEvent.click(await screen.findByRole("button", { name: "Restore" }));
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "Checked" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm restore" }));
    await screen.findByText("A removed review cannot be changed.");
    await screen.findByText("★★★★ · Removed");
    expect(gets).toBe(2);
    expect(screen.queryByRole("button", { name: "Restore" })).toBeNull();
  });
  it("requires a moderation reason and sends a separate explicit moderation call", async () => {
    const requests: Request[] = [];
    const api = createAdminApiClient({ apiBaseUrl: "http://api" }, () => "token", async (request: Request) => {
      requests.push(request);
      if (request.method === "GET") return json(200, { data: { review, moderation: [], reports: [] }, meta });
      return json(200, { data: { moderationEventId: "44444444-4444-4444-8444-444444444444", reviewId: review.reviewId, action: "APPROVE", previousStatus: "PENDING_MODERATION", newStatus: "ACTIVE", reason: "Checked", adminId: "admin", occurredAt: "2026-11-30T09:01:00Z" }, meta });
    });
    render(<MemoryRouter initialEntries={[`/reviews/${review.reviewId}`]}><Routes><Route path="/reviews/:reviewId" element={<ReviewDetailScreen api={api} />} /></Routes></MemoryRouter>);
    fireEvent.click(await screen.findByRole("button", { name: "Approve" }));
    expect(screen.getByRole("button", { name: "Confirm approve" }).hasAttribute("disabled")).toBe(true);
    fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "Checked" } });
    fireEvent.click(screen.getByRole("button", { name: "Confirm approve" }));
    await screen.findByText("Review approved.");
    const post = requests.find((request) => request.method === "POST")!;
    expect(post.url).toContain(`/api/v1/admin/reviews/${review.reviewId}/approve`);
    expect(post.headers.get("Idempotency-Key")).toBeTruthy();
  });
});
