import { useCallback, useEffect, useRef, useState } from "react";
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, Text, View } from "react-native";
import type { components } from "@e7gz/api-client";
import { nativeTokens } from "@e7gz/tokens/native";
import { errorCodeOf, type ApiClient } from "../../api";
import { en as t } from "../../i18n/en";
import { formatMoney } from "../discovery/format";

type AccountDeletion = components["schemas"]["CustomerAccountDeletion"];

const errorMessages: Record<string, string> = {
  VALIDATION_FAILED: t.accountDeletion.errors.validation,
  UNAUTHENTICATED: t.accountDeletion.errors.unauthenticated,
  FORBIDDEN: t.accountDeletion.errors.forbidden,
  ACCOUNT_DELETED: t.accountDeletion.errors.accountDeleted,
  RATE_LIMITED: t.accountDeletion.errors.rateLimited,
};

export function AccountDeletionScreen({ api, onBack, idempotencyKeyFactory = createIdempotencyKey }: { api: ApiClient; onBack(): void; idempotencyKeyFactory?: () => string }) {
  const [details, setDetails] = useState<AccountDeletion>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string>();
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const requestVersion = useRef(0);
  const attemptKey = useRef<string | undefined>(undefined);

  const load = useCallback(async () => {
    const version = ++requestVersion.current;
    setLoading(true);
    setError(undefined);
    try {
      const result = await api.GET("/api/v1/customer/account/deletion-request");
      if (version !== requestVersion.current) return;
      if (result.data) setDetails(result.data.data);
      else setError(errorMessage(errorCodeOf(result.error)));
    } catch {
      if (version === requestVersion.current) setError(t.accountDeletion.errors.unexpected);
    } finally {
      if (version === requestVersion.current) setLoading(false);
    }
  }, [api]);

  useEffect(() => { void Promise.resolve().then(() => load()); }, [load]);

  const requestDeletion = async () => {
    if (busy) return;
    setBusy(true);
    setError(undefined);
    const key = attemptKey.current ?? idempotencyKeyFactory();
    attemptKey.current = key;
    try {
      const result = await api.POST("/api/v1/customer/account/deletion-request", { params: { header: { "Idempotency-Key": key } } });
      if (!result.data) {
        if (result.response.status >= 400 && result.response.status < 500) attemptKey.current = undefined;
        setError(errorMessage(errorCodeOf(result.error)));
        return;
      }
      attemptKey.current = undefined;
      setDetails(result.data.data);
      setConfirming(false);
    } catch {
      setError(t.accountDeletion.errors.unexpected);
    } finally {
      setBusy(false);
    }
  };

  if (loading && !details) return <View accessibilityRole="progressbar" style={styles.center}><ActivityIndicator /><Text>{t.accountDeletion.loading}</Text></View>;

  return (
    <ScrollView contentContainerStyle={styles.page}>
      <Pressable accessibilityRole="button" onPress={onBack} style={styles.secondaryButton}><Text style={styles.link}>{t.accountDeletion.back}</Text></Pressable>
      <Text accessibilityRole="header" style={styles.title}>{t.accountDeletion.title}</Text>
      {error ? <View><Notice kind="error" text={error} /><Pressable accessibilityRole="button" onPress={() => void load()} style={styles.secondaryButton}><Text style={styles.link}>{t.accountDeletion.retry}</Text></Pressable></View> : null}
      {details ? (
        <>
          <View style={styles.balanceCard}>
            <Balance label={t.accountDeletion.walletLabel} value={formatMoney(details.walletBalance) ?? ""} />
            <Balance label={t.accountDeletion.pointsLabel} value={t.accountDeletion.points(new Intl.NumberFormat("en-EG").format(details.pointsBalance))} />
          </View>
          <Notice kind="warning" text={t.accountDeletion.lossWarning} />
          <Notice kind="info" text={t.accountDeletion.retainedHistory} />
          {details.pendingRequest ? (
            <View style={styles.card}>
              <Text style={styles.cardTitle}>{t.accountDeletion.pendingTitle}</Text>
              <Text style={styles.body}>{t.accountDeletion.pendingBody}</Text>
              <Text style={styles.muted}>{t.accountDeletion.requestedAt(formatDate(details.pendingRequest.requestedAt))}</Text>
            </View>
          ) : (
            <View style={styles.card}>
              <Pressable accessibilityRole="button" onPress={() => { setConfirming(true); setError(undefined); }} style={styles.dangerButton}><Text style={styles.inverse}>{t.accountDeletion.request}</Text></Pressable>
              {confirming ? (
                <View style={styles.confirmation}>
                  <Text style={styles.cardTitle}>{t.accountDeletion.confirmTitle}</Text>
                  <Text style={styles.body}>{t.accountDeletion.confirmBody}</Text>
                  <Pressable accessibilityRole="button" disabled={busy} onPress={() => void requestDeletion()} style={styles.dangerButton}><Text style={styles.inverse}>{t.accountDeletion.confirmAction}</Text></Pressable>
                  <Pressable accessibilityRole="button" disabled={busy} onPress={() => setConfirming(false)} style={styles.secondaryButton}><Text style={styles.link}>{t.accountDeletion.cancel}</Text></Pressable>
                </View>
              ) : null}
            </View>
          )}
        </>
      ) : null}
    </ScrollView>
  );
}

