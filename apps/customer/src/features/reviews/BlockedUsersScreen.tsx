import { useCallback, useEffect, useRef, useState } from "react";
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, Text, View } from "react-native";
import type { components } from "@e7gz/api-client";
import { nativeTokens } from "@e7gz/tokens/native";
import { errorCodeOf, type ApiClient } from "../../api";
import { en as t } from "../../i18n/en";

type BlockedUser = components["schemas"]["CustomerBlockedUser"];
type Attempt = { blockId: string; key: string };

const errorMessages: Record<string, string> = {
  VALIDATION_FAILED: t.blockedUsers.errors.validation,
  UNAUTHENTICATED: t.blockedUsers.errors.unauthenticated,
  FORBIDDEN: t.blockedUsers.errors.forbidden,
  NOT_FOUND: t.blockedUsers.errors.notFound,
  RATE_LIMITED: t.blockedUsers.errors.rateLimited,
};

export function BlockedUsersScreen({ api, onBack, idempotencyKeyFactory = createIdempotencyKey }: { api: ApiClient; onBack(): void; idempotencyKeyFactory?: () => string }) {
  const [items, setItems] = useState<BlockedUser[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [error, setError] = useState<string>();
  const [success, setSuccess] = useState<string>();
  const [confirming, setConfirming] = useState<BlockedUser>();
  const [busy, setBusy] = useState(false);
  const cursorRef = useRef<string | null>(null);
  const requestVersion = useRef(0);
  const attempt = useRef<Attempt | undefined>(undefined);

  const load = useCallback(async (append = false) => {
    const version = ++requestVersion.current;
    if (append) setLoadingMore(true);
    else { setLoading(true); setError(undefined); }
    try {
      const result = await api.GET("/api/v1/customer/blocked-users", {
        params: { query: { limit: 20, ...(append && cursorRef.current ? { cursor: cursorRef.current } : {}) } },
      });
      if (version !== requestVersion.current) return;
      if (!result.data) {
        setError(errorMessage(errorCodeOf(result.error)));
        return;
      }
      setItems((current) => append ? dedupe([...current, ...result.data.data.items]) : result.data.data.items);
      cursorRef.current = result.data.data.nextCursor;
      setNextCursor(result.data.data.nextCursor);
    } catch {
      if (version === requestVersion.current) setError(t.blockedUsers.errors.unexpected);
    } finally {
      if (version === requestVersion.current) { setLoading(false); setLoadingMore(false); }
    }
  }, [api]);

  useEffect(() => { void Promise.resolve().then(() => load()); }, [load]);

  const unblock = async () => {
    if (!confirming || busy) return;
    setBusy(true);
    setError(undefined);
    setSuccess(undefined);
    const current = attempt.current?.blockId === confirming.blockId
      ? attempt.current
      : { blockId: confirming.blockId, key: idempotencyKeyFactory() };
    attempt.current = current;
    try {
      const result = await api.POST("/api/v1/customer/blocked-users/{blockId}/unblock", {
        params: { path: { blockId: confirming.blockId }, header: { "Idempotency-Key": current.key } },
      });
      if (!result.response.ok) {
        if (result.response.status >= 400 && result.response.status < 500) attempt.current = undefined;
        setError(errorMessage(errorCodeOf(result.error)));
        return;
      }
      attempt.current = undefined;
      setItems((existing) => existing.filter((item) => item.blockId !== confirming.blockId));
      setConfirming(undefined);
      setSuccess(t.blockedUsers.success);
    } catch {
      setError(t.blockedUsers.errors.unexpected);
    } finally {
      setBusy(false);
    }
  };

  if (loading && !items.length) return <View accessibilityRole="progressbar" style={styles.center}><ActivityIndicator /><Text>{t.blockedUsers.loading}</Text></View>;

  return (
    <ScrollView contentContainerStyle={styles.page}>
      <Pressable accessibilityRole="button" onPress={onBack} style={styles.secondaryButton}><Text style={styles.link}>{t.blockedUsers.back}</Text></Pressable>
      <Text accessibilityRole="header" style={styles.title}>{t.blockedUsers.title}</Text>
      {success ? <Notice kind="success" text={success} /> : null}
      {error ? <View><Notice kind="error" text={error} /><Pressable accessibilityRole="button" onPress={() => void load()} style={styles.secondaryButton}><Text style={styles.link}>{t.blockedUsers.retry}</Text></Pressable></View> : null}
      {!items.length ? <View style={styles.empty}><Text style={styles.cardTitle}>{t.blockedUsers.empty}</Text><Text style={styles.muted}>{t.blockedUsers.emptyBody}</Text></View> : null}
      {items.map((item) => (
        <View key={item.blockId} style={styles.card}>
          <Text style={styles.cardTitle}>{item.username}</Text>
          <Pressable accessibilityLabel={t.blockedUsers.unblock(item.username)} accessibilityRole="button" onPress={() => { setConfirming(item); setError(undefined); setSuccess(undefined); }} style={styles.secondaryButton}><Text style={styles.link}>{t.blockedUsers.unblock(item.username)}</Text></Pressable>
          {confirming?.blockId === item.blockId ? (
            <View style={styles.confirmation}>
              <Text style={styles.body}>{t.blockedUsers.confirm(item.username)}</Text>
              <Pressable accessibilityRole="button" disabled={busy} onPress={() => void unblock()} style={styles.primaryButton}><Text style={styles.inverse}>{t.blockedUsers.confirmAction}</Text></Pressable>
              <Pressable accessibilityRole="button" disabled={busy} onPress={() => setConfirming(undefined)} style={styles.secondaryButton}><Text style={styles.link}>{t.blockedUsers.cancel}</Text></Pressable>
            </View>
          ) : null}
        </View>
      ))}
      {nextCursor ? <Pressable accessibilityRole="button" disabled={loadingMore} onPress={() => void load(true)} style={styles.secondaryButton}><Text style={styles.link}>{loadingMore ? t.blockedUsers.loading : t.blockedUsers.loadMore}</Text></Pressable> : null}
    </ScrollView>
  );
}

function Notice({ kind, text }: { kind: "error" | "success"; text: string }) {
  return <View accessibilityRole={kind === "error" ? "alert" : undefined} style={[styles.notice, kind === "error" ? styles.errorNotice : styles.successNotice]}><Text style={kind === "error" ? styles.danger : styles.body}>{text}</Text></View>;
}
function errorMessage(code: string | undefined) { return (code && errorMessages[code]) ?? t.blockedUsers.errors.unexpected; }
function dedupe(items: BlockedUser[]) { return [...new Map(items.map((item) => [item.blockId, item])).values()]; }
function createIdempotencyKey(): string {
  if (typeof globalThis.crypto?.randomUUID === "function") return globalThis.crypto.randomUUID();
  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (character) => {
    const value = Math.floor(Math.random() * 16);
    return (character === "x" ? value : (value & 0x3) | 0x8).toString(16);
  });
}

