import { useCallback, useEffect, useRef, useState } from "react";
import type { components } from "@e7gz/api-client";
import type { ApiClient } from "../../api";
import { apiErrorOf } from "../../api";
import { StoredText } from "../../components";
import { formatDateTime, formatMoney } from "../../formatters";
import { useMessages } from "../../i18n";
import { createIdempotencyKey } from "../operations";
import { tournamentStyles as s } from "./styles";
import { tournamentErrorMessage, tournamentParticipantStatusText, tournamentStatusText, tournamentTerminalReasonText } from "./tournamentText";

type Detail = components["schemas"]["VenueTournamentDetail"];
type Dialog = { action: "cancel" | "terminate"; status: Detail["status"] };

export function TournamentDetailScreen({ api, tournamentId, tournamentChangeVersion, onBack }: { api: ApiClient; tournamentId: string; tournamentChangeVersion: number; onBack: () => void }) {
  const messages = useMessages(); const t = messages.tournaments; const locale = messages.locale;
  const [detail, setDetail] = useState<Detail>(); const [loading, setLoading] = useState(true); const [error, setError] = useState<string>();
  const [dialog, setDialog] = useState<Dialog>(); const [pin, setPin] = useState(""); const [reason, setReason] = useState("");
  const [actionError, setActionError] = useState<string>(); const [pending, setPending] = useState(false);
  const requestVersion = useRef(0); const retryKey = useRef<{ signature: string; key: string } | undefined>(undefined); const fingerprintSalt = useRef(createIdempotencyKey());
  const dialogRef = useRef<Dialog | undefined>(undefined);

  const closeDialog = useCallback(() => {
    dialogRef.current = undefined; setDialog(undefined); setPin(""); setReason(""); setActionError(undefined);
  }, []);

  const openDialog = (action: Dialog["action"], status: Detail["status"]) => {
    const next = { action, status }; dialogRef.current = next; setDialog(next); setPin(""); setReason(""); setActionError(undefined);
  };

  const load = useCallback(async () => {
    const version = ++requestVersion.current; setLoading(true);
    try {
      const result = await api.GET("/api/v1/venue/tournaments/{tournamentId}", { params: { path: { tournamentId } } });
      if (version !== requestVersion.current) return;
      if (!result.data) { const code = apiErrorOf(result.error).code; setError(tournamentErrorMessage(code, messages)); if (code === "NOT_FOUND") setDetail(undefined); return; }
      if (dialogRef.current && dialogRef.current.status !== result.data.data.status) closeDialog();
      setDetail(result.data.data); setError(undefined);
    } catch { if (version === requestVersion.current) setError(t.errors.network); }
    finally { if (version === requestVersion.current) setLoading(false); }
  }, [api, closeDialog, messages, t, tournamentId]);
  useEffect(() => { const timeout = window.setTimeout(() => { void load(); }, 0); return () => { window.clearTimeout(timeout); requestVersion.current += 1; }; }, [load, tournamentChangeVersion]);

  const act = async () => {
    if (!detail || !dialog || pending) return;
    const protectedCancel = dialog.action === "cancel" && dialog.status === "CONFIRMED";
    if ((protectedCancel || dialog.action === "terminate") && !/^\d{4}$/u.test(pin)) { setActionError(t.errors.OWNER_PASSWORD_REQUIRED); return; }
    if (dialog.action === "terminate" && !reason.trim()) { setActionError(t.form.required); return; }
    const currentPin = pin; const currentReason = reason.trim();
    const body = dialog.action === "terminate" ? { ownerPassword: currentPin, reason: currentReason } : protectedCancel ? { ownerPassword: currentPin } : {};
    setPending(true); setActionError(undefined);
    let requestStarted = false;
    try {
      if (currentPin && !crypto.subtle) { setActionError(t.errors.unexpected); return; }
      const digest = currentPin ? await crypto.subtle.digest("SHA-256", new TextEncoder().encode(`${fingerprintSalt.current}:${currentPin}`)) : new ArrayBuffer(0);
      const pinFingerprint = Array.from(new Uint8Array(digest)).map((value) => value.toString(16).padStart(2, "0")).join("");
      const signature = `${dialog.action}:${currentReason}:${pinFingerprint}`; const key = retryKey.current?.signature === signature ? retryKey.current.key : createIdempotencyKey(); retryKey.current = { signature, key };
      requestStarted = true;
      const result = await (dialog.action === "terminate"
        ? api.POST("/api/v1/venue/tournaments/{tournamentId}/operational-termination", { body: body as { ownerPassword: string; reason: string }, params: { header: { "Idempotency-Key": key }, path: { tournamentId } } })
        : api.POST("/api/v1/venue/tournaments/{tournamentId}/cancel", { body, params: { header: { "Idempotency-Key": key }, path: { tournamentId } } }));
      if (!result.data) { const code = apiErrorOf(result.error).code; setActionError(tournamentErrorMessage(code, messages)); if (code === "NOT_FOUND") onBack(); else if (code === "OPERATIONAL_STATE_CHANGED" || code === "DEADLINE_PASSED") await load(); return; }
      closeDialog(); await load();
    } catch {
      setActionError(requestStarted ? t.errors.network : t.errors.unexpected);
    } finally {
      setPin(""); setReason(""); setPending(false);
    }
  };

  if (loading && !detail) return <p role="status">{t.loadingDetail}</p>;
  if (!detail) return <section style={s.page}><button style={s.secondary} type="button" onClick={onBack}>{t.back}</button><p role="alert" style={s.error}>{error}</p><button style={s.secondary} type="button" onClick={() => void load()}>{t.retry}</button></section>;
  const canCancel = detail.status === "WAITING_FOR_PLAYERS" || detail.status === "CONFIRMED";
  return <section style={s.page}><header style={s.header}><div><h2 style={s.title}>{t.title}</h2><strong>{tournamentStatusText(detail.status, messages)}</strong></div><button style={s.secondary} type="button" onClick={onBack}>{t.back}</button></header>
    {error ? <p role="alert" style={s.error}>{error}</p> : null}<article style={s.card}><div style={s.grid}><span>{t.fields.creator}: {detail.creatorUsername ? <StoredText>{detail.creatorUsername}</StoredText> : t.hostTypes.VENUE}</span><span>{t.fields.activity}: {t.activities[detail.activity]}</span><span>{t.fields.schedule}: {formatDateTime(detail.startAt, locale)} – {formatDateTime(detail.endAt, locale)}</span><span>{t.fields.resources}: {detail.rooms.map((room, index) => <span key={room.resourceId}><StoredText>{room.name}</StoredText>{index < detail.rooms.length - 1 ? ", " : ""}</span>)}</span><span>{t.fields.visibility}: {t.visibility[detail.visibility]}</span><span>{t.fields.occupiedCapacity}: {detail.capacityOccupiedCount}/{detail.capacity}</span><span>{t.fields.venueCost}: {formatMoney(detail.venueCost, locale)}</span><span>{t.fields.entryFee}: {formatMoney(detail.entryFee, locale)}</span><span>{t.fields.prize}: {formatMoney(detail.prize, locale)}</span>{detail.inviteCode ? <span>{t.fields.inviteCode}: {detail.inviteCode}</span> : null}</div>
      {detail.terminalReason ? <strong>{tournamentTerminalReasonText(detail.terminalReason, messages)}</strong> : null}<p style={s.notice}>{t.detail.moneyNotice}</p></article>
    <section style={s.card}><h3>{t.fields.participants}</h3>{detail.participants.length ? <ul style={s.list}>{detail.participants.map((participant) => <li key={participant.userId}><StoredText>{participant.username}</StoredText> — {tournamentParticipantStatusText(participant.status, messages)}</li>)}</ul> : <p>{t.detail.noParticipants}</p>}</section>
    <div style={s.actions}>{canCancel ? <button style={s.secondary} type="button" onClick={() => openDialog("cancel", detail.status)}>{t.detail.cancel}</button> : null}{detail.status === "ACTIVE" ? <button style={s.secondary} type="button" onClick={() => openDialog("terminate", detail.status)}>{t.detail.terminate}</button> : null}</div>
    {dialog ? <section aria-label={dialog.action === "terminate" ? t.detail.terminate : t.detail.cancel} style={s.card}><p>{dialog.action === "terminate" ? t.detail.terminateConfirm : t.detail.cancelConfirm}</p>{(dialog.status === "CONFIRMED" || dialog.action === "terminate") ? <label style={s.field}><span>{t.fields.ownerPin}</span><input autoComplete="off" inputMode="numeric" maxLength={4} style={s.input} type="password" value={pin} onChange={(event) => setPin(event.target.value.replace(/\D/gu, "").slice(0, 4))} /></label> : null}{dialog.action === "terminate" ? <><label style={s.field}><span>{t.fields.terminationReason}</span><textarea maxLength={500} style={s.input} value={reason} onChange={(event) => setReason(event.target.value)} /></label><small>{t.detail.reasonCount(reason.length)}</small></> : null}{actionError ? <p role="alert" style={s.error}>{actionError}</p> : null}<div style={s.actions}><button disabled={pending} style={s.button} type="button" onClick={() => void act()}>{dialog.action === "terminate" ? t.detail.confirmTerminate : t.detail.confirmCancel}</button><button disabled={pending} style={s.secondary} type="button" onClick={closeDialog}>{t.detail.keep}</button></div></section> : null}
  </section>;
}
