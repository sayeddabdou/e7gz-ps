import { useEffect, useRef, useState } from "react";
import type { components } from "@e7gz/api-client";
import { Link } from "react-router-dom";
import { errorCodeOf, type ApiClient } from "../../api";
import { messages as t } from "../../i18n/messages";
import { adminErrorMessage } from "../adminErrors";
import { adminDateTime } from "../operations/format";

type DeletionRequest = components["schemas"]["AdminAccountDeletionRequest"];

export function AccountDeletionRequestsScreen({ api }: { api: ApiClient }) {
  const [completed, setCompleted] = useState(false);
  const [items, setItems] = useState<DeletionRequest[]>([]);
  const [cursor, setCursor] = useState<string | null>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string>();
  const [message, setMessage] = useState<string>();
  const [selected, setSelected] = useState<DeletionRequest>();
  const [confirmText, setConfirmText] = useState("");
  const [reason, setReason] = useState("");
  const [working, setWorking] = useState(false);
  const [version, setVersion] = useState(0);
  const requestVersion = useRef(0);
  const inFlight = useRef(false);
  useEffect(() => {
    const requestId = ++requestVersion.current;
    let active = true;
    void api.GET("/api/v1/admin/users/account-deletion-requests", { params: { query: { completed, limit: 25 } } }).then(({ data, error: responseError }) => {
      if (!active || requestId !== requestVersion.current) return;
      if (data) { setItems(data.data.items); setCursor(data.data.nextCursor); setError(undefined); } else { setItems([]); setCursor(undefined); setError(adminErrorMessage(errorCodeOf(responseError))); }
      setLoading(false);
    }).catch(() => { if (active && requestId === requestVersion.current) { setError(t.networkError); setLoading(false); } });
    return () => { active = false; };
  }, [api, completed, version]);
  const complete = async () => {
    if (!selected || confirmText !== selected.username || !reason.trim() || inFlight.current) return;
    inFlight.current = true;
    setWorking(true); setError(undefined);
    try {
      const { data, error: responseError } = await api.POST("/api/v1/admin/users/{userId}/anonymise", { params: { path: { userId: selected.userId } }, body: { reason: reason.trim() } });
      const alreadyCompleted = errorCodeOf(responseError) === "ACCOUNT_DELETED";
      // PCR-002: a retry after a lost anonymisation answer is already completed.
      if (!data && !alreadyCompleted) { setError(adminErrorMessage(errorCodeOf(responseError))); return; }
      setMessage(alreadyCompleted ? "Already completed." : "Account anonymisation completed.");
      setItems((current) => current.filter((item) => item.deletionRequestId !== selected.deletionRequestId)); setSelected(undefined); setConfirmText("");
      setVersion((value) => value + 1);
    } catch { setError(t.networkError); } finally { inFlight.current = false; setWorking(false); }
  };
  const loadMore = async () => {
    if (!cursor) return;
    setLoading(true);
    try { const { data, error: responseError } = await api.GET("/api/v1/admin/users/account-deletion-requests", { params: { query: { completed, cursor, limit: 25 } } }); if (data) { setItems((current) => [...current, ...data.data.items]); setCursor(data.data.nextCursor); } else setError(adminErrorMessage(errorCodeOf(responseError))); } catch { setError(t.networkError); } finally { setLoading(false); }
  };
  return <section className="admin-page" aria-labelledby="deletion-title"><header className="page-heading page-heading--actions"><div><span className="page-eyebrow">Customer privacy</span><h2 id="deletion-title">Account deletion requests</h2><p>Completion anonymises personal data, signs the customer out, removes public reviews and cannot be undone.</p></div><Link className="button button--secondary" to="/users">Back to users</Link></header>
    {message && <p className="notice notice--success" role="status">{message}</p>}
    <label className="filter-control">Request state<select disabled={working} value={completed ? "completed" : "open"} onChange={(event) => { requestVersion.current += 1; setItems([]); setCursor(undefined); setSelected(undefined); setReason(""); setConfirmText(""); setError(undefined); setLoading(true); setCompleted(event.target.value === "completed"); }}><option value="open">Open requests</option><option value="completed">Completed requests</option></select></label>
    {error && <div className="state-card state-card--error" role="alert"><p>{error}</p><button className="button button--primary" type="button" onClick={() => setVersion((value) => value + 1)}>Retry</button></div>}
    {!loading && !error && items.length === 0 && <p className="state-card">No deletion requests in this queue.</p>}
    {items.length > 0 && <div className="data-card"><div className="table-scroll"><table><thead><tr><th>Customer</th><th>Requested</th><th>Completed</th><th /></tr></thead><tbody>{items.map((item) => <tr key={item.deletionRequestId}><td>{item.fullName}<br /><small>{item.username}</small></td><td>{adminDateTime(item.requestedAt)}</td><td>{item.completedAt ? adminDateTime(item.completedAt) : "Open"}</td><td>{!item.completedAt && <button className="button button--danger button--compact" type="button" onClick={() => { setSelected(item); setConfirmText(""); }}>Complete anonymisation</button>}</td></tr>)}</tbody></table></div>{cursor && !loading && <div className="data-card-footer"><button className="button button--secondary" type="button" onClick={() => void loadMore()}>Load more</button></div>}</div>}
    {selected && <section className="action-card" aria-labelledby="complete-deletion-title"><h3 id="complete-deletion-title">Complete account deletion?</h3><p>This is irreversible. Personal data is anonymised, sessions end, public reviews disappear, and Wallet and Points are lost. Required booking, financial and audit history is retained. Type <strong>{selected.username}</strong> to confirm.</p><label>Reason<textarea maxLength={500} value={reason} onChange={(event) => setReason(event.target.value)} /></label><label>Confirm username<input autoFocus value={confirmText} onChange={(event) => setConfirmText(event.target.value)} /></label><div className="form-actions"><button className="button button--danger" disabled={working || !reason.trim() || confirmText !== selected.username} type="button" onClick={() => void complete()}>Yes, anonymise account</button><button className="button button--secondary" disabled={working} type="button" onClick={() => setSelected(undefined)}>Cancel</button></div></section>}
    {loading && <p className="state-card" role="status">{t.loading}</p>}
  </section>;
}
