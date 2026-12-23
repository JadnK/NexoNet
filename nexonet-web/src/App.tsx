import { NavLink, Navigate, Route, Routes, useLocation } from "react-router-dom";
import { useEffect, useState, type ReactNode } from "react";
import { useAuth, useCan } from "./auth";
import { useLive, useLiveStatus } from "./live";
import type { Service } from "./api";
import { Lamp, SignalMark } from "./ui";
import Jobs from "./components/Jobs";
import UpdateDialog from "./components/UpdateDialog";
import Login from "./pages/Login";
import Setup from "./pages/Setup";
import Dashboard from "./pages/Dashboard";
import Services from "./pages/Services";
import ServiceDetail from "./pages/ServiceDetail";
import Players from "./pages/Players";
import Tasks from "./pages/Tasks";
import TaskEditor from "./pages/TaskEditor";
import Templates, { TemplateDetail } from "./pages/Templates";
import Software from "./pages/Software";
import Marketplace from "./pages/Marketplace";
import Nodes from "./pages/Nodes";
import Users from "./pages/Users";
import Ranks from "./pages/Ranks";
import Roles from "./pages/Roles";
import Audit from "./pages/Audit";
import Settings from "./pages/Settings";
import DatabasePage from "./pages/Database";
import DatabaseBrowse from "./pages/DatabaseBrowse";
import DatabaseTable from "./pages/DatabaseTable";
import Account from "./pages/Account";
import Backups from "./pages/Backups";
import DiscordPage from "./pages/Discord";