const styles = StyleSheet.create({
  page: { gap: nativeTokens.spacing["3xl"], padding: nativeTokens.spacing["4xl"], paddingBottom: nativeTokens.spacing["8xl"] },
  center: { alignItems: "center", flex: 1, gap: nativeTokens.spacing.lg, justifyContent: "center", padding: nativeTokens.spacing["4xl"] },
  title: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.displaySmall, fontWeight: nativeTokens.typography.fontWeight.extrabold },
  card: { backgroundColor: nativeTokens.color.surface.raised, borderColor: nativeTokens.color.border.customer, borderRadius: nativeTokens.radius["4xl"], borderWidth: nativeTokens.spacing.hairline, gap: nativeTokens.spacing.xl, padding: nativeTokens.spacing["3xl"] },
  empty: { alignItems: "center", borderColor: nativeTokens.color.border.subtle, borderRadius: nativeTokens.radius["4xl"], borderStyle: "dashed", borderWidth: nativeTokens.spacing.hairline, gap: nativeTokens.spacing.sm, padding: nativeTokens.spacing["5xl"] },
  cardTitle: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.bodyLarge, fontWeight: nativeTokens.typography.fontWeight.bold },
  body: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.body },
  muted: { color: nativeTokens.color.text.muted, fontSize: nativeTokens.typography.fontSize.body },
  confirmation: { backgroundColor: nativeTokens.color.surface.info, borderRadius: nativeTokens.radius["2xl"], gap: nativeTokens.spacing.xl, padding: nativeTokens.spacing["2xl"] },
  primaryButton: { alignItems: "center", backgroundColor: nativeTokens.color.brand.primary, borderRadius: nativeTokens.radius["2xl"], justifyContent: "center", minHeight: 48 },
  secondaryButton: { alignItems: "center", backgroundColor: nativeTokens.color.surface.raised, borderColor: nativeTokens.color.border.customer, borderRadius: nativeTokens.radius["2xl"], borderWidth: nativeTokens.spacing.hairline, justifyContent: "center", minHeight: 46, paddingHorizontal: nativeTokens.spacing["2xl"] },
  link: { color: nativeTokens.color.brand.primary, fontWeight: nativeTokens.typography.fontWeight.bold },
  danger: { color: nativeTokens.color.feedback.danger, fontWeight: nativeTokens.typography.fontWeight.semibold },
  inverse: { color: nativeTokens.color.text.inverse, fontWeight: nativeTokens.typography.fontWeight.bold },
  notice: { borderRadius: nativeTokens.radius["2xl"], padding: nativeTokens.spacing["2xl"] },
  errorNotice: { backgroundColor: nativeTokens.color.feedback.dangerSurface },
  successNotice: { backgroundColor: nativeTokens.color.feedback.successSurface },
});
