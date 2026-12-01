import { useEffect, useMemo, useState, type ReactNode } from "react";
import { BrowserRouter, NavLink, Navigate, Route, Routes } from "react-router-dom";
import { createAdminApiClient } from "../api";
import type { ConfigResult } from "../config";
import { AreaList } from "../features/areas/AreaList";
import { AlertsScreen } from "../features/alerts";
import { ActivityList } from "../features/activities/ActivityList";
import { AdminLoginScreen, createAdminSessionApi, type AdminSessionApi } from "../features/auth";
import { FeesScreen, GlobalRulesScreen } from "../features/configuration";
import { EmergenciesScreen } from "../features/emergencies";
import { OwnerReviewsScreen } from "../features/owner-review";
import { PointsScreen } from "../features/points";
import { ReferralsScreen } from "../features/referrals";
import { AttendanceCorrectionScreen } from "../features/trust";
import { TournamentAbuseAlertsScreen, TournamentDetailScreen, TournamentsScreen } from "../features/tournaments";
import { UserDetailScreen, UsersScreen } from "../features/users";
import { VerifiedPlayersScreen } from "../features/verified-players";
import { VenueAccountsScreen } from "../features/venue-accounts";
import { Onboarding } from "../features/venues/Onboarding";
import { VenueDetail } from "../features/venues/VenueDetail";
import { VenueList } from "../features/venues/VenueList";
import { messages as t } from "../i18n/messages";
import { ReviewsScreen, ReviewDetailScreen } from "../features/reviews/ReviewsScreen";
import { ReviewReportsScreen } from "../features/reviews/ReviewReportsScreen";
import { AccountDeletionRequestsScreen } from "../features/account-deletion/AccountDeletionRequestsScreen";
import { ReportsScreen } from "../features/reports/ReportsScreen";

const modules = [
  { path: "/", label: "dashboard", icon: "▦" },
  { path: "/areas", label: "areas", icon: "◇" },
  { path: "/venues", label: "venues", icon: "▱" },
  { path: "/venue-onboarding", label: "venueOnboarding", icon: "+" },
  { path: "/venue-accounts", label: "venueAccounts", icon: "⌁" },
  { path: "/activities", label: "activities", icon: "⌘" },
  { path: "/users", label: "users", icon: "♙" },
  { path: "/verified-players", label: "verifiedPlayers", icon: "✓" },
  { path: "/reviews", label: "reviewsModeration", icon: "☆" },
  { path: "/bookings", label: "globalBookings", icon: "□" },
  { path: "/no-shows", label: "noShowRecords", icon: "⌁" },
  { path: "/tournaments", label: "tournaments", icon: "♕" },
  { path: "/wallet", label: "wallet", icon: "▣" },
  { path: "/points", label: "points", icon: "⊙" },
  { path: "/referrals", label: "referrals", icon: "⌯" },
  { path: "/fees", label: "platformFees", icon: "▤" },
  { path: "/global-rules", label: "globalRules", icon: "⚙" },
  { path: "/notifications", label: "notifications", icon: "◉" },
  { path: "/search", label: "globalSearch", icon: "⌕" },
  { path: "/settings", label: "settings", icon: "⚙" },
] as const satisfies ReadonlyArray<{ path: string; label: keyof typeof t.modules; icon: string }>;

