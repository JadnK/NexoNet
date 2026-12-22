import { Link, useNavigate } from "react-router-dom";
import { api, enc, type Task } from "../api";
import { useCan } from "../auth";
import { useLiveEvents } from "../live";
import { mb } from "../format";
import { Empty, Lamp, PageHeader, useFeedback, useLoad } from "../ui";
import { ALL, CategoryTabs, useCategory } from "../components/Categories";

export default function Tasks() {
  const { data, reload } = useLoad(() => api.get<Task[]>("/api/tasks"));
  const { can } = useCan();
  const { toast, fail } = useFeedback();
  const navigate = useNavigate();
  const category = useCategory(data);
  const shown = (data ?? []).filter((t) => category.matches(t.name));
  const newTaskLink = category.categories.includes(category.value) ? `/tasks/new?category=${enc(category.value)}` : "/tasks/new";
  useLiveEvents("tasks", () => reload());
  useLiveEvents("services", () => reload());

  const toggle = async (task: Task, field: "maintenance" | "enabled") => {
    try {
      const value = !task[field];
      await api.post(`/api/tasks/${enc(task.name)}/${field}`, { enabled: value });
      toast(
        field === "maintenance"
          ? `${task.name}: Wartung ${value ? "an" : "aus"}`
          : `${task.name}: automatische Starts ${value ? "an" : "aus"}`,
      );
      reload();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        title="Tasks"
        sub="Ein Task beschreibt eine Art von Server: Software, Speicher, wie viele laufen sollen und welche Templates hineinkommen."
        actions={
          can("tasks.manage") && (
            <Link className="btn primary" to={newTaskLink}>
              Task anlegen
            </Link>
          )
        }
      />
      <p className="muted">Automatische Neustarts werden pro Task eingerichtet: Task öffnen und „Automatischer Neustart“ wählen.</p>
      <CategoryTabs category={category} />
      <div className="table-wrap">
        <table className="table" data-mh="2 5 6 7">
          <thead>
            <tr>
              <th>Task</th>
              <th>Software</th>
              <th className="right">Laufen</th>
              <th className="right">Min / Max</th>
              <th className="right">Speicher</th>
              <th className="right">Spieler</th>
              <th>Eigenschaften</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {shown.map((task) => (
              <tr key={task.name} className="clickable" onClick={() => navigate(`/tasks/${enc(task.name)}`)}>
                <td>
                  <span className="state">
                    <Lamp color={!task.enabled ? "off" : task.maintenance ? "yellow" : (task.servicesRunning ?? 0) > 0 ? "green" : "white"} />
                    <span className="name">{task.name}</span>
                  </span>
                  {category.value === ALL && task.category && <div className="faint small">{task.category}</div>}
                  {task.status && <div className="small" style={{ color: "var(--yellow)" }}>{task.status}</div>}
                </td>
                <td className="nowrap">
                  {task.environment.toLowerCase()} {task.version}
                </td>
                <td className="right">
                  {task.servicesRunning ?? 0}
                  <span className="faint"> / {task.servicesTotal ?? 0}</span>
                </td>
                <td className="right">
                  {task.minOnline} / {task.maxOnline === -1 ? "∞" : task.maxOnline}
                </td>
                <td className="right nowrap">{mb(task.memoryMb)}</td>
                <td className="right">{task.onlinePlayers ?? 0}</td>
                <td>
                  <span className="tags">
                    {task.fallback && <span className="tag green">Lobby</span>}
                    {task.maintenance && <span className="tag yellow">Wartung</span>}
                    {task.staticServices && <span className="tag">Statisch</span>}
                    {task.standalone && <span className="tag">Ohne Proxy</span>}
                    {task.autoScale.enabled && <span className="tag">Auto-Scale</span>}
                    {task.autoRestart?.enabled && <span className="tag">Geplanter Neustart</span>}
                    {!task.enabled && <span className="tag red">Pausiert</span>}
                  </span>
                </td>
                <td className="actions" onClick={(e) => e.stopPropagation()}>
                  {can("tasks.resources", task.name) && <Link className="btn ghost small" to={`/tasks/${enc(task.name)}?section=restart`}>Neustartplan</Link>}
                  {can("tasks.edit", task.name) && (
                    <>
                      <button className="btn ghost small" onClick={() => toggle(task, "maintenance")}>
                        {task.maintenance ? "Wartung beenden" : "Wartung"}
                      </button>
                      <button className="btn ghost small" onClick={() => toggle(task, "enabled")}>
                        {task.enabled ? "Pausieren" : "Fortsetzen"}
                      </button>
                    </>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {data && data.length === 0 && (
          <Empty
            title="Noch keine Tasks"
            action={
              can("tasks.manage") && (
                <Link className="btn primary" to={newTaskLink}>
                  Ersten Task anlegen
                </Link>
              )
            }
          >
            Fang mit einem Proxy (Velocity) und einer Lobby (Paper) an.
          </Empty>
        )}
      </div>
    </>
  );
}
