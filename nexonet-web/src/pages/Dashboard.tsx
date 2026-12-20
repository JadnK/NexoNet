import { useEffect } from "react";
import { Link } from "react-router-dom";
import { api, type AuditEntry, type NodeView, type Overview, type Service, type Task } from "../api";
import { useCan } from "../auth";
import { useLive, useLiveEvents } from "../live";
import { clock, duration, mb, num } from "../format";
import Gleisbild from "../components/Gleisbild";
import { ALL, CategoryTabs, NETWORK, useCategory } from "../components/Categories";
import { Bar, Lamp, Notice, PageHeader, useLoad } from "../ui";

export default function Dashboard() {
  const { canAny } = useCan();
  const overview = useLoad(() => api.get<Overview>("/api/overview"));
  const tasks = useLoad(() => api.get<Task[]>("/api/tasks"));
  const allServices = useLive<Service[]>("services", []);
  const category = useCategory(tasks.data);
  const services = allServices.filter((s) => category.matches(s.task));
  const shownTasks = (tasks.data ?? []).filter((t) => category.matches(t.name));
  const newTaskLink = category.categories.includes(category.value) ? `/tasks/new?category=${encodeURIComponent(category.value)}` : "/tasks/new";
  const nodes = useLive<NodeView[]>(canAny("nodes.view") ? "nodes" : null, []);
  const audit = useLoad(() => (canAny("audit.view") ? api.get<AuditEntry[]>("/api/audit?limit=12") : Promise.resolve([])));

  useLiveEvents(canAny("audit.view") ? "audit" : null, (entry) =>
    audit.setData((list) => [entry as AuditEntry, ...(list ?? [])].slice(0, 12)),
  );
  useLiveEvents("tasks", () => tasks.reload());

  useEffect(() => {
    const timer = setInterval(() => overview.reload(), 15000);
    return () => clearInterval(timer);
  }, [overview.reload]);

  const o = overview.data;
  // Players are counted on the proxies; a category without its own proxy (servers for friends) counts its servers.
  const proxies = services.filter((s) => s.environment === "VELOCITY" || s.environment === "BUNGEECORD");
  const counted = proxies.length > 0 || category.value === NETWORK || category.value === ALL ? proxies : services;
  const players = counted.reduce((sum, s) => sum + s.onlinePlayers, 0);
  const maxPlayers =
    category.value === NETWORK || category.value === ALL ? (o?.maxPlayers ?? 0) : counted.reduce((sum, s) => sum + s.maxPlayers, 0);
  const running = services.filter((s) => s.state === "RUNNING").length;
  const reserved = services.reduce((sum, s) => sum + s.memoryMb, 0);

  return (
    <>
      <PageHeader
        title={o?.network ?? "Übersicht"}
        sub={o ? `NexoNet ${o.version} · läuft seit ${duration(o.uptimeMs)} · ${o.proxyType === "VELOCITY" ? "Velocity" : "BungeeCord"}-Netzwerk` : undefined}
        actions={
          canAny("tasks.manage") && (
            <Link to={newTaskLink} className="btn primary">
              Task anlegen
            </Link>
          )
        }
      />

      {o?.warnings.map((w) => (
        <Notice key={w.id} kind={w.level === "info" ? "info" : undefined}>
          {w.text}
          {w.id === "eula" && canAny("settings.manage") && (
            <>
              {" "}
              <Link to="/settings">Zu den Einstellungen</Link>
            </>
          )}
          {w.id === "2fa" && (
            <>
              {" "}
              <Link to="/account">Jetzt einrichten</Link>
            </>
          )}
        </Notice>
      ))}

      <CategoryTabs category={category} />

      <section className="section">
        <div className="section-head">
          <h2>Gleisbild</h2>
          <span className="note">Klick auf einen Server öffnet Konsole und Dateien.</span>
        </div>
        <Gleisbild services={services} tasks={shownTasks} />
      </section>

      <section className="section">
        <div className="figures">
          <div className="figure">
            <div className="v">
              {num(players)}
              <span className="faint" style={{ fontSize: "1rem" }}> / {num(maxPlayers)}</span>
            </div>
            <div className="k">Spieler online</div>
          </div>
          <div className="figure">
            <div className="v">
              {running}
              <span className="faint" style={{ fontSize: "1rem" }}> / {services.length}</span>
            </div>
            <div className="k">Services laufen</div>
          </div>
          <div className="figure">
            <div className="v">{tasks.data ? shownTasks.length : (o?.tasks ?? "–")}</div>
            <div className="k">Tasks</div>
          </div>
          <div className="figure">
            <div className="v">{mb(reserved)}</div>
            <div className="k">Arbeitsspeicher vergeben{o ? ` von ${mb(o.nodes.maxMb)}` : ""}</div>
          </div>
        </div>
      </section>

      <div className="split">
        {canAny("nodes.view") && (
          <section className="section">
            <div className="section-head">
              <h2>Nodes</h2>
              <Link to="/nodes" className="note">
                Alle Nodes
              </Link>
            </div>
            <div className="table-wrap">
              <table className="table">
                <tbody>
                  {nodes.map((node) => (
                    <tr key={node.name}>
                      <td className="nowrap">
                        <span className="state">
                          <Lamp color={node.connected ? "green" : "red"} />
                          <strong>{node.name}</strong>
                        </span>
                      </td>
                      <td style={{ width: "30%" }}>
                        <div className="small muted">CPU {Math.round(node.stats.cpuLoad * 100)} %</div>
                        <Bar value={node.stats.cpuLoad} max={1} />
                      </td>
                      <td style={{ width: "30%" }}>
                        <div className="small muted">
                          RAM {mb(node.stats.reservedMb)} / {mb(node.stats.maxMemoryMb)}
                        </div>
                        <Bar value={node.stats.reservedMb} max={node.stats.maxMemoryMb} />
                      </td>
                      <td className="right muted small">{node.stats.services} Services</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </section>
        )}
        {canAny("audit.view") && (
          <section className="section">
            <div className="section-head">
              <h2>Zuletzt passiert</h2>
              <Link to="/audit" className="note">
                Ganzes Protokoll
              </Link>
            </div>
            <div className="panel">
              <div className="panel-body" style={{ padding: "6px 16px" }}>
                <ul className="feed">
                  {(audit.data ?? []).map((entry) => (
                    <li key={entry.id}>
                      <time>{clock(entry.ts)}</time>
                      <span>
                        <strong>{entry.username}</strong> <span className="muted">{entry.action}</span>{" "}
                        {entry.target}
                        {entry.details && <span className="faint"> · {entry.details.slice(0, 80)}</span>}
                      </span>
                    </li>
                  ))}
                  {audit.data?.length === 0 && <li className="muted">Noch nichts protokolliert.</li>}
                </ul>
              </div>
            </div>
          </section>
        )}
      </div>
    </>
  );
}
