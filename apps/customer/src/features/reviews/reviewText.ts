import type { components } from "@e7gz/api-client";
import { en } from "../../i18n/en";

type ReviewStatus = components["schemas"]["ReviewStatus"];

export const reviewStatusText: Record<ReviewStatus, string> = {
  PENDING_MODERATION: en.reviews.statuses.PENDING_MODERATION,
  ACTIVE: en.reviews.statuses.ACTIVE,
  HIDDEN: en.reviews.statuses.HIDDEN,
  REMOVED: en.reviews.statuses.REMOVED,
};

const errorMessages: Record<string, string> = {
  VALIDATION_FAILED: en.reviews.errors.validation,
  UNAUTHENTICATED: en.reviews.errors.unauthenticated,
  FORBIDDEN: en.reviews.errors.forbidden,
  NOT_FOUND: en.reviews.errors.notFound,
  RATE_LIMITED: en.reviews.errors.rateLimited,
  PHONE_VERIFICATION_REQUIRED: en.reviews.errors.phoneVerificationRequired,
  REVIEW_REPORT_ALREADY_OPEN: en.reviews.errors.reportAlreadyOpen,
  REVIEW_ALREADY_EXISTS: en.reviews.errors.reviewAlreadyExists,
  REVIEW_COOLDOWN_ACTIVE: en.reviews.errors.reviewCooldownActive,
  ACCOUNT_DELETED: en.reviews.errors.accountDeleted,
};

export function reviewErrorMessage(code: string | undefined): string {
  return (code && errorMessages[code]) ?? en.reviews.errors.unexpected;
}
