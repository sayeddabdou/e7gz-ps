import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, expect, it } from "vitest";
import { createAdminApiClient } from "../../api";
import { ReportsScreen } from "./ReportsScreen";

afterEach(cleanup);
it("displays the API percentage verbatim, including a zero-denominator state", async () => {
  const api = createAdminApiClient({ apiBaseUrl: "http://api" }, undefined, async () => new Response(JSON.stringify({ data: {
    from: "2026-11-01", to: "2026-11-30", terminalBookings: 9, completed: 2, noShow: 1, reasoned: 6, unreasoned: 0,
    operationallyCausedRate: { numerator: 1, denominator: 3, percent: "33.37" },
    causes: [{ cause: "CUSTOMER", count: 0, share: { numerator: 0, denominator: 0, percent: null } }], reasons: [],
  }, meta: {} }), { headers: { "Content-Type": "application/json" } }));
  render(<ReportsScreen api={api} />);
  fireEvent.change(screen.getByLabelText("From"), { target: { value: "2026-11-01" } });
  fireEvent.change(screen.getByLabelText("To"), { target: { value: "2026-11-30" } });
  fireEvent.click(screen.getByRole("button", { name: "Run report" }));
  expect((await screen.findByText("Operationally caused rate: 33.37%")).textContent).toContain("33.37%");
  expect(screen.getByText("Not available")).toBeTruthy();
});
