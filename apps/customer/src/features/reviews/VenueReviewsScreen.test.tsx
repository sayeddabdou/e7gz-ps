import { fireEvent, render, screen, waitFor } from "@testing-library/react-native";
import { createCustomerApiClient } from "../../api";
import { VenueReviewsScreen } from "./VenueReviewsScreen";

const config = { apiBaseUrl: "http://127.0.0.1:4010" };
const meta = { correlationId: "c-1", serverTime: "2026-11-29T10:00:00Z" };
const mine = {
  reviewId: "11111111-1111-4111-8111-111111111111",
  venueId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  rating: 4,
  comment: "My current review",
  status: "ACTIVE",
  createdAt: "2026-11-20T10:00:00Z",
  updatedAt: "2026-11-20T10:00:00Z",
};
const publicReview = {
  reviewId: "22222222-2222-4222-8222-222222222222",
  username: "ninja26",
  rating: 5,
  comment: "Great controllers",
  mine: false,
  createdAt: "2026-11-21T10:00:00Z",
  updatedAt: "2026-11-21T10:00:00Z",
};
const ownPublicReview = { ...publicReview, reviewId: mine.reviewId, username: "abdallah", comment: mine.comment, mine: true };

const ok = (data: unknown, status = 200) => new Response(JSON.stringify({ data, meta }), { status, headers: { "Content-Type": "application/json" } });
const failure = (code: string, status: number) => new Response(JSON.stringify({ error: { code }, meta }), { status, headers: { "Content-Type": "application/json" } });

function reviewClient({
  myReview = mine,
  pages = [[publicReview, ownPublicReview]],
  onWrite,
  failReportOnce = false,
  reportError,
  phoneVerified = true,
  failCreateOnceWith500 = false,
}: {
  myReview?: typeof mine | null;
  pages?: Array<Array<typeof publicReview>>;
  onWrite?: (request: Request, body?: unknown) => void;
  failReportOnce?: boolean;
  reportError?: string;
  phoneVerified?: boolean;
  failCreateOnceWith500?: boolean;
} = {}) {
  let listCalls = 0;
  let reportCalls = 0;
  let createCalls = 0;
  return createCustomerApiClient(config, async (request: Request) => {
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname.endsWith("/profile")) {
      return ok({ phoneVerified });
    }
    if (request.method === "GET" && url.pathname.endsWith("/review")) {
      return myReview ? ok(myReview) : failure("NOT_FOUND", 404);
    }
    if (request.method === "GET" && url.pathname.endsWith("/reviews")) {
      const page = pages[Math.min(listCalls, pages.length - 1)] ?? [];
      const cursor = listCalls + 1 < pages.length ? `page-${listCalls + 1}` : null;
      listCalls += 1;
      return ok({ items: page, nextCursor: cursor });
    }

    const body = request.method === "POST" || request.method === "PATCH" ? await request.json().catch(() => undefined) : undefined;
    onWrite?.(request, body);
    if (url.pathname.endsWith("/report")) {
      reportCalls += 1;
      if (failReportOnce && reportCalls === 1) throw new TypeError("network unavailable");
      if (reportError) return failure(reportError, 409);
      return ok({ reviewId: publicReview.reviewId, reportId: "33333333-3333-4333-8333-333333333333", createdAt: meta.serverTime }, 201);
    }
    if (url.pathname.endsWith("/block-author")) return ok({ blockId: "44444444-4444-4444-8444-444444444444", username: publicReview.username, blockedAt: meta.serverTime });
    if (request.method === "DELETE") return new Response(null, { status: 204 });
    if (request.method === "POST" && url.pathname.endsWith("/review")) {
      createCalls += 1;
      if (failCreateOnceWith500 && createCalls === 1) return failure("UNEXPECTED", 500);
      return ok({ ...mine, ...(body as object) }, 201);
    }
    if (request.method === "PATCH") return ok({ ...mine, ...(body as object), updatedAt: meta.serverTime });
    return failure("NOT_FOUND", 404);
  });
}

