import contract from "../../../../../packages/api-client/openapi.json";
import { reviewErrorMessage, reviewStatusText } from "./reviewText";

describe("review text", () => {
  it("maps every ReviewStatus from the API contract", () => {
    const schema = contract.components.schemas.ReviewStatus as { enum: string[] };

    expect(Object.keys(reviewStatusText).sort()).toEqual([...schema.enum].sort());
    for (const status of schema.enum) {
      expect(reviewStatusText[status as keyof typeof reviewStatusText]).not.toBe(status);
    }
  });

  it.each([
    ["REVIEW_REPORT_ALREADY_OPEN", "This review is already under review."],
    ["REVIEW_ALREADY_EXISTS", "You already have a review for this venue."],
    ["REVIEW_COOLDOWN_ACTIVE", "You cannot review this venue yet after a previous review was removed."],
    ["ACCOUNT_DELETED", "This account is no longer available."],
  ] as const)("maps %s without exposing the raw code", (code, expected) => {
    expect(reviewErrorMessage(code)).toBe(expected);
  });

  it("uses a safe fallback for an unexpected response", () => {
    expect(reviewErrorMessage(undefined)).toBe("Something went wrong. Try again.");
    expect(reviewErrorMessage("FUTURE_CODE")).toBe("Something went wrong. Try again.");
  });
});
