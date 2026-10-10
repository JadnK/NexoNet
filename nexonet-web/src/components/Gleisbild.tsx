import { useNavigate } from "react-router-dom";
import type { Service, Task } from "../api";
import { stateInfo } from "../ui";

const LAMP: Record<string, string> = {
  green: "#4fb36a",
  yellow: "#e3b23c",
  red: "#d4523f",
  white: "#dde4e8",
  off: "#4a5458",
};

const ROW = 62;
const TOP = 34;
const BUS_X = 330;
const SERVICE_X = 486;
const SERVICE_W = 134;
const SERVICE_GAP = 12;

/**
 * Track diagram of the network: players enter on the left, pass the proxies and run onto the
 * main line, from which every task branches off. Each service is a signal box on its track.
 */
export default function Gleisbild({ services, tasks }: { services: Service[]; tasks: Task[] }) {
  const navigate = useNavigate();
  const proxies = services.filter((s) => s.environment === "VELOCITY" || s.environment === "BUNGEECORD");
  const backendTasks = tasks
    .filter((t) => t.environment !== "VELOCITY" && t.environment !== "BUNGEECORD")
    .sort((a, b) => Number(b.fallback) - Number(a.fallback) || a.startOrder - b.startOrder || a.name.localeCompare(b.name));
  const byTask = (task: string) =>
    services.filter((s) => s.task === task).sort((a, b) => a.name.localeCompare(b.name, "de", { numeric: true }));

  const branches = Math.max(1, backendTasks.length);
  const proxyRows = Math.max(1, proxies.length);
  const rows = Math.max(branches, proxyRows);
  const height = TOP * 2 + (rows - 1) * ROW;
  const widest = Math.max(1, ...backendTasks.map((t) => byTask(t.name).length));
  const width = Math.max(820, SERVICE_X + widest * (SERVICE_W + SERVICE_GAP) + 20);

  const branchY = (i: number) => TOP + (branches === 1 ? ((rows - 1) * ROW) / 2 : i * ((rows - 1) * ROW) / (branches - 1));
  const proxyY = (i: number) => TOP + (proxyRows === 1 ? ((rows - 1) * ROW) / 2 : i * ((rows - 1) * ROW) / (proxyRows - 1));
  const entryY = TOP + ((rows - 1) * ROW) / 2;
  const busTop = branchY(0);
  const busBottom = branchY(branches - 1);

  const box = (service: Service, x: number, y: number, w: number) => {
    const info = stateInfo(service.state);
    return (
      <g
        key={service.name}
        className="svc"
        transform={`translate(${x},${y - 18})`}
        onClick={() => navigate(`/services/${encodeURIComponent(service.name)}`)}
        role="link"
        tabIndex={0}
        onKeyDown={(e) => e.key === "Enter" && navigate(`/services/${encodeURIComponent(service.name)}`)}
        aria-label={`${service.name}: ${info.label}`}
      >
        <rect className="svc-box" width={w} height={36} rx={3} />
        <circle cx={14} cy={18} r={5} fill={LAMP[info.color]} />
        <text className="svc-name" x={26} y={15}>
          {service.name}
        </text>
        <text className="svc-meta" x={26} y={29}>
          {service.state === "RUNNING" ? `${service.onlinePlayers}/${service.maxPlayers} Spieler` : info.label}
        </text>
      </g>
    );
  };

  return (
    <div className="gleisbild">
      <svg width={width} height={height} viewBox={`0 0 ${width} ${height}`} role="img" aria-label="Gleisbild des Netzwerks">
        {/* entry */}
        <rect className="entry" x={14} y={entryY - 16} width={78} height={32} rx={16} />
        <text className="label" x={53} y={entryY + 5} textAnchor="middle">
          Spieler
        </text>

        {/* proxies */}
        {(proxies.length ? proxies : [null]).map((proxy, i) => {
          const y = proxyY(i);
          const dim = !proxy || proxy.state !== "RUNNING";
          return (
            <g key={proxy?.name ?? "none"}>
              <path className={`track${dim ? " dim" : ""}`} d={`M92,${entryY} L112,${entryY} L${132},${y} L150,${y}`} />
              <path className={`track${dim ? " dim" : ""}`} d={`M${150 + 146},${y} L${BUS_X - 14},${y} L${BUS_X},${Math.min(Math.max(y, busTop), busBottom)}`} />
              {proxy ? (
                box(proxy, 150, y, 146)
              ) : (
                <text className="sublabel" x={156} y={y + 4}>
                  kein Proxy aktiv
                </text>
              )}
            </g>
          );
        })}

        {/* main line */}
        <path className="track" d={`M${BUS_X},${busTop} L${BUS_X},${busBottom}`} />

        {/* branches */}
        {backendTasks.length === 0 && (
          <text className="sublabel" x={BUS_X + 20} y={branchY(0) + 4}>
            Noch keine Server-Tasks – lege unter Tasks einen an.
          </text>
        )}
        {backendTasks.map((task, i) => {
          const y = branchY(i);
          const list = byTask(task.name);
          const end = Math.max(SERVICE_X + 10, SERVICE_X + list.length * (SERVICE_W + SERVICE_GAP));
          return (
            <g key={task.name}>
              <path className={`track${list.length ? "" : " dim"}`} d={`M${BUS_X},${y} L${end},${y}`} />
              <text className="label" x={BUS_X + 16} y={y - 8}>
                {task.name}
              </text>
              <text className="sublabel" x={BUS_X + 16} y={y + 17}>
                {[task.fallback ? "Lobby" : null, task.maintenance ? "Wartung" : null, `${task.environment.toLowerCase()} ${task.version}`]
                  .filter(Boolean)
                  .join(" · ")}
              </text>
              {list.map((service, j) => box(service, SERVICE_X + j * (SERVICE_W + SERVICE_GAP), y, SERVICE_W))}
              {list.length === 0 && (
                <text className="sublabel" x={SERVICE_X} y={y - 6}>
                  {task.enabled ? "kein Service" : "deaktiviert"}
                </text>
              )}
            </g>
          );
        })}
      </svg>
    </div>
  );
}
