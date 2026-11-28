import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { components } from "@e7gz/api-client";
import type { ApiClient } from "../../api";
import { apiErrorOf } from "../../api";
import { StoredText } from "../../components";
import { cairoTimeZone, localDateTimeToInstant } from "../../formatters";
import { useMessages } from "../../i18n";
import { createIdempotencyKey } from "../operations";
import { tournamentStyles as s } from "./styles";
import { tournamentErrorMessage } from "./tournamentText";

type Activity = components["schemas"]["Activity"];
type Resource = components["schemas"]["VenueResource"];
type CreateRequest = components["schemas"]["VenueTournamentCreateRequest"];

const activities: Activity[] = ["PLAYSTATION", "BILLIARDS", "PING_PONG"];

export function TournamentCreateScreen({ api, onCancel, onCreated }: { api: ApiClient; onCancel: () => void; onCreated: (id: string) => void }) {
  const messages = useMessages(); const t = messages.tournaments;
  const [resources, setResources] = useState<Resource[]>([]); const [resourceError, setResourceError] = useState(false); const [resourcesLoading, setResourcesLoading] = useState(true);
  const [activity, setActivity] = useState<Activity>("PLAYSTATION"); const [resourceIds, setResourceIds] = useState<string[]>([]);
  const [playMode, setPlayMode] = useState<"SINGLE" | "MULTIPLAYER">("SINGLE"); const [capacity, setCapacity] = useState("8");
  const [date, setDate] = useState(""); const [time, setTime] = useState(""); const [duration, setDuration] = useState("60");
  const [visibility, setVisibility] = useState<"PUBLIC" | "PRIVATE">("PUBLIC"); const [entryFee, setEntryFee] = useState(""); const [prize, setPrize] = useState("");
  const [submitting, setSubmitting] = useState(false); const [error, setError] = useState<string>();
  const retryKey = useRef<{ signature: string; key: string } | undefined>(undefined);

  const loadResources = useCallback(() => { setResourceError(false); setResourcesLoading(true); void api.GET("/api/v1/venue/resources").then((result) => {
    if (!result.data) { setResourceError(true); return; }
    setResources(result.data.data.filter((resource) => resource.baseState === "ACTIVE" && resource.operationalRestriction === "NONE"));
  }).catch(() => setResourceError(true)).finally(() => setResourcesLoading(false)); }, [api]);
  useEffect(() => { const timeout = window.setTimeout(loadResources, 0); return () => window.clearTimeout(timeout); }, [loadResources]);
  const eligible = useMemo(() => resources.filter((resource) => resource.activity === activity), [activity, resources]);

  const money = (value: string) => value.trim() ? { amount: Number(value).toFixed(2), currency: "EGP" as const } : null;
  const submit = () => {
    if (submitting) return;
    const startAt = localDateTimeToInstant(`${date}T${time}`, cairoTimeZone);
    const count = Number(capacity); const minutes = Number(duration);
    if (!startAt || resourceIds.length < 1 || resourceIds.length > 4 || !Number.isInteger(count) || count < 8 || count > 32 || minutes < 60 || minutes % 30 !== 0) { setError(t.form.required); return; }
    if ([entryFee, prize].some((value) => value.trim() && (!/^\d+(?:\.\d{1,2})?$/u.test(value) || Number(value) < 0))) { setError(t.form.invalidMoney); return; }
    const payload: CreateRequest = { activity, capacity: count, durationMinutes: minutes, resourceIds, startAt, visibility, entryFee: money(entryFee), prize: money(prize), ...(activity === "PLAYSTATION" ? { playMode } : {}) };
    const signature = JSON.stringify(payload); const key = retryKey.current?.signature === signature ? retryKey.current.key : createIdempotencyKey(); retryKey.current = { signature, key };
    setSubmitting(true); setError(undefined);
    void api.POST("/api/v1/venue/tournaments", { body: payload, params: { header: { "Idempotency-Key": key } } }).then((result) => {
      if (!result.data) { setError(tournamentErrorMessage(apiErrorOf(result.error).code, messages)); return; }
      onCreated(result.data.data.tournamentId);
    }).catch(() => setError(t.errors.network)).finally(() => setSubmitting(false));
  };

  return <section style={s.page}><header style={s.header}><div><h2 style={s.title}>{t.create}</h2><p>{t.form.intro}</p></div><button style={s.secondary} type="button" onClick={onCancel}>{t.form.cancel}</button></header>
    {resourceError ? <div role="alert"><p style={s.error}>{t.form.resourceLoadFailed}</p><button style={s.secondary} type="button" onClick={loadResources}>{t.retry}</button></div> : null}
    <div style={s.field}><span>{t.fields.activity}</span><div style={s.actions}>{activities.map((value) => <button key={value} style={{ ...s.secondary, ...(activity === value ? s.selected : {}) }} type="button" onClick={() => { setActivity(value); setResourceIds([]); }}>{t.activities[value]}</button>)}</div></div>
    <fieldset style={s.card}><legend>{t.fields.resources}</legend><p>{t.form.selectOneToFour}</p>{resourcesLoading ? <p role="status">{t.loading}</p> : eligible.length ? eligible.map((resource) => <label key={resource.id}><input checked={resourceIds.includes(resource.id)} type="checkbox" onChange={(event) => setResourceIds((current) => event.target.checked ? [...current, resource.id].slice(0, 4) : current.filter((id) => id !== resource.id))} /> <StoredText>{resource.name}</StoredText></label>) : <p>{t.form.noResources}</p>}</fieldset>
    {activity === "PLAYSTATION" ? <label style={s.field}><span>{t.fields.playMode}</span><select style={s.input} value={playMode} onChange={(event) => setPlayMode(event.target.value as typeof playMode)}><option value="SINGLE">{t.playModes.SINGLE}</option><option value="MULTIPLAYER">{t.playModes.MULTIPLAYER}</option></select></label> : null}
    <div style={s.grid}><label style={s.field}><span>{t.fields.capacity}</span><input style={s.input} type="number" min="8" max="32" step="1" value={capacity} onChange={(event) => setCapacity(event.target.value)} /></label><label style={s.field}><span>{t.fields.startAt}</span><input style={s.input} type="date" value={date} onChange={(event) => setDate(event.target.value)} /></label><label style={s.field}><span>{t.fields.startAt}</span><input style={s.input} type="time" value={time} onChange={(event) => setTime(event.target.value)} /></label><label style={s.field}><span>{t.fields.duration}</span><select style={s.input} value={duration} onChange={(event) => setDuration(event.target.value)}>{[60,90,120,150,180,210,240].map((value) => <option key={value} value={value}>{value} min</option>)}</select></label></div>
    <div style={s.field}><span>{t.fields.visibility}</span><div style={s.actions}>{(["PUBLIC","PRIVATE"] as const).map((value) => <button key={value} style={{ ...s.secondary, ...(visibility === value ? s.selected : {}) }} type="button" onClick={() => setVisibility(value)}>{t.visibility[value]}</button>)}</div></div>
    <div style={s.grid}><label style={s.field}><span>{t.fields.entryFee}</span><input style={s.input} inputMode="decimal" value={entryFee} onChange={(event) => setEntryFee(event.target.value)} /></label><label style={s.field}><span>{t.fields.prize}</span><input style={s.input} inputMode="decimal" value={prize} onChange={(event) => setPrize(event.target.value)} /></label></div>
    <p style={s.notice}>{t.detail.moneyNotice}</p>{error ? <p role="alert" style={s.error}>{error}</p> : null}<button disabled={submitting} style={s.button} type="button" onClick={submit}>{submitting ? t.form.submitting : t.form.submit}</button>
  </section>;
}
