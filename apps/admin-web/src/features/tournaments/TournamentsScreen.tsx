import { useEffect, useRef, useState, type FormEvent } from "react";
import type { components } from "@e7gz/api-client";
import { Link, useParams } from "react-router-dom";
import { createIdempotencyKey, errorCodeOf, idempotencyHeaders, type ApiClient } from "../../api";
import { messages as t } from "../../i18n/messages";
import { adminErrorMessage } from "../adminErrors";
import { adminDateTime, codeLabel } from "../operations/format";

type TournamentListing = components["schemas"]["AdminTournamentListing"];
type TournamentDetail = components["schemas"]["AdminTournamentDetail"];
type TournamentStatus = components["schemas"]["TournamentStatus"];
type TournamentTerminalReason = components["schemas"]["TournamentTerminalReason"];
type TournamentHostType = components["schemas"]["TournamentHostType"];
type Alert = components["schemas"]["AdminAlert"];
type Venue = components["schemas"]["AdminVenue"];

export const tournamentStatusLabels: Record<TournamentStatus, string> = {
  PENDING_VENUE_APPROVAL: "Pending venue approval",
  WAITING_FOR_PLAYERS: "Waiting for players",
  CONFIRMED: "Confirmed",
  ACTIVE: "Active",
  COMPLETED: "Completed",
  REJECTED: "Rejected",
  CANCELLED: "Cancelled",
};

export const tournamentTerminalReasonLabels: Record<TournamentTerminalReason, string> = {
  CREATOR_CANCELLED: "Creator cancelled",
  VENUE_CANCELLED: "Venue cancelled",
  ADMIN_CANCELLED: "Platform Admin cancelled",
  VENUE_REJECTED_TOURNAMENT: "Venue rejected the tournament",
  VENUE_DID_NOT_APPROVE_TOURNAMENT_IN_TIME: "Venue did not approve in time",
  MINIMUM_PARTICIPANTS_NOT_REACHED: "Minimum participants not reached",
  CREATOR_VERIFIED_STATUS_REVOKED: "Creator's Verified Player status was revoked",
  TOURNAMENT_OPERATIONAL_TERMINATION: "Tournament ended for an operational reason",
  EMERGENCY_CLOSURE: "Emergency closure",
  RESOURCE_EMERGENCY_OUTAGE: "Resource emergency outage",
  RESOURCE_OWNER_REVIEW_REQUIRED: "Resource requires owner review",
  VENUE_ACCOUNT_DISABLED: "Venue account disabled",
};

const cancellableStatuses = new Set<TournamentStatus>(["PENDING_VENUE_APPROVAL", "WAITING_FOR_PLAYERS", "CONFIRMED", "ACTIVE"]);
const statusTone = (status: TournamentStatus) => status === "ACTIVE" || status === "CONFIRMED" ? "success" : status === "CANCELLED" || status === "REJECTED" ? "suspended" : "neutral";
const money = (value: components["schemas"]["Money"]) => `${value.amount} ${value.currency}`;
const abuseOnly = (alerts: Alert[]) => alerts.filter((alert) => alert.kind === "TOURNAMENT_CANCELLATION_ABUSE");

type ListState = { status: "loading" } | { status: "error"; message: string } | { status: "ready"; items: TournamentListing[]; nextCursor: string | null };