function ProtectedShell({
  accessToken,
  config,
  onAccessToken,
  onUnauthenticated,
  onLogout,
  loggingOut,
  session,
}: {
  accessToken: string;
  config: Extract<ConfigResult, { ok: true }>;
  onAccessToken: (accessToken: string) => void;
  onUnauthenticated: () => void;
  onLogout: () => void;
  loggingOut: boolean;
  session: AdminSessionApi;
}) {
  const api = useMemo(() => createAdminApiClient(
    config.config,
    () => accessToken,
    (request) => session.withRefresh(request, onAccessToken, onUnauthenticated),
  ), [accessToken, config, onAccessToken, onUnauthenticated, session]);

  return (
    <main className="admin-shell">
      <aside className="admin-sidebar">
        <div className="admin-brand">
          <span className="admin-brand-mark" aria-hidden="true">E7</span>
          <span className="admin-brand-copy"><strong>E7GZ PS</strong><small>Platform Admin</small></span>
        </div>
        <nav aria-label={t.navigationLabel} className="admin-navigation">
          {modules.map((module) => (
            <NavLink
              key={module.path}
              end={module.path === "/"}
              className={({ isActive }) => `admin-navigation-link${isActive ? " is-active" : ""}`}
              data-icon={module.icon}
              to={module.path}
            >
              <span>{t.modules[module.label]}</span>
            </NavLink>
          ))}
        </nav>
        <nav aria-label="Audit reporting" className="admin-navigation"><NavLink className={({ isActive }) => `admin-navigation-link${isActive ? " is-active" : ""}`} data-icon="▤" to="/reports">{t.modules.auditReports}</NavLink></nav>
      </aside>
      <div className="admin-workspace">
        <header className="admin-topbar">
          <div className="admin-topbar-spacer" />
          <nav aria-label={t.legal.navigation} className="admin-legal-links">
            <a href={config.config.termsUrl} rel="noreferrer" target="_blank">{t.legal.terms}</a>
            <a href={config.config.privacyPolicyUrl} rel="noreferrer" target="_blank">{t.legal.privacy}</a>
          </nav>
          <div className="admin-profile"><span className="admin-avatar">PA</span><span><strong>Platform Admin</strong><small>Administrator</small></span></div>
          <button className="button button--secondary" disabled={loggingOut} type="button" onClick={onLogout}>{loggingOut ? t.auth.loggingOut : t.auth.logout}</button>
        </header>
        <section className="admin-content">
          <Routes>
            {modules.map((module) => {
              let content: ReactNode = <section className="admin-page admin-placeholder"><div className="page-heading"><span className="page-eyebrow">Platform administration</span><h2>{t.modules[module.label]}</h2></div></section>;
              if (module.path === "/areas") content = <AreaList api={api} />;
              if (module.path === "/venues") content = <VenueList api={api} />;
              if (module.path === "/venue-onboarding") content = <Onboarding api={api} />;
              if (module.path === "/venue-accounts") content = <VenueAccountsScreen api={api} />;
              if (module.path === "/activities") content = <ActivityList api={api} />;
              if (module.path === "/users") content = <UsersScreen api={api} />;
              if (module.path === "/reviews") content = <ReviewsScreen api={api} />;
              if (module.path === "/verified-players") content = <VerifiedPlayersScreen api={api} />;
              if (module.path === "/no-shows") content = <AttendanceCorrectionScreen api={api} />;
              if (module.path === "/tournaments") content = <TournamentsScreen api={api} />;
              if (module.path === "/points") content = <PointsScreen api={api} />;
              if (module.path === "/referrals") content = <ReferralsScreen api={api} />;
              if (module.path === "/fees") content = <FeesScreen api={api} />;
              if (module.path === "/global-rules") content = <GlobalRulesScreen api={api} />;
              if (module.path === "/notifications") content = <AlertsScreen api={api} />;
              return <Route key={module.path} path={module.path} element={content} />;
            })}
            <Route path="/venues/:venueId" element={<VenueDetail api={api} />} />
            <Route path="/users/:userId" element={<UserDetailScreen api={api} />} />
            <Route path="/reviews/:reviewId" element={<ReviewDetailScreen api={api} />} />
            <Route path="/review-reports" element={<ReviewReportsScreen api={api} />} />
            <Route path="/account-deletion-requests" element={<AccountDeletionRequestsScreen api={api} />} />
            <Route path="/reports" element={<ReportsScreen api={api} />} />
            <Route path="/owner-reviews" element={<OwnerReviewsScreen api={api} />} />
            <Route path="/emergencies" element={<EmergenciesScreen api={api} />} />
            <Route path="/tournaments/abuse-alerts" element={<TournamentAbuseAlertsScreen api={api} />} />
            <Route path="/tournaments/:tournamentId" element={<TournamentDetailScreen api={api} />} />
            <Route path="*" element={<Navigate replace to="/" />} />
          </Routes>
        </section>
      </div>
    </main>
  );
}

export function App({ config }: { config: ConfigResult }) {
  const [accessToken, setAccessToken] = useState<string>();
  const [restoringSession, setRestoringSession] = useState(config.ok);
  const [loggingOut, setLoggingOut] = useState(false);
  const apiBaseUrl = config.ok ? config.config.apiBaseUrl : undefined;
  const session = useMemo(() => apiBaseUrl ? createAdminSessionApi(apiBaseUrl) : undefined, [apiBaseUrl]);

  useEffect(() => {
    if (!session) return undefined;
    let active = true;
    void session.refresh()
      .then((result) => {
        if (active && result.ok) setAccessToken(result.accessToken);
      })
      .catch(() => undefined)
      .finally(() => {
        if (active) setRestoringSession(false);
      });
    return () => { active = false; };
  }, [session]);

  const logout = async () => {
    if (!session) return;
    setLoggingOut(true);
    try {
      await session.logout();
    } finally {
      setAccessToken(undefined);
      setLoggingOut(false);
    }
  };

  return (
    <BrowserRouter>
      <div className="admin-frame">
        {!config.ok ? (
          <main className="admin-standalone">
            <h1>{t.appTitle}</h1>
            <p role="alert">
              {t.configMissing} <code>{config.missing.join(", ")}</code>
            </p>
          </main>
        ) : restoringSession ? (
          <main className="admin-standalone"><p role="status">{t.auth.restoring}</p></main>
        ) : !accessToken ? (
          <AdminLoginScreen apiBaseUrl={config.config.apiBaseUrl} onAuthenticated={setAccessToken} />
        ) : (
          <ProtectedShell
            accessToken={accessToken}
            config={config}
            onAccessToken={setAccessToken}
            onUnauthenticated={() => setAccessToken(undefined)}
            onLogout={() => void logout()}
            loggingOut={loggingOut}
            session={session!}
          />
        )}
      </div>
    </BrowserRouter>
  );
}
