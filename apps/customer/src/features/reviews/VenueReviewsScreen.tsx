import { useCallback, useEffect, useRef, useState } from "react";
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
import type { components } from "@e7gz/api-client";
import { nativeTokens } from "@e7gz/tokens/native";
import { errorCodeOf, type ApiClient } from "../../api";
import { en as t } from "../../i18n/en";
import { reviewErrorMessage, reviewStatusText } from "./reviewText";

type MyReview = components["schemas"]["CustomerMyReview"];
type VenueReview = components["schemas"]["CustomerVenueReview"];

type Attempt = { fingerprint: string; key: string };

export function VenueReviewsScreen({
  api,
  venueId,
  venueName,
  onBack,
  onOpenProfile,
  idempotencyKeyFactory = createIdempotencyKey,
}: {
  api: ApiClient;
  venueId: string;
  venueName: string;
  onBack(): void;
  onOpenProfile?(): void;
  idempotencyKeyFactory?: () => string;
}) {
  const [items, setItems] = useState<VenueReview[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [myReview, setMyReview] = useState<MyReview | null>();
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [loadError, setLoadError] = useState<string>();
  const [actionError, setActionError] = useState<string>();
  const [success, setSuccess] = useState<string>();
  const [editing, setEditing] = useState(false);
  const [rating, setRating] = useState<number>();
  const [comment, setComment] = useState("");
  const [phoneVerified, setPhoneVerified] = useState<boolean>();
  const [reporting, setReporting] = useState<VenueReview>();
  const [reportReason, setReportReason] = useState("");
  const [reportDetails, setReportDetails] = useState("");
  const [blocking, setBlocking] = useState<VenueReview>();
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [busy, setBusy] = useState(false);
  const requestVersion = useRef(0);
  const nextCursorRef = useRef<string | null>(null);
  const attempts = useRef<Record<string, Attempt | undefined>>({});
  const editingRef = useRef(false);

  const attemptKey = useCallback((action: string, fingerprint: string) => {
    const current = attempts.current[action];
    if (current?.fingerprint === fingerprint) return current.key;
    const key = idempotencyKeyFactory();
    attempts.current[action] = { fingerprint, key };
    return key;
  }, [idempotencyKeyFactory]);

  const clearAttempt = (action: string) => { attempts.current[action] = undefined; };

  const load = useCallback(async (append = false) => {
    const version = ++requestVersion.current;
    if (append) setLoadingMore(true);
    else {
      setLoading(true);
      setLoadError(undefined);
    }
    try {
      const listPromise = api.GET("/api/v1/customer/venues/{venueId}/reviews", {
        params: { path: { venueId }, query: { limit: 20, ...(append && nextCursorRef.current ? { cursor: nextCursorRef.current } : {}) } },
      });
      const ownPromise = append ? undefined : api.GET("/api/v1/customer/venues/{venueId}/review", { params: { path: { venueId } } });
      const profilePromise = append ? undefined : api.GET("/api/v1/customer/profile");
      const [listResult, ownResult, profileResult] = await Promise.all([listPromise, ownPromise, profilePromise]);
      if (version !== requestVersion.current) return;
      if (!listResult.data) {
        setLoadError(reviewErrorMessage(errorCodeOf(listResult.error)));
        return;
      }
      setItems((current) => append
        ? dedupeReviews([...current, ...listResult.data.data.items])
        : listResult.data.data.items);
      nextCursorRef.current = listResult.data.data.nextCursor;
      setNextCursor(listResult.data.data.nextCursor);
      if (ownResult) {
        if (ownResult.data) {
          setMyReview(ownResult.data.data);
          if (!editingRef.current) {
            setRating(ownResult.data.data.rating);
            setComment(ownResult.data.data.comment);
          }
        } else if (errorCodeOf(ownResult.error) === "NOT_FOUND") {
          setMyReview(null);
        } else {
          setLoadError(reviewErrorMessage(errorCodeOf(ownResult.error)));
        }
      }
      if (profileResult?.data) setPhoneVerified(profileResult.data.data.phoneVerified);
    } catch {
      if (version === requestVersion.current) setLoadError(t.reviews.errors.unexpected);
    } finally {
      if (version === requestVersion.current) {
        setLoading(false);
        setLoadingMore(false);
      }
    }
  }, [api, venueId]);

  useEffect(() => { void Promise.resolve().then(() => load()); }, [load]);

  const run = async (action: () => Promise<void>) => {
    if (busy) return;
    setBusy(true);
    setActionError(undefined);
    setSuccess(undefined);
    try {
      await action();
    } finally {
      setBusy(false);
    }
  };

  const saveReview = () => {
    if (!rating) {
      setActionError(t.reviews.errors.ratingRequired);
      return;
    }
    const trimmedComment = comment.trim();
    if (!trimmedComment) {
      setActionError(t.reviews.errors.commentRequired);
      return;
    }
    void run(async () => {
    const body = { rating, comment: trimmedComment };
    const action = myReview ? "edit" : "create";
    const key = attemptKey(action, JSON.stringify(body));
    try {
      const result = myReview
        ? await api.PATCH("/api/v1/customer/venues/{venueId}/review", { body, params: { path: { venueId }, header: { "Idempotency-Key": key } } })
        : await api.POST("/api/v1/customer/venues/{venueId}/review", { body, params: { path: { venueId }, header: { "Idempotency-Key": key } } });
      if (!result.data) {
        if (isDefinitiveRejection(result.response.status)) clearAttempt(action);
        setActionError(reviewErrorMessage(errorCodeOf(result.error)));
        return;
      }
      clearAttempt(action);
      setMyReview(result.data.data);
      setItems((current) => current.map((item) => item.mine ? { ...item, rating: result.data.data.rating, comment: result.data.data.comment, updatedAt: result.data.data.updatedAt } : item));
      editingRef.current = false;
      setEditing(false);
      setSuccess(myReview ? t.reviews.updated : t.reviews.submitted);
    } catch {
      setActionError(t.reviews.errors.unexpected);
    }
    });
  };

  const deleteReview = () => run(async () => {
    const action = "delete";
    const key = attemptKey(action, venueId);
    try {
      const result = await api.DELETE("/api/v1/customer/venues/{venueId}/review", { params: { path: { venueId }, header: { "Idempotency-Key": key } } });
      if (!result.response.ok) {
        if (isDefinitiveRejection(result.response.status)) clearAttempt(action);
        setActionError(reviewErrorMessage(errorCodeOf(result.error)));
        return;
      }
      clearAttempt(action);
      setMyReview(null);
      setItems((current) => current.filter((item) => !item.mine));
      setConfirmDelete(false);
      setRating(undefined);
      setComment("");
      setSuccess(t.reviews.deleted);
    } catch {
      setActionError(t.reviews.errors.unexpected);
    }
  });

  const submitReport = () => {
    if (!reporting) return;
    if (!reportReason.trim()) {
      setActionError(t.reviews.errors.reasonRequired);
      return;
    }
    void run(async () => {
      const body = { reason: reportReason.trim(), details: reportDetails.trim() || null };
      const action = `report:${reporting.reviewId}`;
      const key = attemptKey(action, JSON.stringify(body));
      try {
        const result = await api.POST("/api/v1/customer/reviews/{reviewId}/report", {
          body,
          params: { path: { reviewId: reporting.reviewId }, header: { "Idempotency-Key": key } },
        });
        if (!result.data) {
          if (isDefinitiveRejection(result.response.status)) clearAttempt(action);
          const code = errorCodeOf(result.error);
          setActionError(reviewErrorMessage(code));
          if (code === "REVIEW_REPORT_ALREADY_OPEN") {
            setReporting(undefined);
            setReportReason("");
            setReportDetails("");
          }
          return;
        }
        clearAttempt(action);
        setReporting(undefined);
        setReportReason("");
        setReportDetails("");
        setSuccess(t.reviews.reportSuccess);
      } catch {
        setActionError(t.reviews.errors.unexpected);
      }
    });
  };

  const blockAuthor = () => {
    if (!blocking) return;
    void run(async () => {
      const action = `block:${blocking.reviewId}`;
      const key = attemptKey(action, blocking.reviewId);
      try {
        const result = await api.POST("/api/v1/customer/reviews/{reviewId}/block-author", {
          params: { path: { reviewId: blocking.reviewId }, header: { "Idempotency-Key": key } },
        });
        if (!result.data) {
          if (isDefinitiveRejection(result.response.status)) clearAttempt(action);
          setActionError(reviewErrorMessage(errorCodeOf(result.error)));
          return;
        }
        clearAttempt(action);
        setBlocking(undefined);
        setSuccess(t.reviews.blocked);
        await load();
      } catch {
        setActionError(t.reviews.errors.unexpected);
      }
    });
  };

  if (loading && myReview === undefined && !items.length) {
    return <View accessibilityRole="progressbar" style={styles.center}><ActivityIndicator /><Text>{t.reviews.loading}</Text></View>;
  }

  const publicItems = items.filter((item) => !item.mine);
  return (
    <ScrollView contentContainerStyle={styles.page} keyboardShouldPersistTaps="handled">
      <Pressable accessibilityRole="button" onPress={onBack} style={styles.secondaryButton}><Text style={styles.link}>{t.reviews.back}</Text></Pressable>
      <Text accessibilityRole="header" style={styles.title}>{t.reviews.title}</Text>
      <Text style={styles.subtitle}>{venueName}</Text>
      {success ? <Notice kind="success" text={success} /> : null}
      {actionError ? <Notice kind="error" text={actionError} /> : null}
      {loadError ? <View><Notice kind="error" text={loadError} /><Pressable accessibilityRole="button" onPress={() => void load()} style={styles.secondaryButton}><Text style={styles.link}>{t.reviews.retry}</Text></Pressable></View> : null}

      <Text style={styles.sectionTitle}>{t.reviews.yourReview}</Text>
      {myReview && !editing ? (
        <View style={styles.card}>
          <View style={styles.row}><Text style={styles.stars}>{stars(myReview.rating)}</Text><Text style={styles.status}>{reviewStatusText[myReview.status]}</Text></View>
          <Text style={styles.body}>{myReview.comment}</Text>
          <View style={styles.actions}>
            <Pressable accessibilityRole="button" onPress={() => { if (phoneVerified === false) setActionError(t.reviews.errors.phoneVerificationRequired); else { editingRef.current = true; setEditing(true); } }} style={styles.smallButton}><Text style={styles.link}>{t.reviews.edit}</Text></Pressable>
            <Pressable accessibilityRole="button" onPress={() => setConfirmDelete(true)} style={styles.smallButton}><Text style={styles.danger}>{t.reviews.delete}</Text></Pressable>
          </View>
          {confirmDelete ? (
            <View style={styles.confirmation}>
              <Text style={styles.body}>{t.reviews.deleteConfirm}</Text>
              <Pressable accessibilityRole="button" disabled={busy} onPress={() => void deleteReview()} style={styles.dangerButton}><Text style={styles.inverse}>{t.reviews.confirmDelete}</Text></Pressable>
              <Pressable accessibilityRole="button" disabled={busy} onPress={() => setConfirmDelete(false)} style={styles.secondaryButton}><Text style={styles.link}>{t.reviews.cancel}</Text></Pressable>
            </View>
          ) : null}
        </View>
      ) : phoneVerified === false ? (
        <View style={styles.card}>
          <Notice kind="error" text={t.reviews.errors.phoneVerificationRequired} />
          {onOpenProfile ? <Pressable accessibilityRole="button" onPress={onOpenProfile} style={styles.secondaryButton}><Text style={styles.link}>{t.reviews.goToProfile}</Text></Pressable> : null}
        </View>
      ) : (
        <ReviewForm rating={rating} comment={comment} editing={editing} busy={busy} onRating={(value) => { setRating(value); setActionError(undefined); }} onComment={(value) => { setComment(value); setActionError(undefined); }} onSubmit={saveReview} onCancel={editing ? () => { editingRef.current = false; setEditing(false); setRating(myReview?.rating); setComment(myReview?.comment ?? ""); } : undefined} />
      )}

      <Text style={styles.sectionTitle}>{t.reviews.title}</Text>
      {!publicItems.length && !nextCursor ? <View style={styles.empty}><Text style={styles.cardTitle}>{t.reviews.empty}</Text><Text style={styles.subtitle}>{t.reviews.emptyBody}</Text></View> : null}
      {publicItems.map((review) => (
        <View key={review.reviewId} style={styles.card}>
          <View style={styles.row}><Text style={styles.cardTitle}>{review.username}</Text><Text style={styles.stars}>{stars(review.rating)}</Text></View>
          <Text style={styles.body}>{review.comment}</Text>
          <View style={styles.actions}>
            <Pressable accessibilityRole="button" onPress={() => { setActionError(undefined); setReportReason(""); setReportDetails(""); setReporting(review); setBlocking(undefined); }} style={styles.smallButton}><Text style={styles.link}>{t.reviews.report}</Text></Pressable>
            <Pressable accessibilityRole="button" onPress={() => { setActionError(undefined); setBlocking(review); setReporting(undefined); }} style={styles.smallButton}><Text style={styles.danger}>{t.reviews.block}</Text></Pressable>
          </View>
          {reporting?.reviewId === review.reviewId ? (
            <View style={styles.confirmation}>
              <Text style={styles.cardTitle}>{t.reviews.reportTitle}</Text>
              <LabeledInput label={t.reviews.reportReason} value={reportReason} onChangeText={(value) => { setReportReason(value); setActionError(undefined); }} maxLength={500} />
              <LabeledInput label={t.reviews.reportDetails} value={reportDetails} onChangeText={setReportDetails} maxLength={2000} multiline />
              <Pressable accessibilityRole="button" disabled={busy} onPress={submitReport} style={styles.primaryButton}><Text style={styles.inverse}>{t.reviews.reportSubmit}</Text></Pressable>
              <Pressable accessibilityRole="button" disabled={busy} onPress={() => { setReporting(undefined); setReportReason(""); setReportDetails(""); }} style={styles.secondaryButton}><Text style={styles.link}>{t.reviews.cancel}</Text></Pressable>
            </View>
          ) : null}
          {blocking?.reviewId === review.reviewId ? (
            <View style={styles.confirmation}>
              <Text style={styles.cardTitle}>{t.reviews.blockTitle}</Text>
              <Text style={styles.body}>{t.reviews.blockConfirm(review.username)}</Text>
              <Pressable accessibilityRole="button" disabled={busy} onPress={blockAuthor} style={styles.dangerButton}><Text style={styles.inverse}>{t.reviews.blockSubmit}</Text></Pressable>
              <Pressable accessibilityRole="button" disabled={busy} onPress={() => setBlocking(undefined)} style={styles.secondaryButton}><Text style={styles.link}>{t.reviews.cancel}</Text></Pressable>
            </View>
          ) : null}
        </View>
      ))}
      {nextCursor ? <Pressable accessibilityRole="button" disabled={loadingMore} onPress={() => void load(true)} style={styles.secondaryButton}><Text style={styles.link}>{loadingMore ? t.reviews.loading : t.reviews.loadMore}</Text></Pressable> : null}
    </ScrollView>
  );
}

function ReviewForm({ rating, comment, editing, busy, onRating, onComment, onSubmit, onCancel }: { rating: number | undefined; comment: string; editing: boolean; busy: boolean; onRating(value: number): void; onComment(value: string): void; onSubmit(): void; onCancel?: (() => void) | undefined }) {
  return (
    <View style={styles.card}>
      <Text style={styles.cardTitle}>{editing ? t.reviews.editReview : t.reviews.writeReview}</Text>
      <Text style={styles.label}>{t.reviews.rating}</Text>
      <View style={styles.ratingOptions}>{[1, 2, 3, 4, 5].map((value) => <Pressable key={value} accessibilityLabel={t.reviews.ratingOption(value)} accessibilityRole="button" accessibilityState={{ selected: rating === value }} onPress={() => onRating(value)} style={[styles.ratingButton, rating === value && styles.ratingSelected]}><Text style={rating === value ? styles.inverse : styles.link}>{value}</Text></Pressable>)}</View>
      <LabeledInput label={t.reviews.comment} value={comment} onChangeText={onComment} maxLength={2000} multiline />
      <Pressable accessibilityRole="button" disabled={busy} onPress={onSubmit} style={styles.primaryButton}><Text style={styles.inverse}>{editing ? t.reviews.saveEdit : t.reviews.save}</Text></Pressable>
      {onCancel ? <Pressable accessibilityRole="button" disabled={busy} onPress={onCancel} style={styles.secondaryButton}><Text style={styles.link}>{t.reviews.cancel}</Text></Pressable> : null}
    </View>
  );
}

function LabeledInput({ label, ...props }: { label: string } & React.ComponentProps<typeof TextInput>) {
  return <View style={styles.field}><Text style={styles.label}>{label}</Text><TextInput accessibilityLabel={label} placeholderTextColor={nativeTokens.color.text.subtle} style={[styles.input, props.multiline && styles.textarea]} {...props} /></View>;
}

function Notice({ kind, text }: { kind: "error" | "success"; text: string }) {
  return <View accessibilityRole={kind === "error" ? "alert" : undefined} style={[styles.notice, kind === "error" ? styles.errorNotice : styles.successNotice]}><Text style={kind === "error" ? styles.danger : styles.body}>{text}</Text></View>;
}

function stars(rating: number) { return `${"★".repeat(rating)}${"☆".repeat(Math.max(0, 5 - rating))}`; }
function dedupeReviews(items: VenueReview[]) { return [...new Map(items.map((item) => [item.reviewId, item])).values()]; }
function isDefinitiveRejection(status: number) { return status >= 400 && status < 500; }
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
  subtitle: { color: nativeTokens.color.text.muted, fontSize: nativeTokens.typography.fontSize.body },
  sectionTitle: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.titleSmall, fontWeight: nativeTokens.typography.fontWeight.bold },
  card: { backgroundColor: nativeTokens.color.surface.raised, borderColor: nativeTokens.color.border.customer, borderRadius: nativeTokens.radius["4xl"], borderWidth: nativeTokens.spacing.hairline, gap: nativeTokens.spacing.xl, padding: nativeTokens.spacing["3xl"] },
  empty: { alignItems: "center", borderColor: nativeTokens.color.border.subtle, borderRadius: nativeTokens.radius["4xl"], borderStyle: "dashed", borderWidth: nativeTokens.spacing.hairline, gap: nativeTokens.spacing.sm, padding: nativeTokens.spacing["5xl"] },
  row: { alignItems: "center", flexDirection: "row", justifyContent: "space-between" },
  actions: { flexDirection: "row", flexWrap: "wrap", gap: nativeTokens.spacing.lg },
  cardTitle: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.bodyLarge, fontWeight: nativeTokens.typography.fontWeight.bold },
  body: { color: nativeTokens.color.text.customer, fontSize: nativeTokens.typography.fontSize.body },
  stars: { color: nativeTokens.color.feedback.warning, fontSize: nativeTokens.typography.fontSize.titleSmall },
  status: { color: nativeTokens.color.text.muted, fontSize: nativeTokens.typography.fontSize.label },
  field: { gap: nativeTokens.spacing.sm },
  label: { color: nativeTokens.color.text.muted, fontSize: nativeTokens.typography.fontSize.label, fontWeight: nativeTokens.typography.fontWeight.semibold },
  input: { backgroundColor: nativeTokens.color.surface.canvas, borderColor: nativeTokens.color.border.customer, borderRadius: nativeTokens.radius["2xl"], borderWidth: nativeTokens.spacing.hairline, color: nativeTokens.color.text.customer, minHeight: 50, paddingHorizontal: nativeTokens.spacing["3xl"], paddingVertical: nativeTokens.spacing.xl },
  textarea: { minHeight: 96, textAlignVertical: "top" },
  ratingOptions: { flexDirection: "row", gap: nativeTokens.spacing.md },
  ratingButton: { alignItems: "center", borderColor: nativeTokens.color.border.customer, borderRadius: nativeTokens.radius.xl, borderWidth: nativeTokens.spacing.hairline, height: 44, justifyContent: "center", width: 44 },
  ratingSelected: { backgroundColor: nativeTokens.color.brand.primary },
  confirmation: { backgroundColor: nativeTokens.color.surface.info, borderRadius: nativeTokens.radius["2xl"], gap: nativeTokens.spacing.xl, padding: nativeTokens.spacing["2xl"] },
  primaryButton: { alignItems: "center", backgroundColor: nativeTokens.color.brand.primary, borderRadius: nativeTokens.radius["2xl"], justifyContent: "center", minHeight: 48 },
  dangerButton: { alignItems: "center", backgroundColor: nativeTokens.color.feedback.danger, borderRadius: nativeTokens.radius["2xl"], justifyContent: "center", minHeight: 48 },
  secondaryButton: { alignItems: "center", backgroundColor: nativeTokens.color.surface.raised, borderColor: nativeTokens.color.border.customer, borderRadius: nativeTokens.radius["2xl"], borderWidth: nativeTokens.spacing.hairline, justifyContent: "center", minHeight: 46, paddingHorizontal: nativeTokens.spacing["2xl"] },
  smallButton: { borderColor: nativeTokens.color.border.customer, borderRadius: nativeTokens.radius.xl, borderWidth: nativeTokens.spacing.hairline, paddingHorizontal: nativeTokens.spacing["2xl"], paddingVertical: nativeTokens.spacing.lg },
  link: { color: nativeTokens.color.brand.primary, fontWeight: nativeTokens.typography.fontWeight.bold },
  danger: { color: nativeTokens.color.feedback.danger, fontWeight: nativeTokens.typography.fontWeight.semibold },
  inverse: { color: nativeTokens.color.text.inverse, fontWeight: nativeTokens.typography.fontWeight.bold },
  notice: { borderRadius: nativeTokens.radius["2xl"], padding: nativeTokens.spacing["2xl"] },
  errorNotice: { backgroundColor: nativeTokens.color.feedback.dangerSurface },
  successNotice: { backgroundColor: nativeTokens.color.feedback.successSurface },
});
