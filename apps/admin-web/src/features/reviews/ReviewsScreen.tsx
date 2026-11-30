import { useEffect, useRef, useState } from "react";
import type { components } from "@e7gz/api-client";
import { Link, useParams } from "react-router-dom";
import { createIdempotencyKey, errorCodeOf, idempotencyHeaders, type ApiClient } from "../../api";
import { messages as t } from "../../i18n/messages";
import { adminErrorMessage } from "../adminErrors";
import { adminDateTime, codeLabel } from "../operations/format";

type Review = components["schemas"]["AdminReviewItem"];
type ReviewDetail = components["schemas"]["AdminReviewDetail"];
type ModerationAction = "approve" | "hide" | "restore" | "remove";

const actionLabel: Record<ModerationAction, string> = { approve: "Approve", hide: "Hide", restore: "Restore", remove: "Remove" };
const actionForStatus = (status: Review["status"]): ModerationAction[] => {
  if (status === "PENDING_MODERATION") return ["approve", "remove"];
  if (status === "ACTIVE") return ["hide", "remove"];
  if (status === "HIDDEN") return ["restore", "remove"];
  return [];
};

function useReviewList(api: ApiClient, status: string, reported: boolean) {
  const [items, setItems] = useState<Review[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string>();
  const [version, setVersion] = useState(0);
  const requestVersion = useRef(0);
  useEffect(() => {
    const requestId = ++requestVersion.current;
    let active = true;
    void api.GET("/api/v1/admin/reviews", { params: { query: { ...(status ? { status: status as Review["status"] } : {}), ...(reported ? { reported: true } : {}), limit: 25 } } })
      .then(({ data, error: responseError }) => {
        if (!active || requestId !== requestVersion.current) return;
        if (data) { setItems(data.data.items); setNextCursor(data.data.nextCursor); setError(undefined); }
        else { setItems([]); setNextCursor(undefined); setError(adminErrorMessage(errorCodeOf(responseError))); }
        setLoading(false);
      })
      .catch(() => { if (active && requestId === requestVersion.current) { setError(t.networkError); setLoading(false); } });
    return () => { active = false; };
  }, [api, status, reported, version]);
  const retry = () => setVersion((value) => value + 1);
  const loadMore = async () => {
    if (!nextCursor) return;
    setLoading(true);
    try {
      const { data, error: responseError } = await api.GET("/api/v1/admin/reviews", { params: { query: { ...(status ? { status: status as Review["status"] } : {}), ...(reported ? { reported: true } : {}), cursor: nextCursor, limit: 25 } } });
      if (data) { setItems((current) => [...current, ...data.data.items]); setNextCursor(data.data.nextCursor); }
      else setError(adminErrorMessage(errorCodeOf(responseError)));
    } catch { setError(t.networkError); } finally { setLoading(false); }
  };
  const reset = () => { requestVersion.current += 1; setItems([]); setNextCursor(undefined); setError(undefined); setLoading(true); };
  return { items, nextCursor, loading, error, retry, loadMore, reset };
}

export function ReviewsScreen({ api }: { api: ApiClient }) {
  const [status, setStatus] = useState("");
  const [reported, setReported] = useState(false);
  const { items, nextCursor, loading, error, retry, loadMore, reset } = useReviewList(api, status, reported);
  return <section className="admin-page" aria-labelledby="reviews-title">
    <header className="page-heading page-heading--actions"><div><span className="page-eyebrow">Content safety</span><h2 id="reviews-title">Reviews moderation</h2><p>Review content and moderation history. Every moderation action requires a reason.</p></div><div className="form-actions"><Link className="button button--secondary" to="/review-reports">Review reports</Link><Link className="button button--secondary" to="/reports">Audit reports</Link></div></header>
    <label className="filter-control">Status<select value={status} onChange={(event) => { reset(); setStatus(event.target.value); }}><option value="">All statuses</option><option value="PENDING_MODERATION">Pending moderation</option><option value="ACTIVE">Active</option><option value="HIDDEN">Hidden</option><option value="REMOVED">Removed</option></select></label>
    {error && <div className="state-card state-card--error" role="alert"><p>{error}</p><button className="button button--primary" type="button" onClick={retry}>Retry</button></div>}
    <label className="reviews-reported-filter"><input type="checkbox" checked={reported} onChange={(event) => { reset(); setReported(event.target.checked); }} /><span>Reported only</span></label>
    {!loading && !error && items.length === 0 && <p className="state-card">No reviews match this filter.</p>}
    {items.length > 0 && <div className="data-card"><div className="table-scroll"><table><thead><tr><th>Review</th><th>Author</th><th>Venue</th><th>Status</th><th>Reports</th><th /></tr></thead><tbody>{items.map((review) => <tr key={review.reviewId}><td><strong>{"★".repeat(review.rating)}</strong><br /><small>{review.comment}</small></td><td>{review.author.fullName}<br /><small>{review.author.username}</small></td><td>{review.venueName}</td><td>{codeLabel(review.status)}</td><td>{review.openReports}</td><td><Link className="button button--compact button--secondary" to={`/reviews/${review.reviewId}`}>View</Link></td></tr>)}</tbody></table></div>{nextCursor && !loading && <div className="data-card-footer"><button className="button button--secondary" type="button" onClick={() => void loadMore()}>Load more</button></div>}</div>}
    {loading && <p className="state-card" role="status">{t.loading}</p>}
  </section>;
}

export function ReviewDetailScreen({ api }: { api: ApiClient }) {
  const { reviewId = "" } = useParams();
  const [detail, setDetail] = useState<ReviewDetail>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string>();
  const [action, setAction] = useState<ModerationAction>();
  const [reason, setReason] = useState("");
  const [message, setMessage] = useState<string>();
  const [working, setWorking] = useState(false);
  const version = useRef(0);
  const key = useRef(createIdempotencyKey());
  const inFlight = useRef(false);
  const reload = () => {
    const request = ++version.current;
    void api.GET("/api/v1/admin/reviews/{reviewId}", { params: { path: { reviewId } } }).then(({ data, error: responseError }) => {
      if (request !== version.current) return;
      if (data) { setDetail(data.data); setError(undefined); } else setError(adminErrorMessage(errorCodeOf(responseError)));
      setLoading(false);
    }).catch(() => { if (request === version.current) { setError(t.networkError); setLoading(false); } });
  };
  useEffect(reload, [api, reviewId]);
  const begin = (next: ModerationAction) => { setAction(next); setReason(""); key.current = createIdempotencyKey(); };
  const moderate = async () => {
    if (!action || !reason.trim() || inFlight.current) return;
    inFlight.current = true;
    setWorking(true); setMessage(undefined);
    const path = `/api/v1/admin/reviews/{reviewId}/${action}` as const;
    try {
      const { data, error: responseError, response } = await api.POST(path, { params: { path: { reviewId }, header: idempotencyHeaders(key.current) }, body: { reason: reason.trim() } });
      if (!data) {
        const message = adminErrorMessage(errorCodeOf(responseError));
        setError(message);
        if (response.status === 409 || response.status === 422) {
          setAction(undefined); setReason("");
          const refreshed = await api.GET("/api/v1/admin/reviews/{reviewId}", { params: { path: { reviewId } } });
          if (refreshed.data) setDetail(refreshed.data.data);
        }
        return;
      }
      setMessage(({ approve: "Review approved.", hide: "Review hidden.", restore: "Review restored.", remove: "Review removed." })[action]); setAction(undefined); setReason(""); key.current = createIdempotencyKey(); reload();
    } catch { setError(t.networkError); } finally { inFlight.current = false; setWorking(false); }
  };
  return <section className="admin-page" aria-labelledby="review-title"><Link className="button button--secondary" to="/reviews">Back to reviews</Link>
    {message && <p className="notice notice--success" role="status">{message}</p>}
    {error && <div className="state-card state-card--error" role="alert"><p>{error}</p><button className="button button--primary" type="button" onClick={reload}>Retry</button></div>}
    {loading && <p className="state-card" role="status">{t.loading}</p>}
    {detail && <><header className="page-heading page-heading--actions"><div><span className="page-eyebrow">Review detail</span><h2 id="review-title">{detail.review.venueName}</h2><p>{detail.review.author.fullName} · {detail.review.author.username}</p></div><div className="form-actions">{actionForStatus(detail.review.status).map((item) => <button className={item === "remove" ? "button button--danger" : "button button--secondary"} key={item} type="button" onClick={() => begin(item)}>{actionLabel[item]}</button>)}</div></header>
      <section className="form-card"><div className="card-heading"><h3>{"★".repeat(detail.review.rating)} · {codeLabel(detail.review.status)}</h3><span>{adminDateTime(detail.review.createdAt)}</span></div><p>{detail.review.comment}</p>{detail.review.deletedByAuthor && <p className="notice notice--error">Deleted by author.</p>}</section>
      {action && <section className="action-card" aria-label={`${action} review`}><h3>{actionLabel[action]} review</h3><label>Reason<textarea autoFocus maxLength={500} rows={3} value={reason} onChange={(event) => { setReason(event.target.value); key.current = createIdempotencyKey(); }} /></label><div className="form-actions"><button className="button button--primary" disabled={working || !reason.trim()} type="button" onClick={() => void moderate()}>Confirm {action}</button><button className="button button--secondary" disabled={working} type="button" onClick={() => setAction(undefined)}>Cancel</button></div></section>}
      <section className="form-card"><h3>Moderation history</h3>{detail.moderation.length === 0 ? <p className="empty-copy">No moderation actions yet.</p> : <div className="table-scroll"><table><thead><tr><th>Action</th><th>Change</th><th>Reason</th><th>When</th></tr></thead><tbody>{detail.moderation.map((item) => <tr key={item.moderationEventId}><td>{codeLabel(item.action)}</td><td>{codeLabel(item.previousStatus)} → {codeLabel(item.newStatus)}</td><td>{item.reason}</td><td>{adminDateTime(item.occurredAt)}</td></tr>)}</tbody></table></div>}</section>
      <section className="form-card"><h3>Reports</h3>{detail.reports.length === 0 ? <p className="empty-copy">No reports for this review.</p> : <div className="table-scroll"><table><thead><tr><th>Reporter</th><th>Reason</th><th>Resolution</th><th>Submitted</th></tr></thead><tbody>{detail.reports.map((report) => <tr key={report.reportId}><td>{report.reporter.fullName}<br /><small>{report.reporter.username}</small></td><td>{report.reason}<br /><small>{report.details}</small></td><td>{report.resolutionNote ?? "Open"}</td><td>{adminDateTime(report.createdAt)}</td></tr>)}</tbody></table></div>}</section>
    </>}
  </section>;
}