describe("VenueReviewsScreen", () => {
  it("shows public usernames and own review actions without exposing report or block on the own review", async () => {
    render(<VenueReviewsScreen api={reviewClient()} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    expect(await screen.findByText("Great controllers", {}, { timeout: 10_000 })).toBeTruthy();
    expect(screen.getByText("ninja26")).toBeTruthy();
    expect(screen.getByText("My current review")).toBeTruthy();
    expect(screen.getByText("Published")).toBeTruthy();
    expect(screen.getAllByText("Report")).toHaveLength(1);
    expect(screen.getAllByText("Block this user")).toHaveLength(1);
    expect(screen.queryByText(/full name/iu)).toBeNull();
  }, 15_000);

  it("creates a review with the selected rating, comment, and an idempotency key", async () => {
    const writes: Array<{ request: Request; body?: unknown }> = [];
    render(<VenueReviewsScreen api={reviewClient({ myReview: null, pages: [[]], onWrite: (request, body) => writes.push({ request, body }) })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} idempotencyKeyFactory={() => "55555555-5555-4555-8555-555555555555"} />);

    fireEvent.press(await screen.findByRole("button", { name: "4 stars" }));
    fireEvent.changeText(screen.getByLabelText("Comment"), "Clean rooms");
    fireEvent.press(screen.getByRole("button", { name: "Submit review" }));

    await waitFor(() => expect(writes).toHaveLength(1));
    expect(writes[0]?.body).toEqual({ rating: 4, comment: "Clean rooms" });
    expect(writes[0]?.request.headers.get("Idempotency-Key")).toBe("55555555-5555-4555-8555-555555555555");
    expect(await screen.findByText("Your review was submitted.")).toBeTruthy();
  });

  it("requires an explicit rating and a trimmed nonblank comment", async () => {
    const writes: unknown[] = [];
    render(<VenueReviewsScreen api={reviewClient({ myReview: null, pages: [[]], onWrite: (_request, body) => writes.push(body) })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Submit review" }));
    expect(screen.getByText("Choose a rating before submitting your review.")).toBeTruthy();
    expect(writes).toHaveLength(0);

    fireEvent.press(screen.getByRole("button", { name: "4 stars" }));
    fireEvent.changeText(screen.getByLabelText("Comment"), "   ");
    fireEvent.press(screen.getByRole("button", { name: "Submit review" }));
    expect(screen.getByText("Write a short comment before submitting your review.")).toBeTruthy();
    expect(writes).toHaveLength(0);

    fireEvent.changeText(screen.getByLabelText("Comment"), "  Clean rooms  ");
    fireEvent.press(screen.getByRole("button", { name: "Submit review" }));
    await waitFor(() => expect(writes).toContainEqual({ rating: 4, comment: "Clean rooms" }));
  });

  it("shows phone verification guidance instead of the write form for an unverified customer", async () => {
    const onOpenProfile = jest.fn();
    render(<VenueReviewsScreen api={reviewClient({ myReview: null, pages: [[]], phoneVerified: false })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} onOpenProfile={onOpenProfile} />);

    expect(await screen.findByText("Verify your phone before writing a review.")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Submit review" })).toBeNull();
    fireEvent.press(screen.getByRole("button", { name: "Go to Profile" }));
    expect(onOpenProfile).toHaveBeenCalledTimes(1);
  });

  it("edits and confirms deletion of the current review", async () => {
    const writes: Array<{ method: string; body?: unknown }> = [];
    render(<VenueReviewsScreen api={reviewClient({ onWrite: (request, body) => writes.push({ method: request.method, body }) })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Edit" }));
    fireEvent.changeText(screen.getByLabelText("Comment"), "Updated comment");
    fireEvent.press(screen.getByRole("button", { name: "Save review" }));
    await waitFor(() => expect(writes.some((write) => write.method === "PATCH" && (write.body as { comment?: string }).comment === "Updated comment")).toBe(true));

    fireEvent.press(screen.getByRole("button", { name: "Delete review" }));
    expect(screen.getByText(/Delete your review\?/u)).toBeTruthy();
    fireEvent.press(screen.getByRole("button", { name: "Yes, delete review" }));
    await waitFor(() => expect(writes.some((write) => write.method === "DELETE")).toBe(true));
    expect(await screen.findByText("Your review was deleted.")).toBeTruthy();
  });

  it("requires a report reason and keeps the review visible after success", async () => {
    const writes: unknown[] = [];
    render(<VenueReviewsScreen api={reviewClient({ onWrite: (_request, body) => writes.push(body) })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Report" }));
    fireEvent.press(screen.getByRole("button", { name: "Submit report" }));
    expect(screen.getByText("Enter a reason before submitting the report.")).toBeTruthy();
    expect(writes).toHaveLength(0);

    fireEvent.changeText(screen.getByLabelText("Reason"), "Abusive language");
    fireEvent.changeText(screen.getByLabelText("Details (optional)"), "Insults staff by name");
    fireEvent.press(screen.getByRole("button", { name: "Submit report" }));

    expect(await screen.findByText("Report submitted. The review stays visible while Platform Admin reviews it.")).toBeTruthy();
    expect(screen.getByText("Great controllers")).toBeTruthy();
    expect(writes).toContainEqual({ reason: "Abusive language", details: "Insults staff by name" });
  });

  it("clears an unfinished report when it is cancelled and reopened", async () => {
    render(<VenueReviewsScreen api={reviewClient()} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Report" }));
    fireEvent.changeText(screen.getByLabelText("Reason"), "Draft reason");
    fireEvent.changeText(screen.getByLabelText("Details (optional)"), "Draft details");
    fireEvent.press(screen.getByRole("button", { name: "Cancel" }));
    fireEvent.press(screen.getByRole("button", { name: "Report" }));

    expect(screen.getByLabelText("Reason").props.value).toBe("");
    expect(screen.getByLabelText("Details (optional)").props.value).toBe("");
  });

  it("keeps an edit draft when blocking another reviewer refreshes the list", async () => {
    render(<VenueReviewsScreen api={reviewClient({ pages: [[publicReview], []] })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Edit" }));
    fireEvent.changeText(screen.getByLabelText("Comment"), "Unsaved edit draft");
    fireEvent.press(screen.getByRole("button", { name: "Block this user" }));
    fireEvent.press(screen.getByRole("button", { name: "Yes, block this user" }));

    expect(await screen.findByText("User blocked. Their reviews are now hidden from you.")).toBeTruthy();
    expect(screen.getByLabelText("Comment").props.value).toBe("Unsaved edit draft");
  });

  it("confirms a block and refreshes the list so the blocked author's review disappears", async () => {
    render(<VenueReviewsScreen api={reviewClient({ pages: [[publicReview], []] })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Block this user" }));
    expect(screen.getByText("You will no longer see reviews by ninja26. They will not be notified.")).toBeTruthy();
    fireEvent.press(screen.getByRole("button", { name: "Yes, block this user" }));

    expect(await screen.findByText("User blocked. Their reviews are now hidden from you.")).toBeTruthy();
    await waitFor(() => expect(screen.queryByText("Great controllers")).toBeNull());
  });

  it("loads the next page without replacing the reviews already shown", async () => {
    const second = { ...publicReview, reviewId: "66666666-6666-4666-8666-666666666666", username: "second_player", comment: "Second page" };
    render(<VenueReviewsScreen api={reviewClient({ pages: [[publicReview], [second]] })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Load more reviews" }));
    expect(await screen.findByText("Second page")).toBeTruthy();
    expect(screen.getByText("Great controllers")).toBeTruthy();
  });

  it("reuses the same report key when retrying after an ambiguous network failure", async () => {
    const keys: Array<string | null> = [];
    render(<VenueReviewsScreen api={reviewClient({ failReportOnce: true, onWrite: (request) => keys.push(request.headers.get("Idempotency-Key")) })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} idempotencyKeyFactory={() => "77777777-7777-4777-8777-777777777777"} />);

    fireEvent.press(await screen.findByRole("button", { name: "Report" }));
    fireEvent.changeText(screen.getByLabelText("Reason"), "Spam");
    fireEvent.press(screen.getByRole("button", { name: "Submit report" }));
    expect(await screen.findByText("Something went wrong. Try again.")).toBeTruthy();
    fireEvent.press(screen.getByRole("button", { name: "Submit report" }));

    expect(await screen.findByText("Report submitted. The review stays visible while Platform Admin reviews it.")).toBeTruthy();
    expect(keys).toEqual(["77777777-7777-4777-8777-777777777777", "77777777-7777-4777-8777-777777777777"]);
  });

  it("reuses the create key after an unexpected server response", async () => {
    const keys: Array<string | null> = [];
    render(<VenueReviewsScreen api={reviewClient({ myReview: null, pages: [[]], failCreateOnceWith500: true, onWrite: (request) => keys.push(request.headers.get("Idempotency-Key")) })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} idempotencyKeyFactory={() => "88888888-8888-4888-8888-888888888888"} />);

    fireEvent.press(await screen.findByRole("button", { name: "4 stars" }));
    fireEvent.changeText(screen.getByLabelText("Comment"), "Clean rooms");
    fireEvent.press(screen.getByRole("button", { name: "Submit review" }));
    expect(await screen.findByText("Something went wrong. Try again.")).toBeTruthy();
    fireEvent.press(screen.getByRole("button", { name: "Submit review" }));

    expect(await screen.findByText("Your review was submitted.")).toBeTruthy();
    expect(keys).toEqual(["88888888-8888-4888-8888-888888888888", "88888888-8888-4888-8888-888888888888"]);
  });

  it("closes the report form when that review already has an open report", async () => {
    render(<VenueReviewsScreen api={reviewClient({ reportError: "REVIEW_REPORT_ALREADY_OPEN" })} venueId={mine.venueId} venueName="Abdallah Gaming Lounge" onBack={jest.fn()} />);

    fireEvent.press(await screen.findByRole("button", { name: "Report" }));
    fireEvent.changeText(screen.getByLabelText("Reason"), "Spam");
    fireEvent.press(screen.getByRole("button", { name: "Submit report" }));

    expect(await screen.findByText("This review is already under review.")).toBeTruthy();
    expect(screen.queryByLabelText("Reason")).toBeNull();
    expect(screen.getByText("Great controllers")).toBeTruthy();
  });
});
