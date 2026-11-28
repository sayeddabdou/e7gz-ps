import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { components } from "@e7gz/api-client";
import type { ApiClient } from "../../api";
import { apiErrorOf } from "../../api";
import { formatCountdown, formatDateTime, formatMoney } from "../../formatters";
import { useMessages } from "../../i18n";
import { StoredText } from "../../components";
import { createIdempotencyKey } from "../operations";
import { tournamentStyles as s } from "./styles";
import { tournamentErrorMessage, tournamentStatusText, tournamentTerminalReasonText } from "./tournamentText";
import { approvalSecondsRemaining, clockOffsetFrom } from "./tournamentTime";

type Listing = components["schemas"]["VenueTournamentListing"];
type CurrentStatus = "WAITING_FOR_PLAYERS" | "CONFIRMED" | "ACTIVE";
type Tab = "requests" | "current" | "ended";

export function TournamentsScreen({ api, tournamentChangeVersion, soundState, enableSound, syncTournamentRequests, onCreate, onOpenTournament }: {
  api: ApiClient;
  tournamentChangeVersion: number;
  soundState?: "disabled" | "enabled" | "unsupported";
  enableSound?: () => void;
  syncTournamentRequests?: (ids: Iterable<string>, announceNew: boolean) => void;
  onCreate: () => void;
  onOpenTournament: (id: string) => void;
}) {
  const messages = useMessages();
  const t = messages.tournaments;
  const locale = messages.locale;
  const [tab, setTab] = useState<Tab>("requests");
  const [currentStatus, setCurrentStatus] = useState<CurrentStatus>("WAITING_FOR_PLAYERS");
  const [items, setItems] = useState<Listing[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [error, setError] = useState<string>();
  const [actionError, setActionError] = useState<string>();
  const [pendingAction, setPendingAction] = useState<string>();
  const [clockOffsetMs, setClockOffsetMs] = useState(0);
  const [now, setNow] = useState(() => Date.now());
  const requestVersion = useRef(0);
  const retryKey = useRef<{ signature: string; key: string } | undefined>(undefined);
  const pendingRef = useRef(false);

  const query = useMemo(() => tab === "requests"
    ? { status: "PENDING_VENUE_APPROVAL" as const, limit: 50 }
    : tab === "ended" ? { ended: true, limit: 50 }
      : { status: currentStatus, limit: 50 }, [currentStatus, tab]);

  const load = useCallback(async (cursor?: string) => {
    const version = ++requestVersion.current;
    if (cursor) setLoadingMore(true); else setLoading(true);
    try {
      const result = await api.GET("/api/v1/venue/tournaments", { params: { query: { ...query, ...(cursor ? { cursor } : {}) } } });
      if (version !== requestVersion.current) return;
      if (!result.data) {
        setError(tournamentErrorMessage(apiErrorOf(result.error).code, messages));
        return;
      }
      setClockOffsetMs(clockOffsetFrom(result.data.meta.serverTime, Date.now()));
      setItems((previous) => cursor ? [...previous, ...result.data!.data.items] : result.data!.data.items);
      if (query.status === "PENDING_VENUE_APPROVAL") syncTournamentRequests?.(result.data.data.items.map((item) => item.tournamentId), !cursor);
      setNextCursor(result.data.data.nextCursor);
      setError(undefined);
    } catch {
      if (version === requestVersion.current) setError(t.errors.network);
    } finally {
      if (version === requestVersion.current) { setLoading(false); setLoadingMore(false); }
    }
  }, [api, messages, query, syncTournamentRequests, t]);

  useEffect(() => { const timeout = window.setTimeout(() => { void load(); }, 0); return () => { window.clearTimeout(timeout); requestVersion.current += 1; }; }, [load, tournamentChangeVersion]);
  useEffect(() => { const timer = window.setInterval(() => setNow(Date.now()), 1_000); return () => window.clearInterval(timer); }, []);

  const decide = (item: Listing, action: "approve" | "reject") => {
    if (pendingRef.current) return;
    const signature = `${item.tournamentId}:${action}`;
    const key = retryKey.current?.signature === signature ? retryKey.current.key : createIdempotencyKey();
    retryKey.current = { signature, key };
    pendingRef.current = true;
    setPendingAction(signature);
    setActionError(undefined);
    const request = action === "approve"
      ? api.POST("/api/v1/venue/tournaments/{tournamentId}/approve", { params: { header: { "Idempotency-Key": key }, path: { tournamentId: item.tournamentId } } })
      : api.POST("/api/v1/venue/tournaments/{tournamentId}/reject", { params: { header: { "Idempotency-Key": key }, path: { tournamentId: item.tournamentId } } });
    void request
      .then(async (result) => {
        if (!result.data) {
          const code = apiErrorOf(result.error).code;
          setActionError(tournamentErrorMessage(code, messages));
          if (code === "DEADLINE_PASSED" || code === "OPERATIONAL_STATE_CHANGED" || code === "NOT_FOUND") await load();
          return;
        }
        setItems((value) => value.filter((candidate) => candidate.tournamentId !== item.tournamentId));
      })
      .catch(() => setActionError(t.errors.network))
      .finally(() => { pendingRef.current = false; setPendingAction(undefined); });
  };

  return <section style={s.page}>
    <header style={s.header}><div><h2 style={s.title}>{t.title}</h2><p>{t.description}</p></div><button style={s.button} type="button" onClick={onCreate}>{t.create}</button></header>
    <div style={s.tabs}>{(["requests", "current", "ended"] as const).map((name) => <button key={name} style={{ ...s.secondary, ...(tab === name ? s.selected : {}) }} type="button" onClick={() => setTab(name)}>{t.tabs[name]}</button>)}</div>
    {tab === "requests" && soundState === "disabled" ? <button style={s.secondary} type="button" onClick={enableSound}>{t.enableSound}</button> : null}
    {tab === "requests" && soundState === "enabled" ? <p style={s.notice}>{t.soundEnabled}</p> : null}
    {tab === "requests" && soundState === "unsupported" ? <p style={s.notice}>{t.soundUnsupported}</p> : null}
    {tab === "current" ? <label style={s.field}><span>{t.tabs.current}</span><select style={s.input} value={currentStatus} onChange={(event) => setCurrentStatus(event.target.value as CurrentStatus)}>{(Object.keys(t.currentStatuses) as CurrentStatus[]).map((status) => <option key={status} value={status}>{t.currentStatuses[status]}</option>)}</select></label> : null}
    {actionError ? <p role="alert" style={s.error}>{actionError}</p> : null}
    {loading ? <p role="status">{t.loading}</p> : error ? <div role="alert"><p style={s.error}>{error}</p><button style={s.secondary} type="button" onClick={() => void load()}>{t.retry}</button></div> : items.length === 0 ? <p>{t.empty[tab]}</p> : <ul style={s.list}>{items.map((item) => {
      const remaining = approvalSecondsRemaining(item.approvalExpiresAt, clockOffsetMs, now);
      return <li key={item.tournamentId}><article style={s.card}>
        <button style={s.secondary} type="button" onClick={() => onOpenTournament(item.tournamentId)}><strong>{item.creatorUsername ? <StoredText>{item.creatorUsername}</StoredText> : t.hostTypes.VENUE}</strong></button>
        <span>{tournamentStatusText(item.status, messages)}</span>
        <span>{t.hostTypes[item.hostType]} · {t.visibility[item.visibility]}</span>
        <span>{t.activities[item.activity]}{item.playMode ? ` · ${t.playModes[item.playMode]}` : ""}</span>
        <span>{item.roomNames.map((name, index) => <span key={`${name}-${index}`}><StoredText>{name}</StoredText>{index < item.roomNames.length - 1 ? ", " : ""}</span>)} · {item.capacityOccupiedCount}/{item.capacity}</span>
        <span>{formatDateTime(item.startAt, locale)} – {formatDateTime(item.endAt, locale)}</span>
        <span>{t.fields.venueCost}: {formatMoney(item.venueCost, locale)}</span>
        {item.approvalExpiresAt ? <span>{t.approvalTime}: {formatCountdown(remaining, locale)}</span> : null}
        {item.terminalReason ? <strong>{tournamentTerminalReasonText(item.terminalReason, messages)}</strong> : null}
        {tab === "requests" ? <div style={s.actions}><button disabled={Boolean(pendingAction)} style={s.button} type="button" onClick={() => decide(item, "approve")}>{pendingAction === `${item.tournamentId}:approve` ? t.approving : t.approve}</button><button disabled={Boolean(pendingAction)} style={s.secondary} type="button" onClick={() => decide(item, "reject")}>{pendingAction === `${item.tournamentId}:reject` ? t.rejecting : t.reject}</button></div> : null}
      </article></li>;
    })}</ul>}
    {nextCursor && !loading ? <button disabled={loadingMore} style={s.secondary} type="button" onClick={() => void load(nextCursor)}>{loadingMore ? t.loadingMore : t.loadMore}</button> : null}
  </section>;
}
