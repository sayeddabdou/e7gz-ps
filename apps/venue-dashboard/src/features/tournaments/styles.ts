import type { CSSProperties } from "react";
import { webTokens } from "@e7gz/tokens/web";

export const tournamentStyles = {
  page: { display: "grid", gap: webTokens.spacing["3xl"] },
  header: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: webTokens.spacing.xl, justifyContent: "space-between" },
  title: { fontSize: webTokens.typography.fontSize.displaySmall, marginBlock: 0 },
  tabs: { display: "flex", flexWrap: "wrap", gap: webTokens.spacing.md },
  button: { backgroundColor: webTokens.color.brand.venue, border: 0, borderRadius: webTokens.radius.lg, color: webTokens.color.text.inverse, cursor: "pointer", font: "inherit", fontWeight: webTokens.typography.fontWeight.bold, paddingBlock: webTokens.spacing.md, paddingInline: webTokens.spacing.xl },
  secondary: { backgroundColor: webTokens.color.surface.raised, border: `${webTokens.spacing.hairline}px solid ${webTokens.color.border.venue}`, borderRadius: webTokens.radius.lg, color: webTokens.color.text.venue, cursor: "pointer", font: "inherit", paddingBlock: webTokens.spacing.md, paddingInline: webTokens.spacing.xl },
  selected: { backgroundColor: webTokens.color.surface.selected, color: webTokens.color.brand.venue },
  card: { backgroundColor: webTokens.color.surface.raised, border: `${webTokens.spacing.hairline}px solid ${webTokens.color.border.subtle}`, borderRadius: webTokens.radius.xl, display: "grid", gap: webTokens.spacing.md, padding: webTokens.spacing["3xl"] },
  list: { display: "grid", gap: webTokens.spacing.xl, listStyle: "none", marginBlock: 0, paddingInlineStart: 0 },
  actions: { display: "flex", flexWrap: "wrap", gap: webTokens.spacing.md },
  notice: { backgroundColor: webTokens.color.surface.venueSubtle, borderRadius: webTokens.radius.lg, padding: webTokens.spacing.xl },
  error: { color: webTokens.color.feedback.danger },
  field: { display: "grid", gap: webTokens.spacing.sm },
  input: { backgroundColor: webTokens.color.surface.raised, border: `${webTokens.spacing.hairline}px solid ${webTokens.color.border.venue}`, borderRadius: webTokens.radius.lg, color: webTokens.color.text.venue, font: "inherit", padding: webTokens.spacing.lg },
  grid: { display: "grid", gap: webTokens.spacing.xl, gridTemplateColumns: "repeat(auto-fit, minmax(14rem, 1fr))" },
} satisfies Record<string, CSSProperties>;
