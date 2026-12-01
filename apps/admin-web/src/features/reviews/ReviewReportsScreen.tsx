import { useEffect, useRef, useState } from "react";
import type { components } from "@e7gz/api-client";
import { Link } from "react-router-dom";
import { createIdempotencyKey, errorCodeOf, idempotencyHeaders, type ApiClient } from "../../api";
import { messages as t } from "../../i18n/messages";
import { adminErrorMessage } from "../adminErrors";
import { adminDateTime } from "../operations/format";

type Report = components["schemas"]["AdminReviewReport"];

export function ReviewReportsScreen({ api }: { api: ApiClient }) {
  const [resolved, setResolved] = useState(false);
  const [items, setItems] = useState<Report[]>([]);
  const [cursor, setCursor] = useState<string | null>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string>();
  const [selected, setSelected] = useState<Report>();
  const [note, setNote] = useState("");
  const [working, setWorking] = useState(false);
  const [events, setEvents] = useState<components["schemas"]["AdminReviewModeration"][]>([]);
  const [eventId, setEventId] = useState("");
  const [version, setVersion] = useState(0);
  const requestVersion = useRef(0);
  const key = useRef(createIdempotencyKey());
  const inFlight = useRef(false);
  useEffect(() => {
    const requestId = ++requestVersion.current;
    let active = true;
    void api.GET("/api/v1/admin/review-reports", { params: { query: { resolved, limit: 25 } } }).then(({ data, error: responseError }) => {
      if (!active || requestId !== requestVersion.current) return;
      if (data) { setItems(data.data.items); setCursor(data.data.nextCursor); setError(undefined); } else { setItems([]); setCursor(undefined); setError(adminErrorMessage(errorCodeOf(responseError))); }
      setLoading(false);
    }).catch(() => { if (active && requestId === requestVersion.current) { setError(t.networkError); setLoading(false); } });
    return () => { active = false; };
  }, [api, resolved, version]);
  const openResolve = (report: Report) => {
    setSelected(report); setNote(""); setEvents([]); setEventId(""); key.current = createIdempotencyKey();
    void api.GET("/api/v1/admin/reviews/{reviewId}", { params: { path: { reviewId: report.reviewId } } }).then(({ data }) => { if (data) setEvents(data.data.moderation ?? []); }).catch(() => undefined);
  };
  const resolve = async () => {
    if (!selected || !note.trim() || inFlight.current) return;
    inFlight.current = true;
    setWorking(true); setError(undefined);
    try {
      const { data, error: responseError } = await api.POST("/api/v1/admin/review-reports/{reportId}/resolve", { params: { path: { reportId: selected.reportId }, header: idempotencyHeaders(key.current) }, body: { resolutionNote: note.trim(), ...(eventId ? { moderationEventId: eventId } : {}) } });
      if (!data) { setError(adminErrorMessage(errorCodeOf(responseError))); return; }
      setItems((current) => current.filter((report) => report.reportId !== selected.reportId)); setSelected(undefined); setNote(""); key.current = createIdempotencyKey();
    } catch { setError(t.networkError); } finally { inFlight.current = false; setWorking(false); }
  };
  const loadMore = async () => {
    if (!cursor) return;
    setLoading(true);
    try { const { data, error: responseError } = await api.GET("/api/v1/admin/review-reports", { params: { query: { resolved, cursor, limit: 25 } } }); if (data) { setItems((current) => [...current, ...data.data.items]); setCursor(data.data.nextCursor); } else setError(adminErrorMessage(errorCodeOf(responseError))); } catch { setError(t.networkError); } finally { setLoading(false); }
  };
  return <section className="admin-page" aria-labelledby="review-reports-title"><header className="page-heading page-heading--actions"><div><span className="page-eyebrow">Content safety</span><h2 id="review-reports-title">Review reports</h2><p>Resolving a report does not moderate the review. Moderation remains a separate explicit action.</p></div><Link className="button button--secondary" to="/reviews">Reviews moderation</Link></header>
    <label className="filter-control">Queue<select disabled={working} value={resolved ? "resolved" : "open"} onChange={(event) => { requestVersion.current += 1; setSelected(undefined); setItems([]); setCursor(undefined); setLoading(true); setResolved(event.target.value === "resolved"); }}><option value="open">Open reports</option><option value="resolved">Resolved reports</option></select></label>
    {selected && events.length > 0 && <label>Link existing moderation event (optional)<select value={eventId} onChange={(event) => { setEventId(event.target.value); key.current = createIdempotencyKey(); }}><option value="">No linked action</option>{events.map((item) => <option key={item.moderationEventId} value={item.moderationEventId}>{item.action} · {item.reason}</option>)}</select></label>}
    {error && <div className="state-card state-card--error" role="alert"><p>{error}</p><button className="button button--primary" type="button" onClick={() => setVersion((value) => value + 1)}>Retry</button></div>}
    {!loading && !error && items.length === 0 && <p className="state-card">No reports in this queue.</p>}
    {items.length > 0 && <div className="data-card"><div className="table-scroll"><table><thead><tr><th>Review</th><th>Reporter</th><th>Report</th><th>Submitted</th><th>Resolution</th></tr></thead><tbody>{items.map((report) => <tr key={report.reportId}><td><Link to={`/reviews/${report.reviewId}`}>Open review</Link></td><td>{report.reporter.fullName}<br /><small>{report.reporter.username}</small></td><td>{report.reason}{report.details && <><br /><small>{report.details}</small></>}</td><td>{adminDateTime(report.createdAt)}</td><td>{report.resolvedAt ? <>{report.resolutionNote}<br /><small>{adminDateTime(report.resolvedAt)}</small></> : <button className="button button--compact button--primary" type="button" onClick={() => openResolve(report)}>Resolve</button>}</td></tr>)}</tbody></table></div>{cursor && !loading && <div className="data-card-footer"><button className="button button--secondary" type="button" onClick={() => void loadMore()}>Load more</button></div>}</div>}
    {selected && <section className="action-card" role="dialog" aria-modal="true" aria-labelledby="resolve-report-title"><h3 id="resolve-report-title">Resolve report</h3><p>The review is unchanged unless you separately take a moderation action.</p><label>Resolution note<textarea autoFocus maxLength={1000} rows={4} value={note} onChange={(event) => { setNote(event.target.value); key.current = createIdempotencyKey(); }} /></label><div className="form-actions"><button className="button button--primary" disabled={working || !note.trim()} type="button" onClick={() => void resolve()}>Resolve report</button><button className="button button--secondary" disabled={working} type="button" onClick={() => setSelected(undefined)}>Cancel</button></div></section>}
    {loading && <p className="state-card" role="status">{t.loading}</p>}
  </section>;
}
