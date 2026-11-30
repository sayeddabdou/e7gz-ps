import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, expect, it } from "vitest";
import { createAdminApiClient } from "../../api";
import { ReviewReportsScreen } from "./ReviewReportsScreen";
import { AccountDeletionRequestsScreen } from "../account-deletion/AccountDeletionRequestsScreen";

afterEach(cleanup);
it("clears open deletion rows immediately when switching to completed requests", async () => {
  const api = createAdminApiClient({ apiBaseUrl: "http://api" }, undefined, async (request: Request) => {
    if (new URL(request.url).searchParams.get("completed") === "true") return new Promise<Response>(() => undefined);
    return json({ items: [{ userId: "u1", deletionRequestId: "d1", username: "omar", fullName: "Omar", requestedAt: "2026-11-30T09:00:00Z", completedAt: null }], nextCursor: null });
  });
  render(<MemoryRouter><AccountDeletionRequestsScreen api={api} /></MemoryRouter>);
  await screen.findByRole("button", { name: "Complete anonymisation" });
  fireEvent.change(screen.getByLabelText("Request state"), { target: { value: "completed" } });
  expect(screen.queryByRole("button", { name: "Complete anonymisation" })).toBeNull();
  expect(screen.getByRole("status").textContent).toBe("Loading…");
});
it("treats ACCOUNT_DELETED on anonymisation retry as already completed and refreshes", async () => {
  let gets = 0;
  const item = { userId: "u1", deletionRequestId: "d1", username: "omar", fullName: "Omar", requestedAt: "2026-11-30T09:00:00Z", completedAt: null };
  const api = createAdminApiClient({ apiBaseUrl: "http://api" }, undefined, async (request: Request) => {
    if (request.method === "POST") return new Response(JSON.stringify({ error: { code: "ACCOUNT_DELETED" }, meta: {} }), { status: 403, headers: { "Content-Type": "application/json" } });
    gets += 1;
    return json({ items: gets === 1 ? [item] : [], nextCursor: null });
  });
  render(<MemoryRouter><AccountDeletionRequestsScreen api={api} /></MemoryRouter>);
  fireEvent.click(await screen.findByRole("button", { name: "Complete anonymisation" }));
  fireEvent.change(screen.getByLabelText("Confirm username"), { target: { value: "omar" } });
  fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "Customer request" } });
  fireEvent.click(screen.getByRole("button", { name: "Yes, anonymise account" }));
  await screen.findByText("Already completed.");
  await waitFor(() => expect(gets).toBe(2));
  expect(screen.queryByRole("button", { name: "Complete anonymisation" })).toBeNull();
  expect(screen.queryByRole("alert")).toBeNull();
});
const meta = { correlationId: "test", serverTime: "2026-11-30T09:00:00Z" };
const json = (data: unknown) => new Response(JSON.stringify({ data, meta }), { headers: { "Content-Type": "application/json" } });
it("resolves a report with a required note without moderating its review", async () => {
  const posts: Request[] = [];
  const report = { reportId: "r1", reviewId: "v1", reporter: { fullName: "Omar", username: "omar" }, reason: "Abuse", details: "Details", createdAt: meta.serverTime, resolvedAt: null };
  const api = createAdminApiClient({ apiBaseUrl: "http://api" }, undefined, async (request: Request) => {
    if (request.method === "POST") { posts.push(request.clone()); return json({ ...report, resolvedAt: meta.serverTime }); }
    return json({ items: [report], nextCursor: null });
  });
  render(<MemoryRouter><ReviewReportsScreen api={api} /></MemoryRouter>);
  fireEvent.click(await screen.findByRole("button", { name: "Resolve" }));
  expect(screen.getByRole("button", { name: "Resolve report" }).hasAttribute("disabled")).toBe(true);
  fireEvent.change(screen.getByLabelText("Resolution note"), { target: { value: "  Checked report  " } });
  fireEvent.click(screen.getByRole("button", { name: "Resolve report" }));
  await waitFor(() => expect(posts.length).toBe(1));
  expect(posts[0]!.url).toContain("/review-reports/r1/resolve");
  expect(await posts[0]!.json()).toEqual({ resolutionNote: "Checked report" });
});

it("requires both an audit reason and typed username before anonymising", async () => {
  const posts: Request[] = [];
  const item = { userId: "u1", deletionRequestId: "d1", username: "omar", fullName: "Omar", requestedAt: meta.serverTime, completedAt: null };
  const api = createAdminApiClient({ apiBaseUrl: "http://api" }, undefined, async (request: Request) => {
    if (request.method === "POST") { posts.push(request.clone()); return json({}); }
    return json({ items: [item], nextCursor: null });
  });
  render(<MemoryRouter><AccountDeletionRequestsScreen api={api} /></MemoryRouter>);
  fireEvent.click(await screen.findByRole("button", { name: "Complete anonymisation" }));
  const confirm = screen.getByRole("button", { name: "Yes, anonymise account" });
  expect(confirm.hasAttribute("disabled")).toBe(true);
  fireEvent.change(screen.getByLabelText("Confirm username"), { target: { value: "omar" } });
  expect(confirm.hasAttribute("disabled")).toBe(true);
  fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "Customer request" } });
  fireEvent.click(confirm);
  await waitFor(() => expect(posts.length).toBe(1));
  expect(posts[0]!.url).toContain("/users/u1/anonymise");
  expect(await posts[0]!.json()).toEqual({ reason: "Customer request" });
});