function Balance({ label, value }: { label: string; value: string }) {
  return <View style={styles.balance}><Text style={styles.muted}>{label}</Text><Text style={styles.balanceValue}>{value}</Text></View>;
}
function Notice({ kind, text }: { kind: "error" | "warning" | "info"; text: string }) {
  return <View accessibilityRole={kind === "error" ? "alert" : undefined} style={[styles.notice, kind === "error" ? styles.errorNotice : kind === "warning" ? styles.warningNotice : styles.infoNotice]}><Text style={kind === "error" ? styles.danger : styles.body}>{text}</Text></View>;
}
function errorMessage(code: string | undefined) { return (code && errorMessages[code]) ?? t.accountDeletion.errors.unexpected; }
function formatDate(value: string) { return new Intl.DateTimeFormat("en-EG", { dateStyle: "medium", timeStyle: "short", timeZone: "Africa/Cairo" }).format(new Date(value)); }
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
  balanceCard: { backgroundColor: nativeTokens.color.surface.info, borderRadius: nativeTokens.radius["4xl"], gap: nativeTokens.spacing["2xl"], padding: nativeTokens.spacing["3xl"] },
  balance: { gap: nativeTokens.spacing.xs },
  balanceValue: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.title, fontWeight: nativeTokens.typography.fontWeight.extrabold },
  cardTitle: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.bodyLarge, fontWeight: nativeTokens.typography.fontWeight.bold },
  body: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.body },
  muted: { color: nativeTokens.color.text.muted, fontSize: nativeTokens.typography.fontSize.body },
  confirmation: { backgroundColor: nativeTokens.color.surface.info, borderRadius: nativeTokens.radius["2xl"], gap: nativeTokens.spacing.xl, padding: nativeTokens.spacing["2xl"] },
  dangerButton: { alignItems: "center", backgroundColor: nativeTokens.color.feedback.danger, borderRadius: nativeTokens.radius["2xl"], justifyContent: "center", minHeight: 48 },
  secondaryButton: { alignItems: "center", backgroundColor: nativeTokens.color.surface.raised, borderColor: nativeTokens.color.border.customer, borderRadius: nativeTokens.radius["2xl"], borderWidth: nativeTokens.spacing.hairline, justifyContent: "center", minHeight: 46, paddingHorizontal: nativeTokens.spacing["2xl"] },
  link: { color: nativeTokens.color.brand.primary, fontWeight: nativeTokens.typography.fontWeight.bold },
  danger: { color: nativeTokens.color.feedback.danger, fontWeight: nativeTokens.typography.fontWeight.semibold },
  inverse: { color: nativeTokens.color.text.inverse, fontWeight: nativeTokens.typography.fontWeight.bold },
  notice: { borderRadius: nativeTokens.radius["2xl"], padding: nativeTokens.spacing["2xl"] },
  errorNotice: { backgroundColor: nativeTokens.color.feedback.dangerSurface },
  warningNotice: { backgroundColor: nativeTokens.color.feedback.warningSurface },
  infoNotice: { backgroundColor: nativeTokens.color.surface.info },
});