function Shell({ children }: { children: ReactNode }) {
  const { status, me, logout } = useAuth();
  const { canAny } = useCan();
  const services = useLive<Service[]>("services", []);
  const liveInfo = useLiveStatus();
  const location = useLocation();
  // On phones the navigation is a drawer; every page change closes it.
  const [menu, setMenu] = useState(false);
  useEffect(() => setMenu(false), [location.pathname]);
  useEffect(() => {
    if (!menu) return;
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && setMenu(false);
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [menu]);
  const connected = liveInfo.connected;
  const running = services.filter((s) => s.state === "RUNNING").length;
  const players = services.filter((s) => s.environment === "VELOCITY" || s.environment === "BUNGEECORD")
    .reduce((sum, s) => sum + s.onlinePlayers, 0);

  const link = (to: string, label: string, show = true, count?: number) =>
    show && (
      <NavLink to={to} end={to === "/"}>
        {label}
        {count !== undefined && <span className="count">{count}</span>}
      </NavLink>
    );

  return (
    <div className={`shell${menu ? " menu-open" : ""}`}>
      <div className="mobilebar">
        <button className="menu-button" aria-label="Menü öffnen" aria-expanded={menu} onClick={() => setMenu(true)}>
          <span />
          <span />
          <span />
        </button>
        <div className="brand-name">NexoNet</div>
        <span className="brand-net">{status?.networkName}</span>
      </div>
      <div className="drawer-backdrop" onClick={() => setMenu(false)} />
      <aside className="sidebar" aria-label="Navigation">
        <div className="brand">
          <SignalMark />
          <div>
            <div className="brand-name">NexoNet</div>
            <div className="brand-net">{status?.networkName}</div>
          </div>
        </div>
        <nav className="nav" aria-label="Hauptnavigation">
          <div className="nav-group">
            <div className="nav-group-title">Betrieb</div>
            {link("/", "Übersicht")}
            {link("/services", "Services", canAny("services.view"), services.length)}
            {link("/players", "Spieler", canAny("services.view"), players)}
            {link("/ranks", "Ränge", canAny("ranks.view"))}
          </div>
          <div className="nav-group">
            <div className="nav-group-title">Konfiguration</div>
            {link("/tasks", "Tasks", canAny("tasks.view"))}
            {link("/templates", "Templates", canAny("templates.view"))}
            {link("/software", "Software & Java", canAny("software.view"))}
            {link("/marketplace", "Plugins finden", canAny("marketplace.use"))}
          </div>
          <div className="nav-group">
            <div className="nav-group-title">System</div>
            {link("/nodes", "Nodes", canAny("nodes.view"))}
            {link("/users", "Benutzer", canAny("users.manage"))}
            {link("/roles", "Rollen", canAny("roles.manage"))}
            {link("/database", "Datenbank", canAny("database.manage"))}
            {link("/backups", "Backups", canAny("backup.manage"))}
            {link("/discord", "Discord", canAny("discord.manage"))}
            {link("/audit", "Protokoll", canAny("audit.view"))}
            {link("/settings", "Einstellungen", canAny("settings.manage"))}
          </div>
        </nav>
        <div className="sidebar-foot">
          <div className="who">
            <NavLink to="/account" style={{ color: "inherit" }}>
              <strong>{me?.username}</strong>
            </NavLink>
            <span>{me?.roles.map((r) => r.name).join(", ") || "Keine Rolle"}</span>
          </div>
          <button className="btn ghost small" onClick={logout}>
            Abmelden
          </button>
        </div>
      </aside>
      <div className="main">
        <header className="topbar">
          <span className="stat">
            <b>{players}</b> Spieler<span className="hide-mobile"> online</span>
          </span>
          <span className="stat">
            <b>{running}</b>
            <span className="hide-mobile"> von {services.length} Services laufen</span>
            <span className="only-mobile">/{services.length} Services</span>
          </span>
          <Jobs />
          <span className="stat" title={connected ? "Live-Verbindung steht" : liveInfo.hint}>
            <Lamp color={connected ? "green" : "yellow"} blink={!connected && !liveInfo.polling} />
            {connected ? "Live" : liveInfo.polling ? "Abfrage" : "Verbinde"}
          </span>
        </header>
        <main className="content">{children}</main>
        <UpdateDialog />
      </div>
    </div>
  );
}

export default function App() {
  const { status, me } = useAuth();
  const location = useLocation();

  if (!status) {
    return (
      <div className="auth">
        <p className="muted">Lade …</p>
      </div>
    );
  }
  if (status.setupRequired) {
    return location.pathname === "/setup" ? <Setup /> : <Navigate to="/setup" replace />;
  }
  if (location.pathname === "/reset-password") {
    return <Login />;
  }
  if (!status.authenticated || !me) {
    return <Login />;
  }
  if (me.require2fa && location.pathname !== "/account") {
    return <Navigate to="/account" replace />;
  }

  return (
    <Shell>
      <Routes>
        <Route path="/" element={<Dashboard />} />
        <Route path="/services" element={<Services />} />
        <Route path="/services/:name" element={<ServiceDetail />} />
        <Route path="/players" element={<Players />} />
        <Route path="/players/:uuid" element={<Players />} />
        <Route path="/ranks" element={<Ranks />} />
        <Route path="/tasks" element={<Tasks />} />
        <Route path="/tasks/new" element={<TaskEditor />} />
        <Route path="/tasks/:name" element={<TaskEditor />} />
        <Route path="/templates" element={<Templates />} />
        <Route path="/templates/:name" element={<TemplateDetail />} />
        <Route path="/software" element={<Software />} />
        <Route path="/marketplace" element={<Marketplace />} />
        <Route path="/nodes" element={<Nodes />} />
        <Route path="/users" element={<Users />} />
        <Route path="/roles" element={<Roles />} />
        <Route path="/audit" element={<Audit />} />
        <Route path="/settings" element={<Settings />} />
        <Route path="/database" element={<DatabasePage />} />
        <Route path="/database/:db" element={<DatabaseBrowse />} />
        <Route path="/database/:db/:table" element={<DatabaseTable />} />
        <Route path="/backups" element={<Backups />} />
        <Route path="/discord" element={<DiscordPage />} />
        <Route path="/account" element={<Account />} />
        <Route path="/setup" element={<Navigate to="/" replace />} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Routes>
    </Shell>
  );
}
