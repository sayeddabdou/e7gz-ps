import { useState, type FormEvent } from "react";
import type { components } from "@e7gz/api-client";
import { errorCodeOf, type ApiClient } from "../../api";
import { adminErrorMessage } from "../adminErrors";
import { codeLabel } from "../operations/format";

type Attendance = components["schemas"]["AdminAttendanceReport"];
type Terminal = components["schemas"]["AdminTerminalReasonReport"];
const rate = (value: components["schemas"]["Rate"]) => value.percent === null ? "Not available" : `${value.percent}%`;

function AttendanceFigures({ figures }: { figures: components["schemas"]["AttendanceReportFigures"] }) {
  return <><p>Resolved: {figures.resolved} · Unresolved: {figures.unresolved} · Reached active: {figures.reachedActive} · Attended after reaching active: {figures.attendedOfReachedActive}</p><p>Check-in capture rate: {rate(figures.checkInCaptureRate)}</p><table><thead><tr><th>Attendance result</th><th>Count</th><th>Share</th></tr></thead><tbody>{figures.results.map((item) => <tr key={item.result}><td>{codeLabel(item.result)}</td><td>{item.count}</td><td>{rate(item.share)}</td></tr>)}</tbody></table></>;
}

export function ReportsScreen({ api }: { api: ApiClient }) {
  const [kind, setKind] = useState("terminal");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [terminal, setTerminal] = useState<Terminal>();
  const [attendance, setAttendance] = useState<Attendance>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string>();
  const load = async (event: FormEvent) => {
    event.preventDefault();
    if (!from || !to || loading) return;
    const days = (Date.parse(to) - Date.parse(from)) / 86400000 + 1;
    if (days < 1 || days > 366) { setError("Choose a date range of 1 to 366 days, inclusive."); return; }
    setLoading(true); setError(undefined); setTerminal(undefined); setAttendance(undefined);
    try {
      if (kind === "terminal") {
        const result = await api.GET("/api/v1/admin/reports/terminal-reasons", { params: { query: { from, to } } });
        if (result.data) setTerminal(result.data.data); else setError(adminErrorMessage(errorCodeOf(result.error)));
      } else {
        const result = await api.GET("/api/v1/admin/reports/attendance", { params: { query: { from, to } } });
        if (result.data) setAttendance(result.data.data); else setError(adminErrorMessage(errorCodeOf(result.error)));
      }
    } catch { setError("The server could not be reached."); } finally { setLoading(false); }
  };
  return <section className="admin-page"><header className="page-heading"><span className="page-eyebrow">Audit and reporting</span><h2>Launch reports</h2><p>Figures and percentages are supplied by the server for the selected business dates.</p></header>
    <form className="filter-bar" onSubmit={(event) => void load(event)}><label>Report<select value={kind} disabled={loading} onChange={(event) => { setKind(event.target.value); setTerminal(undefined); setAttendance(undefined); }}><option value="terminal">Terminal-reason distribution</option><option value="attendance">Attendance mix and capture rate</option></select></label><label>From<input required type="date" value={from} onChange={(event) => setFrom(event.target.value)} /></label><label>To<input required type="date" min={from} value={to} onChange={(event) => setTo(event.target.value)} /></label><button className="button button--primary" disabled={loading}>Run report</button></form>
    {error && <p className="state-card state-card--error" role="alert">{error}</p>}{loading && <p className="state-card" role="status">Loading…</p>}
    {terminal && <section className="form-card"><h3>Terminal-reason distribution</h3><p>{terminal.from} – {terminal.to}</p><p>Terminal bookings: {terminal.terminalBookings} · Completed: {terminal.completed} · No-show: {terminal.noShow} · Reasoned: {terminal.reasoned} · Unreasoned: {terminal.unreasoned}</p><p>Operationally caused rate: {rate(terminal.operationallyCausedRate)}</p><table><thead><tr><th>Cause</th><th>Count</th><th>Share</th></tr></thead><tbody>{terminal.causes.map((item) => <tr key={item.cause}><td>{codeLabel(item.cause)}</td><td>{item.count}</td><td>{rate(item.share)}</td></tr>)}</tbody></table><div className="table-scroll"><table><thead><tr><th>Reason</th><th>Group</th><th>Cause</th><th>Count</th><th>Share</th></tr></thead><tbody>{terminal.reasons.map((item) => <tr key={item.reason}><td>{codeLabel(item.reason)}</td><td>{codeLabel(item.group)}</td><td>{codeLabel(item.cause)}</td><td>{item.count}</td><td>{rate(item.share)}</td></tr>)}</tbody></table></div></section>}
    {attendance && <><section className="form-card"><h3>Overall attendance</h3><p>{attendance.from} – {attendance.to}</p><AttendanceFigures figures={attendance.overall} /></section>{attendance.venues.length === 0 && <p className="state-card">No venues in this report.</p>}{attendance.venues.map((venue) => <section className="form-card" key={venue.venueId}><h3>{venue.venueName}</h3><AttendanceFigures figures={venue.attendance} /></section>)}</>}
  </section>;
}