export function TournamentsScreen({ api }: { api: ApiClient }) {
  const [status, setStatus] = useState<TournamentStatus | "">("");
  const [hostType, setHostType] = useState<TournamentHostType | "">("");
  const [venueDraft, setVenueDraft] = useState("");
  const [venueId, setVenueId] = useState("");
  const [venues, setVenues] = useState<Venue[]>([]);
  const [venueFailure, setVenueFailure] = useState<string>();
  const [state, setState] = useState<ListState>({ status: "loading" });
  const [pageError, setPageError] = useState<string>();
  const [version, setVersion] = useState(0);
  const [loadingMore, setLoadingMore] = useState(false);
  const requestVersion = useRef(0);

  useEffect(() => {
    let active = true;
    void api.GET("/api/v1/admin/venues", { params: { query: { limit: 100 } } }).then(({ data, error }) => {
      if (!active) return;
      if (data) { setVenues(data.data.items); setVenueFailure(undefined); }
      else setVenueFailure(adminErrorMessage(errorCodeOf(error)));
    }).catch(() => { if (active) setVenueFailure(t.networkError); });
    return () => { active = false; };
  }, [api]);

  useEffect(() => {
    const requestId = ++requestVersion.current;
    void api.GET("/api/v1/admin/tournaments", { params: { query: { limit: 50, ...(status ? { status } : {}), ...(hostType ? { hostType } : {}), ...(venueId.trim() ? { venueId: venueId.trim() } : {}) } } })
      .then(({ data, error }) => {
        if (requestId !== requestVersion.current) return;
        setPageError(undefined);
        setState(data ? { status: "ready", items: data.data.items, nextCursor: data.data.nextCursor } : { status: "error", message: adminErrorMessage(errorCodeOf(error)) });
      })
      .catch(() => { if (requestId === requestVersion.current) setState({ status: "error", message: t.networkError }); });
  }, [api, hostType, status, venueId, version]);

  const loadMore = async () => {
    if (state.status !== "ready" || !state.nextCursor || loadingMore) return;
    const requestId = requestVersion.current;
    setLoadingMore(true);
    setPageError(undefined);
    try {
      const { data, error } = await api.GET("/api/v1/admin/tournaments", { params: { query: { limit: 50, cursor: state.nextCursor, ...(status ? { status } : {}), ...(hostType ? { hostType } : {}), ...(venueId.trim() ? { venueId: venueId.trim() } : {}) } } });
      if (requestId !== requestVersion.current) return;
      if (data) setState({ status: "ready", items: [...state.items, ...data.data.items], nextCursor: data.data.nextCursor });
      else setPageError(adminErrorMessage(errorCodeOf(error)));
    } catch { if (requestId === requestVersion.current) setPageError(t.networkError); }
    finally { if (requestId === requestVersion.current) setLoadingMore(false); }
  };

  return <section className="admin-page" aria-labelledby="tournaments-title">
    <header className="page-heading page-heading--actions"><div><span className="page-eyebrow">Tournament operations</span><h2 id="tournaments-title">Tournaments</h2><p>Inspect every tournament and take an explicit correction action when required.</p></div><Link className="button button--secondary" to="/tournaments/abuse-alerts">Abuse alerts</Link></header>
    <form className="filter-bar" onSubmit={(event) => { event.preventDefault(); setState({ status: "loading" }); setVenueId(venueDraft.trim()); setVersion((value) => value + 1); }}>
      <label>Status<select aria-label="Status" value={status} onChange={(event) => { setState({ status: "loading" }); setStatus(event.target.value as TournamentStatus | ""); }}><option value="">All statuses</option>{Object.entries(tournamentStatusLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}</select></label>
      <label>Host type<select aria-label="Host type" value={hostType} onChange={(event) => { setState({ status: "loading" }); setHostType(event.target.value as TournamentHostType | ""); }}><option value="">All host types</option><option value="PLAYER">Player</option><option value="VENUE">Venue</option></select></label>
      <label>Venue<select aria-label="Venue" value={venueDraft} onChange={(event) => setVenueDraft(event.target.value)}><option value="">All venues</option>{venues.map((venue) => <option key={venue.id} value={venue.id}>{venue.name}</option>)}</select>{venueFailure && <small className="field-error">Venue picker unavailable: {venueFailure}</small>}</label>
      <button className="button button--primary">Apply venue</button>
      {(venueDraft || venueId) && <button className="button button--secondary" type="button" onClick={() => { setState({ status: "loading" }); setVenueDraft(""); setVenueId(""); setVersion((value) => value + 1); }}>Clear venue</button>}
    </form>
    {state.status === "loading" && <p className="state-card" role="status">{t.loading}</p>}
    {state.status === "error" && <div className="state-card state-card--error" role="alert"><p>{state.message}</p><button className="button button--primary" onClick={() => { setState({ status: "loading" }); setVersion((value) => value + 1); }}>Retry</button></div>}
    {pageError && <div className="state-card state-card--error" role="alert">Could not load more tournaments. {pageError}</div>}
    {state.status === "ready" && state.items.length === 0 && <p className="state-card">No tournaments found.</p>}
    {state.status === "ready" && state.items.length > 0 && <div className="data-card"><div className="table-scroll"><table><thead><tr><th>Tournament</th><th>Host</th><th>Schedule</th><th>Capacity</th><th>Status</th><th /></tr></thead><tbody>{state.items.map((item) => <tr key={item.tournamentId}><td><strong>{item.venueName}</strong><small>{codeLabel(item.activity)} · {codeLabel(item.visibility)}</small></td><td>{item.hostType === "VENUE" ? "Venue hosted" : item.creatorUsername}<small>{codeLabel(item.hostType)}</small></td><td>{adminDateTime(item.startAt)}<small>to {adminDateTime(item.endAt)}</small></td><td>{item.capacityOccupiedCount} / {item.capacity}</td><td><span className={`status-pill status-pill--${statusTone(item.status)}`}>{tournamentStatusLabels[item.status]}</span>{item.terminalReason && <small>{tournamentTerminalReasonLabels[item.terminalReason]}</small>}</td><td><Link className="button button--compact button--secondary" to={`/tournaments/${item.tournamentId}`}>View</Link></td></tr>)}</tbody></table></div>{state.nextCursor && <div className="data-card-footer"><button className="button button--secondary" disabled={loadingMore} onClick={() => void loadMore()}>{loadingMore ? "Loading…" : "Load more"}</button></div>}</div>}
  </section>;
}

type DetailState = { status: "loading" } | { status: "error"; message: string } | { status: "ready"; detail: TournamentDetail };

export function TournamentDetailScreen({ api }: { api: ApiClient }) {
  const { tournamentId = "" } = useParams();
  const [state, setState] = useState<DetailState>({ status: "loading" });
  const [names, setNames] = useState<Record<string, string>>({});
  const [version, setVersion] = useState(0);
  const [showCancel, setShowCancel] = useState(false);
  const [reason, setReason] = useState("");
  const [feedback, setFeedback] = useState<{ kind: "error" | "success"; text: string }>();
  const [working, setWorking] = useState(false);
  const cancelling = useRef(false);
  const key = useRef(createIdempotencyKey());

  useEffect(() => {
    let active = true;
    void api.GET("/api/v1/admin/tournaments/{tournamentId}", { params: { path: { tournamentId } } }).then(async ({ data, error }) => {
      if (!active) return;
      if (!data) { setState({ status: "error", message: adminErrorMessage(errorCodeOf(error)) }); return; }
      setState({ status: "ready", detail: data.data });
      const userIds = [...new Set([...data.data.participants.map((participant) => participant.userId), ...(data.data.creatorUserId ? [data.data.creatorUserId] : [])])];
      const resolved = await Promise.all(userIds.map(async (userId) => {
        try { const result = await api.GET("/api/v1/admin/users/{userId}", { params: { path: { userId } } }); return result.data ? [userId, result.data.data.user.fullName] as const : undefined; } catch { return undefined; }
      }));
      if (active) setNames(Object.fromEntries(resolved.filter((item): item is readonly [string, string] => Boolean(item))));
    }).catch(() => { if (active) setState({ status: "error", message: t.networkError }); });
    return () => { active = false; };
  }, [api, tournamentId, version]);

  const cancelTournament = async (event: FormEvent) => {
    event.preventDefault();
    if (!reason.trim() || cancelling.current) return;
    cancelling.current = true; setWorking(true); setFeedback(undefined);
    try {
      const { data, error } = await api.POST("/api/v1/admin/tournaments/{tournamentId}/cancel", { params: { path: { tournamentId }, header: idempotencyHeaders(key.current) }, body: { reason: reason.trim() } });
      if (!data) { setFeedback({ kind: "error", text: adminErrorMessage(errorCodeOf(error)) }); if (errorCodeOf(error) === "ADMIN_ACTION_NOT_ALLOWED") setVersion((value) => value + 1); return; }
      setFeedback({ kind: "success", text: "Tournament cancelled." });
      setShowCancel(false); setReason(""); key.current = createIdempotencyKey(); setVersion((value) => value + 1);
    } catch { setFeedback({ kind: "error", text: t.networkError }); }
    finally { cancelling.current = false; setWorking(false); }
  };

  return <section className="admin-page" aria-labelledby="tournament-title">
    <Link className="button button--secondary" to="/tournaments">Back to tournaments</Link>
    {feedback && <p className={`notice notice--${feedback.kind}`} role={feedback.kind === "error" ? "alert" : "status"}>{feedback.text}</p>}
    {state.status === "loading" && <p className="state-card" role="status">{t.loading}</p>}
    {state.status === "error" && <div className="state-card state-card--error" role="alert"><p>{state.message}</p><button className="button button--primary" onClick={() => setVersion((value) => value + 1)}>Retry</button></div>}
    {state.status === "ready" && <><header className="page-heading page-heading--actions"><div><span className="page-eyebrow">Tournament detail</span><h2 id="tournament-title">{state.detail.venueName} tournament</h2><p>{state.detail.tournamentId}</p></div>{cancellableStatuses.has(state.detail.status) && <button className="button button--danger" onClick={() => { setShowCancel(true); setReason(""); key.current = createIdempotencyKey(); }}>Cancel tournament</button>}</header>
      <div className="venue-summary"><div><span>Status</span><strong>{tournamentStatusLabels[state.detail.status]}</strong><small>{state.detail.terminalReason ? tournamentTerminalReasonLabels[state.detail.terminalReason] : "No terminal reason"}</small></div><div><span>Host</span><strong>{state.detail.hostType === "VENUE" ? state.detail.venueName : state.detail.creatorUserId ? names[state.detail.creatorUserId] ?? state.detail.creatorUsername : state.detail.creatorUsername}</strong><small>{codeLabel(state.detail.hostType)}{state.detail.creatorParticipates === null ? "" : state.detail.creatorParticipates ? " · participating" : " · organizer only"}</small></div><div><span>Activity</span><strong>{codeLabel(state.detail.activity)}</strong><small>{state.detail.playMode ? codeLabel(state.detail.playMode) : "No play mode"}</small></div><div><span>Capacity</span><strong>{state.detail.capacityOccupiedCount} / {state.detail.capacity}</strong><small>{state.detail.capacityOccupiedCount} places occupied or reserved · {state.detail.capacity - state.detail.capacityOccupiedCount} available</small></div><div><span>Visibility</span><strong>{codeLabel(state.detail.visibility)}</strong><small>Business date {state.detail.businessDate}</small></div></div>
      <section className="form-card"><h3>Venue and resources</h3><dl className="detail-facts"><div><dt>Venue</dt><dd><Link to={`/venues/${state.detail.venueId}`}>{state.detail.venueName}</Link></dd></div><div><dt>Rooms or tables</dt><dd>{state.detail.roomNames.length ? state.detail.roomNames.join(", ") : "No resources listed"}</dd></div><div><dt>Duration</dt><dd>{state.detail.durationMinutes} minutes</dd></div><div><dt>Entry fee</dt><dd>{money(state.detail.entryFee)}</dd></div><div><dt>Prize</dt><dd>{money(state.detail.prize)}</dd></div><div><dt>Venue cost</dt><dd>{money(state.detail.venueCost)}</dd></div><div><dt>Creation fee</dt><dd>{money(state.detail.creationFee)}</dd></div></dl></section>
      <section className="form-card"><div className="card-heading"><h3>Participants</h3><span>{state.detail.participants.length} records</span></div>{state.detail.participants.length === 0 ? <p className="empty-copy">No participants.</p> : <div className="table-scroll"><table><thead><tr><th>User</th><th>Status</th><th>Joined</th></tr></thead><tbody>{state.detail.participants.map((participant) => <tr key={participant.userId}><td><strong>{names[participant.userId] ?? participant.username}</strong><small>{participant.username} · {participant.userId}</small></td><td><span className="status-pill status-pill--neutral">{codeLabel(participant.status)}</span>{participant.status === "INELIGIBLE" && <small>The API did not return an ineligibility cause.</small>}</td><td>{adminDateTime(participant.joinedAt)}</td></tr>)}</tbody></table></div>}</section>
      <section className="form-card"><h3>History and schedule</h3><dl className="detail-facts"><div><dt>Created</dt><dd>{adminDateTime(state.detail.createdAt)}</dd></div>{state.detail.approvalExpiresAt && <div><dt>Approval deadline</dt><dd>{adminDateTime(state.detail.approvalExpiresAt)}</dd></div>}<div><dt>Checkpoint</dt><dd>{adminDateTime(state.detail.checkpointAt)}</dd></div><div><dt>Starts</dt><dd>{adminDateTime(state.detail.startAt)}</dd></div><div><dt>Ends</dt><dd>{adminDateTime(state.detail.endAt)}</dd></div>{state.detail.terminalReason && <div><dt>Outcome</dt><dd>{tournamentTerminalReasonLabels[state.detail.terminalReason]}</dd></div>}</dl></section>
      {showCancel && <div className="action-dialog-backdrop"><form className="action-dialog" role="dialog" aria-modal="true" aria-labelledby="cancel-tournament-title" onSubmit={(event) => void cancelTournament(event)}><h3 id="cancel-tournament-title">Cancel tournament</h3><p>This explicit admin action is recorded with your reason. It cannot be undone here.</p><label>Cancellation reason<textarea autoFocus aria-label="Cancellation reason" maxLength={500} rows={4} value={reason} onChange={(event) => { setReason(event.target.value); key.current = createIdempotencyKey(); }} /></label><small>{reason.length} / 500</small><div className="form-actions"><button className="button button--danger" disabled={working || !reason.trim()}>Confirm cancellation</button><button className="button button--secondary" disabled={working} type="button" onClick={() => { setShowCancel(false); setReason(""); key.current = createIdempotencyKey(); }}>Keep tournament</button></div></form></div>}
    </>}
  </section>;
}

export function TournamentAbuseAlertsScreen({ api }: { api: ApiClient }) {
  const [items, setItems] = useState<Alert[]>([]);
  const [cursor, setCursor] = useState<string | null>();
  const [loading, setLoading] = useState(true);
  const [failure, setFailure] = useState<string>();
  const [version, setVersion] = useState(0);
  const requestVersion = useRef(0);

  useEffect(() => {
    const requestId = ++requestVersion.current;
    void api.GET("/api/v1/admin/alerts", { params: { query: { kind: "TOURNAMENT_CANCELLATION_ABUSE", limit: 50 } } }).then(({ data, error }) => {
      if (requestId !== requestVersion.current) return;
      if (data) { setItems(abuseOnly(data.data.items)); setCursor(data.data.nextCursor); } else setFailure(adminErrorMessage(errorCodeOf(error)));
      setLoading(false);
    }).catch(() => { if (requestId === requestVersion.current) { setFailure(t.networkError); setLoading(false); } });
  }, [api, version]);

  const loadMore = async () => {
    if (!cursor) return;
    setLoading(true); setFailure(undefined);
    try { const { data, error } = await api.GET("/api/v1/admin/alerts", { params: { query: { kind: "TOURNAMENT_CANCELLATION_ABUSE", cursor, limit: 50 } } }); if (data) { setItems((current) => [...current, ...abuseOnly(data.data.items)]); setCursor(data.data.nextCursor); } else setFailure(adminErrorMessage(errorCodeOf(error))); }
    catch { setFailure(t.networkError); }
    finally { setLoading(false); }
  };

  return <section className="admin-page" aria-labelledby="tournament-alerts-title"><Link className="button button--secondary" to="/tournaments">Back to tournaments</Link><header className="page-heading"><span className="page-eyebrow">Read-only risk signals</span><h2 id="tournament-alerts-title">Tournament abuse alerts</h2><p>This view is evidence only. It never changes trust, venue, booking, or tournament data automatically.</p></header>
    {failure && <div className="state-card state-card--error" role="alert"><p>{failure}</p><button className="button button--primary" onClick={() => { setLoading(true); setFailure(undefined); setVersion((value) => value + 1); }}>Retry</button></div>}
    {loading && items.length === 0 && <p className="state-card" role="status">{t.loading}</p>}
    {!loading && !failure && items.length === 0 && <p className="state-card">No tournament abuse alerts.</p>}
    {items.length > 0 && <div className="data-card"><div className="table-scroll"><table><thead><tr><th>Severity</th><th>Alert</th><th>Subject</th><th>Evidence</th><th>Created</th></tr></thead><tbody>{items.map((item) => <tr key={item.id}><td><span className="status-pill status-pill--suspended">{item.severity}</span></td><td><strong>Tournament cancellation abuse</strong><small>{codeLabel(item.kind)}</small></td><td>{codeLabel(item.subjectType)}<small>{item.subjectId}</small></td><td><dl className="alert-facts">{Object.entries(item.payload ?? {}).filter(([, value]) => ["string", "number", "boolean"].includes(typeof value)).map(([key, value]) => <div className="alert-fact" key={key}><dt>{codeLabel(key)}</dt><dd>{String(value)}</dd></div>)}</dl></td><td>{adminDateTime(item.createdAt)}</td></tr>)}</tbody></table></div>{cursor && !loading && <div className="data-card-footer"><button className="button button--secondary" onClick={() => void loadMore()}>Load more</button></div>}</div>}
  </section>;
}
