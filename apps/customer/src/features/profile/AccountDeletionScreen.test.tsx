import { fireEvent, render, screen, waitFor } from "@testing-library/react-native";
import { createCustomerApiClient } from "../../api";
import { AccountDeletionScreen } from "./AccountDeletionScreen";

const config = { apiBaseUrl: "http://127.0.0.1:4010" };
const meta = { correlationId: "c-1", serverTime: "2026-11-29T10:00:00Z" };
const deletion = { pendingRequest: null, pointsBalance: 1200, walletBalance: { amount: "42.50", currency: "EGP" } } as const;
const pending = { deletionRequestId: "11111111-1111-4111-8111-111111111111", requestedAt: "2026-11-29T09:00:00Z" };
const ok = (data: unknown) => new Response(JSON.stringify({ data, meta }), { status: 200, headers: { "Content-Type": "application/json" } });

function deletionClient({ initial = deletion, failPostOnce = false, onPost }: { initial?: typeof deletion | { pendingRequest: typeof pending; pointsBalance: number; walletBalance: { amount: string; currency: "EGP" } }; failPostOnce?: boolean; onPost?: (request: Request) => void } = {}) {
  let posts = 0;
  return createCustomerApiClient(config, async (request: Request) => {
    if (request.method === "GET") return ok(initial);
    posts += 1;
    onPost?.(request);
    if (failPostOnce && posts === 1) throw new TypeError("network unavailable");
    return ok({ ...deletion, pendingRequest: pending });
  });
}

describe("AccountDeletionScreen", () => {
  it("shows the wallet and points that deletion will permanently lose", async () => {
    render(<AccountDeletionScreen api={deletionClient()} onBack={jest.fn()} />);

    expect(await screen.findByRole("button", { name: "Request account deletion" }, { timeout: 10_000 })).toBeTruthy();
    expect(screen.getByText("42.50 EGP")).toBeTruthy();
    expect(screen.getByText("1,200 points")).toBeTruthy();
    expect(screen.getByText("Your wallet balance and points will be permanently lost when deletion is completed. They are not paid out, moved, or claimable later.")).toBeTruthy();
    expect(screen.getByText("Booking, financial, and audit history may be retained where required.")).toBeTruthy();
  }, 15_000);

  it("requires confirmation and explains that this is a request, not immediate deletion", async () => {
    const writes: Request[] = [];
    render(<AccountDeletionScreen api={deletionClient({ onPost: (request) => writes.push(request) })} onBack={jest.fn()} idempotencyKeyFactory={() => "22222222-2222-4222-8222-222222222222"} />);

    fireEvent.press(await screen.findByRole("button", { name: "Request account deletion" }));
    expect(screen.getByText("This sends a deletion request. Your account stays active until Platform Admin completes it.")).toBeTruthy();
    fireEvent.press(screen.getByRole("button", { name: "Yes, request deletion" }));

    expect(await screen.findByText("Deletion request received")).toBeTruthy();
    expect(screen.getByText("Your request is pending Platform Admin review. Your account has not been deleted yet.")).toBeTruthy();
    expect(writes[0]?.headers.get("Idempotency-Key")).toBe("22222222-2222-4222-8222-222222222222");
  });

  it("shows an existing open request without an undo or second request action", async () => {
    render(<AccountDeletionScreen api={deletionClient({ initial: { ...deletion, pendingRequest: pending } })} onBack={jest.fn()} />);

    expect(await screen.findByText("Deletion request received")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Request account deletion" })).toBeNull();
    expect(screen.queryByText(/undo/iu)).toBeNull();
    expect(screen.queryByText(/cancel request/iu)).toBeNull();
  });

  it("reuses the request key after an ambiguous network failure", async () => {
    const keys: Array<string | null> = [];
    render(<AccountDeletionScreen api={deletionClient({ failPostOnce: true, onPost: (request) => keys.push(request.headers.get("Idempotency-Key")) })} onBack={jest.fn()} idempotencyKeyFactory={() => "33333333-3333-4333-8333-333333333333"} />);

    fireEvent.press(await screen.findByRole("button", { name: "Request account deletion" }));
    fireEvent.press(screen.getByRole("button", { name: "Yes, request deletion" }));
    expect(await screen.findByText("Something went wrong. Try again.")).toBeTruthy();
    fireEvent.press(screen.getByRole("button", { name: "Yes, request deletion" }));

    await waitFor(() => expect(screen.getByText("Deletion request received")).toBeTruthy());
    expect(keys).toEqual(["33333333-3333-4333-8333-333333333333", "33333333-3333-4333-8333-333333333333"]);
  });
});
