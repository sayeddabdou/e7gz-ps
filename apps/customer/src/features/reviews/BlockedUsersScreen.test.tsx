import { fireEvent, render, screen, waitFor } from "@testing-library/react-native";
import { createCustomerApiClient } from "../../api";
import { BlockedUsersScreen } from "./BlockedUsersScreen";

const config = { apiBaseUrl: "http://127.0.0.1:4010" };
const meta = { correlationId: "c-1", serverTime: "2026-11-29T10:00:00Z" };
const first = { blockId: "11111111-1111-4111-8111-111111111111", username: "ninja26", blockedAt: "2026-11-20T10:00:00Z" };
const second = { blockId: "22222222-2222-4222-8222-222222222222", username: "omar_k", blockedAt: "2026-11-21T10:00:00Z" };

const ok = (data: unknown) => new Response(JSON.stringify({ data, meta }), { status: 200, headers: { "Content-Type": "application/json" } });
const failure = (code: string, status: number) => new Response(JSON.stringify({ error: { code }, meta }), { status, headers: { "Content-Type": "application/json" } });

function blockedClient({ pages = [[first]], failUnblock = false, onUnblock }: { pages?: Array<Array<typeof first>>; failUnblock?: boolean; onUnblock?: (request: Request) => void } = {}) {
  let listCalls = 0;
  return createCustomerApiClient(config, async (request: Request) => {
    const url = new URL(request.url);
    if (request.method === "GET") {
      const page = pages[Math.min(listCalls, pages.length - 1)] ?? [];
      const nextCursor = listCalls + 1 < pages.length ? `page-${listCalls + 1}` : null;
      listCalls += 1;
      return ok({ items: page, nextCursor });
    }
    onUnblock?.(request);
    if (failUnblock) return failure("NOT_FOUND", 404);
    if (url.pathname.endsWith("/unblock")) return new Response(null, { status: 204 });
    return failure("NOT_FOUND", 404);
  });
}

describe("BlockedUsersScreen", () => {
  it("shows blocked usernames without exposing user ids", async () => {
    render(<BlockedUsersScreen api={blockedClient()} onBack={jest.fn()} />);

    expect(await screen.findByRole("button", { name: "Unblock ninja26" }, { timeout: 10_000 })).toBeTruthy();
    expect(screen.getByText("ninja26")).toBeTruthy();
    expect(screen.queryByText(first.blockId)).toBeNull();
    expect(screen.getByText("Blocked users")).toBeTruthy();
  }, 15_000);

  it("confirms unblock, sends an idempotency key, and removes the row", async () => {
    const writes: Request[] = [];
    render(<BlockedUsersScreen api={blockedClient({ onUnblock: (request) => writes.push(request) })} onBack={jest.fn()} idempotencyKeyFactory={() => "33333333-3333-4333-8333-333333333333"} />);

    fireEvent.press(await screen.findByRole("button", { name: "Unblock ninja26" }));
    expect(screen.getByText("Show reviews by ninja26 again?")).toBeTruthy();
    fireEvent.press(screen.getByRole("button", { name: "Yes, unblock" }));

    expect(await screen.findByText("User unblocked. Their reviews are visible again.")).toBeTruthy();
    expect(screen.queryByText("ninja26")).toBeNull();
    expect(writes[0]?.headers.get("Idempotency-Key")).toBe("33333333-3333-4333-8333-333333333333");
  });

  it("loads another page without replacing existing blocked users", async () => {
    render(<BlockedUsersScreen api={blockedClient({ pages: [[first], [second]] })} onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Load more blocked users" }));
    expect(await screen.findByText("omar_k")).toBeTruthy();
    expect(screen.getByText("ninja26")).toBeTruthy();
  });

  it("keeps the user visible when unblock fails", async () => {
    render(<BlockedUsersScreen api={blockedClient({ failUnblock: true })} onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Unblock ninja26" }));
    fireEvent.press(screen.getByRole("button", { name: "Yes, unblock" }));

    await waitFor(() => expect(screen.getByText("That block is no longer available. Refresh and try again.")).toBeTruthy());
    expect(screen.getByText("ninja26")).toBeTruthy();
  });
});
