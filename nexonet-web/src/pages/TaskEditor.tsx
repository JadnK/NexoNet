import { useEffect, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { api, enc, type EnvironmentInfo, type JavaRuntime, type NodeView, type Task, type TemplateInfo } from "../api";
import { useCan } from "../auth";
import VersionPicker from "../components/VersionPicker";
import { Check, Field, Loading, Notice, PageHeader, useFeedback } from "../ui";

const EMPTY: Task = {
  name: "",
  environment: "PAPER",
  version: "",
  build: "latest",
  customJar: "",
  memoryMb: 2048,
  minOnline: 1,
  maxOnline: 3,
  maxPlayers: 50,
  startPort: 40000,
  staticServices: false,
  standalone: false,
  networkFeatures: true,
  enabled: true,
  maintenance: false,
  whitelist: false,
  fallback: false,
  fallbackPriority: 0,
  templates: [],
  jvmPreset: "aikar",
  jvmFlags: [],
  processArgs: [],
  javaRuntime: "auto",
  nodes: [],
  environmentVariables: {},
  persistentPaths: [],
  startOrder: 10,
  autoScale: { enabled: false, playerThreshold: 80, idleStopSeconds: 300 },
  autoRestart: { enabled: false, time: "04:00", zone: "Europe/Berlin", days: [1, 2, 3, 4, 5, 6, 7], warningSeconds: 60, message: "Geplanter Server-Neustart", movePlayers: false, backup: false },
};

function lines(value: string) {
  return value.split("\n").map((l) => l.trim()).filter(Boolean);
}

export default function TaskEditor() {
  const { name } = useParams();
  const creating = !name;
  const navigate = useNavigate();
  const [query] = useSearchParams();
  const { can } = useCan();
  const { toast, fail, confirm } = useFeedback();
  // A new task in a category (servers for friends …) starts apart from the network: no ranks, no network bans.
  const [task, setTask] = useState<Task | null>(
    creating ? { ...EMPTY, category: query.get("category") ?? "", networkFeatures: !query.get("category") } : null,
  );
  const [categories, setCategories] = useState<string[]>([]);
  const [environments, setEnvironments] = useState<EnvironmentInfo[]>([]);
  const [templates, setTemplates] = useState<TemplateInfo[]>([]);
  const [nodes, setNodes] = useState<NodeView[]>([]);
  const [java, setJava] = useState<JavaRuntime[]>([]);
  const [customJars, setCustomJars] = useState<string[]>([]);
  const [flags, setFlags] = useState("");
  const [args, setArgs] = useState("");
  const [env, setEnv] = useState("");
  const [kept, setKept] = useState("");
  const [allTasks, setAllTasks] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  // Each part of a task has its own right; any of them opens the editor. Whoever creates tasks sets everything.
  const mayBasics = creating || can("tasks.edit", name);
  const mayResources = creating || can("tasks.resources", name);
  const maySoftware = creating || can("tasks.software", name);
  const mayBuild = creating || can("tasks.build", name);
  const mayJava = creating || can("tasks.java", name);
  const mayAdvanced = creating || can("tasks.advanced", name);
  const mayCategory = creating || can("tasks.category", name) || can("tasks.manage");
  const editable = creating
    ? can("tasks.manage")
    : mayBasics || mayResources || maySoftware || mayBuild || mayJava || mayAdvanced || mayCategory;

  useEffect(() => {
    api.get<EnvironmentInfo[]>("/api/environments").then(setEnvironments).catch(() => undefined);
    api.get<TemplateInfo[]>("/api/templates").then(setTemplates).catch(() => undefined);
    api.get<NodeView[]>("/api/nodes").then(setNodes).catch(() => undefined);
    api.get<JavaRuntime[]>("/api/java").then(setJava).catch(() => undefined);
    api.get<string[]>("/api/software/custom").then(setCustomJars).catch(() => undefined);
    api
      .get<Task[]>("/api/tasks")
      .then((list) => {
        setAllTasks(list.map((t) => t.name));
        setCategories([...new Set(list.map((t) => t.category ?? "").filter(Boolean))].sort());
      })
      .catch(() => undefined);
    if (name) {
      api
        .get<Task>(`/api/tasks/${enc(name)}`)
        .then((t) => {
          setTask(t);
          setFlags(t.jvmFlags.join("\n"));
          setArgs(t.processArgs.join("\n"));
          setEnv(Object.entries(t.environmentVariables).map(([k, v]) => `${k}=${v}`).join("\n"));
          setKept((t.persistentPaths ?? []).join("\n"));
        })
        .catch((e) => setError(e.message));
    }
  }, [name]);

  useEffect(() => {
    if (task && query.get("section") === "restart") {
      document.getElementById("auto-restart")?.scrollIntoView({ behavior: "smooth" });
    }
  }, [task?.name, query]);

  if (!task) return error ? <Notice kind="error">{error}</Notice> : <Loading />;

  const set = <K extends keyof Task>(key: K, value: Task[K]) => setTask({ ...task, [key]: value });
  const envInfo = environments.find((e) => e.id === task.environment);
  const proxy = envInfo?.proxy ?? false;

  const changeEnvironment = (id: string) => {
    const info = environments.find((e) => e.id === id);
    const isProxy = info?.proxy ?? false;
    setTask({
      ...task,
      environment: id,
      version: id === "BUNGEECORD" ? "latest" : "",
      build: "latest",
      startPort: isProxy ? 25565 : task.startPort === 25565 ? 40000 : task.startPort,
      memoryMb: isProxy ? 512 : Math.max(task.memoryMb, 1024),
      jvmPreset: isProxy ? "velocity" : "aikar",
      maxPlayers: isProxy ? 500 : task.maxPlayers,
      startOrder: isProxy ? 0 : task.startOrder,
      fallback: isProxy ? false : task.fallback,
      standalone: isProxy ? false : task.standalone,
    });
  };

  const save = async () => {
    setSaving(true);
    setError(null);
    const environmentVariables: Record<string, string> = {};
    for (const line of lines(env)) {
      const eq = line.indexOf("=");
      if (eq > 0) environmentVariables[line.slice(0, eq).trim()] = line.slice(eq + 1).trim();
    }
    const body: Task = {
      ...task,
      templates: creating && task.templates.length === 0 ? [] : task.templates,
      jvmFlags: lines(flags),
      processArgs: lines(args),
      environmentVariables,
      persistentPaths: task.staticServices ? [] : lines(kept),
    };
    try {
      if (creating) {
        await api.post("/api/tasks", body);
        toast(`Task ${body.name} angelegt – der erste Service startet gleich`);
      } else {
        await api.put(`/api/tasks/${enc(task.name)}`, body);
        toast("Gespeichert. Gilt für neu gestartete Services.");
      }
      navigate(`/tasks/${enc(body.name)}`, { replace: true });
      if (creating) navigate("/tasks");
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setSaving(false);
    }
  };

  const remove = async () => {
    const ok = await confirm({
      title: `${task.name} löschen?`,
      text: "Alle Services dieses Tasks werden gestoppt. Die Templates bleiben erhalten.",
      confirm: "Task löschen",
      danger: true,
    });
    if (!ok) return;
    try {
      await api.del(`/api/tasks/${enc(task.name)}`);
      toast(`${task.name} gelöscht`);
      navigate("/tasks");
    } catch (e) {
      fail(e);
    }
  };

  const moveTemplate = (index: number, delta: number) => {
    const list = [...task.templates];
    const [item] = list.splice(index, 1);
    list.splice(index + delta, 0, item);
    set("templates", list);
  };

  const unusedTemplates = templates.filter((t) => !task.templates.includes(t.name));

  return (
    <>
      <PageHeader
        crumb={<Link to="/tasks">Tasks</Link>}
        title={creating ? "Neuer Task" : task.name}
        sub={creating ? "Lege fest, welche Art von Server NexoNet starten soll." : "Änderungen gelten für Services, die danach starten."}
        actions={
          <>
            {!creating && can("tasks.manage") && (
              <button className="btn danger" onClick={remove}>
                Löschen
              </button>
            )}
            {editable && (
              <button className="btn primary" onClick={save} disabled={saving}>
                {creating ? "Task anlegen" : "Speichern"}
              </button>
            )}
          </>
        }
      />
      {error && <Notice kind="error">{error}</Notice>}
      <fieldset disabled={!editable} style={{ border: 0, padding: 0, margin: 0 }}>
        <div className="form-block">
          <div className="explain">
            <h2>Software</h2>
            <p>NexoNet lädt die Server-Jar selbst herunter und prüft die Prüfsumme.</p>
          </div>
          <div className="fields">
            <div className="grid-2">
              <Field label="Name" hint={creating ? "Services heißen dann Name-1, Name-2 …" : "Fest – Services, Templates und Rechte hängen am Namen."}>
                <input value={task.name} disabled={!creating} onChange={(e) => set("name", e.target.value)} placeholder="Lobby" />
              </Field>
              <Field label="Art">
                <select value={task.environment} onChange={(e) => changeEnvironment(e.target.value)} disabled={!maySoftware}>
                  {environments.map((e) => (
                    <option key={e.id} value={e.id}>
                      {e.name}
                      {e.proxy ? " (Proxy)" : ""}
                    </option>
                  ))}
                </select>
              </Field>
              <Field label="Kategorie" hint="Leer = Netzwerk. Eine eigene Kategorie wie Freunde trennt die Server in der Übersicht.">
                <input
                  value={task.category ?? ""}
                  onChange={(e) => set("category", e.target.value.replace(/\s/g, ""))}
                  placeholder="Netzwerk"
                  list="task-categories"
                  maxLength={24}
                  disabled={!mayCategory}
                />
                <datalist id="task-categories">
                  {categories.map((c) => (
                    <option key={c} value={c} />
                  ))}
                </datalist>
              </Field>
            </div>
            {(!maySoftware || !mayBuild) && (
              <LockNote right={[!maySoftware && "tasks.software", !mayBuild && "tasks.build"].filter(Boolean).join(" bzw. ")} />
            )}
            {task.environment === "CUSTOM" ? (
              <Field label="Eigene Jar" hint="Hochladen unter Software & Java → Eigene Jars.">
                <select value={task.customJar} disabled={!maySoftware} onChange={(e) => setTask({ ...task, customJar: e.target.value, version: "custom" })}>
                  <option value="">Bitte wählen</option>
                  {customJars.map((j) => (
                    <option key={j}>{j}</option>
                  ))}
                </select>
              </Field>
            ) : (
              envInfo && (
                <VersionPicker
                  software={envInfo.software}
                  version={task.version}
                  build={task.build}
                  onChange={(version, build) => setTask({ ...task, version, build })}
                  lockVersion={!maySoftware}
                  lockBuild={!mayBuild}
                />
              )
            )}
          </div>
        </div>

        <div className="form-block">
          <div className="explain">
            <h2>Anzahl & Ressourcen</h2>
            <p>Der Auto-Scaler hält immer mindestens so viele Services online.</p>
          </div>
          <div className="fields">
            <Locked when={!mayResources} right="tasks.resources">
            <Field label={`Arbeitsspeicher: ${task.memoryMb} MB`}>
              <input type="range" min={256} max={16384} step={256} value={task.memoryMb} onChange={(e) => set("memoryMb", Number(e.target.value))} />
            </Field>
            <div className="grid-3">
              <Field label="Mindestens online">
                <input type="number" min={0} value={task.minOnline} onChange={(e) => set("minOnline", Number(e.target.value))} />
              </Field>
              <Field label="Höchstens" hint="-1 = unbegrenzt">
                <input type="number" min={-1} value={task.maxOnline} onChange={(e) => set("maxOnline", Number(e.target.value))} />
              </Field>
              <Field label="Spieler pro Service">
                <input type="number" min={1} value={task.maxPlayers} onChange={(e) => set("maxPlayers", Number(e.target.value))} />
              </Field>
            </div>
            <div className="grid-3">
              <Field label="Start-Port" hint="Erster freier Port ab hier">
                <input type="number" min={1024} max={65000} value={task.startPort} onChange={(e) => set("startPort", Number(e.target.value))} />
              </Field>
              <Field label="Startreihenfolge" hint="Kleinere Zahl startet zuerst">
                <input type="number" value={task.startOrder} onChange={(e) => set("startOrder", Number(e.target.value))} />
              </Field>
              <Field label="Nodes" hint="Leer = alle Nodes">
                <select
                  multiple
                  value={task.nodes}
                  onChange={(e) => set("nodes", Array.from(e.target.selectedOptions).map((o) => o.value))}
                  style={{ minHeight: 70 }}
                >
                  {nodes.map((n) => (
                    <option key={n.name}>{n.name}</option>
                  ))}
                </select>
              </Field>
            </div>
            <Check
              checked={task.autoScale.enabled}
              onChange={(v) => set("autoScale", { ...task.autoScale, enabled: v })}
              label="Automatisch skalieren"
              hint="Startet einen weiteren Service, wenn alle laufenden voll sind, und stoppt leere wieder."
            />
            {task.autoScale.enabled && (
              <div className="grid-2">
                <Field label={`Neuer Service ab ${task.autoScale.playerThreshold} % Auslastung`}>
                  <input
                    type="range"
                    min={10}
                    max={100}
                    step={5}
                    value={task.autoScale.playerThreshold}
                    onChange={(e) => set("autoScale", { ...task.autoScale, playerThreshold: Number(e.target.value) })}
                  />
                </Field>
                <Field label="Leere Services stoppen nach (Sekunden)" hint="0 = nie">
                  <input
                    type="number"
                    min={0}
                    value={task.autoScale.idleStopSeconds}
                    onChange={(e) => set("autoScale", { ...task.autoScale, idleStopSeconds: Number(e.target.value) })}
                  />
                </Field>
              </div>
            )}
            </Locked>
          </div>
        </div>

        <div className="form-block">
          <div className="explain">
            <h2 id="auto-restart">Automatischer Neustart</h2>
            <p>Startet laufende Services dieses Tasks zur gewählten Uhrzeit neu. Gestoppte Services bleiben aus.</p>
            <p>Bei dynamischen Services bleiben wie sonst nur die eingestellten dauerhaften Dateien erhalten.</p>
          </div>
          <div className="fields">
            <Locked when={!mayResources} right="tasks.resources">
              <Check checked={task.autoRestart.enabled} onChange={(v) => set("autoRestart", { ...task.autoRestart, enabled: v })}
                label="Automatischen Neustart aktivieren" />
              {task.autoRestart.enabled && <>
                <Check checked={!!task.autoRestart.backup} onChange={(v) => set("autoRestart", { ...task.autoRestart, backup: v })}
                  label="Beim Neustart ein Backup erstellen"
                  hint={task.staticServices
                    ? "Stoppt die Server, sichert jeden statischen Server dieses Tasks (die letzten fünf bleiben) und startet die vorher laufenden wieder. Schlägt das Backup fehl, starten sie trotzdem; der Fehler steht bei den Jobs und unter Backups."
                    : "Stoppt alle Services, sichert Konfiguration, Templates und dauerhafte Dateien aller Nodes und startet den Task danach wieder. Alle Nodes müssen verbunden sein. Schlägt das Backup fehl, startet der Task trotzdem; der Fehler steht bei den Jobs und unter Backups."} />
                <Check checked={!!task.autoRestart.movePlayers} onChange={(v) => set("autoRestart", { ...task.autoRestart, movePlayers: v })}
                  label="Spieler vor Neustart in andere Lobby verschieben"
                  hint="Nur für Server hinter einer aktuellen Proxy-Bridge. Der Neustart wartet kurz auf den Wechsel und läuft auch ohne freie Lobby oder bei Fehlern weiter. Proxy-Neustarts trennen Spieler weiterhin." />
                <div className="grid-2">
                  <Field label="Uhrzeit"><input type="time" value={task.autoRestart.time} onChange={(e) => set("autoRestart", { ...task.autoRestart, time: e.target.value })} /></Field>
                  <Field label="Zeitzone" hint="IANA-Name, z. B. Europe/Berlin"><input value={task.autoRestart.zone} onChange={(e) => set("autoRestart", { ...task.autoRestart, zone: e.target.value })} /></Field>
                  <Field label="Vorwarnung in Sekunden" hint="0 bis 120; 0 deaktiviert die Meldung"><input type="number" min={0} max={120} value={task.autoRestart.warningSeconds} onChange={(e) => set("autoRestart", { ...task.autoRestart, warningSeconds: Number(e.target.value) })} /></Field>
                  <Field label="Nachricht"><input maxLength={120} value={task.autoRestart.message} onChange={(e) => set("autoRestart", { ...task.autoRestart, message: e.target.value })} /></Field>
                </div>
                <div className="field"><span className="label">Wochentage</span>
                  {["Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag"].map((day, i) =>
                    <Check key={day} label={day} checked={task.autoRestart.days.includes(i + 1)}
                      onChange={(on) => set("autoRestart", { ...task.autoRestart, days: on ? [...task.autoRestart.days, i + 1] : task.autoRestart.days.filter((d) => d !== i + 1) })} />)}
                </div>
              </>}
            </Locked>
          </div>
        </div>

        <div className="form-block">
          <div className="explain">
            <h2>Verhalten</h2>
            <p>Wie die Services im Netzwerk auftreten.</p>
          </div>
          <div className="fields">
            {!mayBasics && <LockNote right="tasks.edit" what="Lobby, Wartung, Whitelist und Automatisch starten" />}
            {!proxy && (
              <>
                <Check
                  checked={task.fallback}
                  disabled={!mayBasics}
                  onChange={(v) => set("fallback", v)}
                  label="Lobby (Fallback)"
                  hint="Spieler landen beim Betreten und nach einem Kick auf diesen Servern. /hub führt hierher."
                />
                {task.fallback && (
                  <Field label="Lobby-Priorität" hint="Höhere Zahl wird bevorzugt">
                    <input type="number" value={task.fallbackPriority} disabled={!mayBasics} onChange={(e) => set("fallbackPriority", Number(e.target.value))} style={{ maxWidth: 160 }} />
                  </Field>
                )}
              </>
            )}
            <Check
              checked={task.networkFeatures !== false}
              onChange={(v) => set("networkFeatures", v)}
              disabled={!mayAdvanced}
              label="Netzwerk-Funktionen"
              hint={
                proxy
                  ? "Ränge, Bans und Mutes des Netzwerks und das Template global-proxy (z. B. LuckPerms)."
                  : "Ränge, Bans und Mutes des Netzwerks, das Template global-server und die NexoNet-Bridge. Aus für Server, die nicht zum Netzwerk gehören: Dann kommen weder Bridge noch LuckPerms drauf (vorhandene Jars werden beim Start entfernt), und das Panel zeigt für sie keine Spieler und keine TPS."
              }
            />
            <Check
              checked={task.staticServices}
              disabled={!mayAdvanced}
              onChange={(v) => set("staticServices", v)}
              label="Statische Services"
              hint="Dateien bleiben erhalten (z. B. Survival-Welten). Templates werden beim ersten Start kopiert; danach kommen nur fehlende Dateien und Plugin-Updates dazu. Ohne Haken startet jeder Service frisch aus den Templates."
            />
            {!proxy && (
              <Check
                checked={task.standalone}
                disabled={!mayAdvanced}
                onChange={(v) => setTask({ ...task, standalone: v, networkFeatures: creating && v ? false : task.networkFeatures })}
                label="Ohne Proxy erreichbar"
                hint="Eigener öffentlicher Port mit online-mode. Nur für Server, die nicht zum Netzwerk gehören."
              />
            )}
            <Check checked={task.maintenance} disabled={!mayBasics} onChange={(v) => set("maintenance", v)} label="Wartung" hint="Nur Spieler mit nexonet.maintenance.bypass kommen hinein." />
            {!proxy && (
              <Check
                checked={task.whitelist ?? false}
                disabled={!mayBasics}
                onChange={(v) => set("whitelist", v)}
                label="Whitelist"
                hint={
                  task.staticServices
                    ? "An = immer an. Aus = statische Server behalten ihre eigene Einstellung (/whitelist on|off), neue starten ohne."
                    : "Nur Spieler aus der whitelist.json kommen auf diese Server. NexoNet setzt das bei jedem Start."
                }
              />
            )}
            <Check checked={task.enabled} disabled={!mayBasics} onChange={(v) => set("enabled", v)} label="Automatisch starten" hint="Aus = der Auto-Scaler startet keine Services dieses Tasks." />
          </div>
        </div>

        <div className="form-block">
          <div className="explain">
            <h2>Templates</h2>
            <p>Werden in dieser Reihenfolge in jeden Service kopiert. Spätere überschreiben frühere.</p>
          </div>
          <fieldset disabled={!mayAdvanced} className="locked-area">
          {!mayAdvanced && <LockNote right="tasks.advanced" />}
          {task.staticServices ? (
            <div className="fields">
              <p className="muted">
                Statische Server haben kein eigenes Template. Du verwaltest sie direkt unter Services → Name → Dateien und
                Plugins – Welten, Configs und Plugins bleiben dort erhalten. Zum Ändern stoppst du den Server, er bleibt dann
                in der Liste, bis du ihn wieder startest.
              </p>
              <p className="muted small">
                Plugins aus {proxy ? "global-proxy" : "global-server"} (z. B. LuckPerms) kommen weiterhin dazu, wenn sie fehlen
                oder aktualisiert wurden.
              </p>
            </div>
          ) : (
          <div className="fields">
            {creating && task.templates.length === 0 && (
              <p className="muted small">
                Leer lassen: NexoNet nimmt automatisch {proxy ? "global-proxy" : "global-server"} und ein neues Template „{task.name || "Name"}“.
              </p>
            )}
            {task.templates.map((template, i) => (
              <div className="row" key={template}>
                <span className="mono" style={{ flex: 1 }}>
                  {i + 1}. <Link to={`/templates/${enc(template)}`}>{template}</Link>
                </span>
                <button className="btn ghost small" disabled={i === 0} onClick={() => moveTemplate(i, -1)} aria-label="Nach oben">
                  ↑
                </button>
                <button className="btn ghost small" disabled={i === task.templates.length - 1} onClick={() => moveTemplate(i, 1)} aria-label="Nach unten">
                  ↓
                </button>
                <button className="btn ghost small" onClick={() => set("templates", task.templates.filter((t) => t !== template))}>
                  Entfernen
                </button>
              </div>
            ))}
            {unusedTemplates.length > 0 && (
              <select
                value=""
                onChange={(e) => e.target.value && set("templates", [...task.templates, e.target.value])}
                style={{ maxWidth: 300 }}
              >
                <option value="">Template hinzufügen …</option>
                {unusedTemplates.map((t) => (
                  <option key={t.name}>{t.name}</option>
                ))}
              </select>
            )}
            <Field
              label="Dauerhafte Dateien und Ordner"
              hint="Ein Pfad pro Zeile, z. B. plugins/LuckPerms oder world. NexoNet sichert sie beim Stoppen und spielt sie beim nächsten Start wieder ein – sie haben Vorrang vor den Templates. Laufen mehrere Services gleichzeitig, gewinnt der, der zuletzt stoppt."
            >
              <textarea value={kept} onChange={(e) => setKept(e.target.value)} className="mono" rows={3} placeholder={"plugins/LuckPerms\nworld"} />
            </Field>
          </div>
          )}
          </fieldset>
        </div>

        {!creating && task.staticServices && <StaticData task={task.name} canDelete={can("tasks.manage")} />}

        <div className="form-block">
          <div className="explain">
            <h2>Plugin-API</h2>
            <p>
              Plugins auf den Servern dieses Tasks erreichen NexoNet mit <code>NexoNetApi.get()</code> – ohne Panel-Adresse
              oder Token. Lesen (Services, Tasks, Spieler) dürfen sie immer, ebenso Eigenschaften ihres eigenen Servers setzen.
            </p>
            <p>Alles andere gibst du hier frei, z. B. „Lobby darf BedWars-Server starten“. Plugins können diese Rechte nicht selbst ändern.</p>
          </div>
          <div className="fields">
            <Locked when={!mayAdvanced} right="tasks.advanced">
            <ApiGrants
              value={task.apiPermissions ?? []}
              onChange={(grants) => set("apiPermissions", grants)}
              tasks={allTasks.filter((t) => t !== task.name).concat(task.name ? [task.name] : [])}
            />
            <Check
              checked={!!task.databaseAccess}
              onChange={(c) => set("databaseAccess", c)}
              label="Datenbank-Zugang"
              hint="Server bekommen die Netzwerk-Datenbank (Panel → Datenbank): Platzhalter %nexonet_db_…% in Configs, Umgebungsvariablen und NexoNetApi.get().database()."
            />
            </Locked>
          </div>
        </div>

        <div className="form-block">
          <div className="explain">
            <h2>Java & Start</h2>
            <p>Für die meisten Server passen die Voreinstellungen.</p>
          </div>
          <div className="fields">
            <Locked when={!mayJava} right="tasks.java">
            <div className="grid-2">
              <Field label="Java" hint="Automatisch = kleinste passende Version, wird bei Bedarf heruntergeladen.">
                <select value={task.javaRuntime} onChange={(e) => set("javaRuntime", e.target.value)}>
                  <option value="auto">Automatisch</option>
                  {java.map((j) => (
                    <option key={j.id} value={j.id}>
                      Java {j.feature} ({j.version})
                    </option>
                  ))}
                </select>
              </Field>
              <Field label="JVM-Voreinstellung">
                <select value={task.jvmPreset} onChange={(e) => set("jvmPreset", e.target.value)}>
                  <option value="aikar">Aikar-Flags (Paper)</option>
                  <option value="velocity">Proxy-Flags</option>
                  <option value="none">Keine</option>
                </select>
              </Field>
            </div>
            <div className="grid-3">
              <Field label="Zusätzliche JVM-Flags" hint="Eine pro Zeile">
                <textarea value={flags} onChange={(e) => setFlags(e.target.value)} className="mono" />
              </Field>
              <Field label="Programm-Argumente" hint="Eine pro Zeile">
                <textarea value={args} onChange={(e) => setArgs(e.target.value)} className="mono" />
              </Field>
              <Field label="Umgebungsvariablen" hint="NAME=wert, eine pro Zeile">
                <textarea value={env} onChange={(e) => setEnv(e.target.value)} className="mono" />
              </Field>
            </div>
            </Locked>
          </div>
        </div>
      </fieldset>
    </>
  );
}

/** A part of the task form that the role may not change: shown, greyed out, with the missing right. */
function Locked({ when, right, children }: { when: boolean; right: string; children: React.ReactNode }) {
  return (
    <fieldset disabled={when} className="locked-area">
      {when && <LockNote right={right} />}
      {children}
    </fieldset>
  );
}

function LockNote({ right, what }: { right: string; what?: string }) {
  return (
    <p className="faint small" style={{ margin: "0 0 10px" }}>
      {what ? `${what}: nur ansehen` : "Nur ansehen"} – zum Ändern fehlt dir das Recht <code>{right}</code>.
    </p>
  );
}

/** Saved folders of static services – they survive stops, so they need an explicit way out. */
function StaticData({ task, canDelete }: { task: string; canDelete: boolean }) {
  const { toast, fail, confirm } = useFeedback();
  const [data, setData] = useState<Record<string, string>>({});

  const load = () =>
    api
      .get<Record<string, string>>(`/api/tasks/${enc(task)}/static`)
      .then(setData)
      .catch(() => undefined);

  useEffect(() => {
    load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [task]);

  const remove = async (service: string) => {
    const ok = await confirm({
      title: `Daten von ${service} löschen?`,
      text: "Welt, Plugin-Daten und alle anderen Dateien dieses Servers werden endgültig gelöscht. Der Service muss gestoppt sein.",
      confirm: "Endgültig löschen",
      danger: true,
    });
    if (!ok) return;
    try {
      await api.del(`/api/tasks/${enc(task)}/static/${enc(service)}`);
      toast(`Daten von ${service} gelöscht`);
      load();
    } catch (e) {
      fail(e);
    }
  };

  const entries = Object.entries(data);
  return (
    <div className="form-block">
      <div className="explain">
        <h2>Gespeicherte Daten</h2>
        <p>Statische Services behalten ihre Dateien. Hier löschst du sie, z. B. für eine neue Welt.</p>
      </div>
      <div className="fields">
        {entries.length === 0 ? (
          <p className="muted">Noch keine gespeicherten Server.</p>
        ) : (
          <div className="table-wrap">
            <table className="table">
              <tbody>
                {entries.map(([service, node]) => (
                  <tr key={service}>
                    <td className="name">{service}</td>
                    <td className="muted">auf {node}</td>
                    <td className="actions">
                      {canDelete && (
                        <button className="btn ghost small" onClick={() => remove(service)}>
                          Daten löschen
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}

const API_GRANTS: { key: string; label: string; scoped: boolean }[] = [
  { key: "services.power", label: "Services starten und stoppen", scoped: true },
  { key: "services.command", label: "Konsolenbefehle senden", scoped: true },
  { key: "services.console", label: "Konsole lesen", scoped: true },
  { key: "services.players", label: "Spieler verschieben und kicken", scoped: true },
  { key: "tasks.edit", label: "Task-Einstellungen und Wartung ändern", scoped: true },
  { key: "tasks.manage", label: "Tasks anlegen und löschen", scoped: false },
  { key: "players.punish", label: "Spieler bannen und muten", scoped: false },
];

/** Which panel rights the plugins of a task get – "nein", for all tasks, or only for some. */
function ApiGrants({ value, onChange, tasks }: { value: string[]; onChange: (grants: string[]) => void; tasks: string[] }) {
  const scopesOf = (key: string) => value.filter((g) => g === key || g.startsWith(key + "@"));
  const modeOf = (key: string) => {
    const scopes = scopesOf(key);
    if (scopes.includes(key)) return "all";
    return scopes.length ? "some" : "none";
  };
  const setGrants = (key: string, grants: string[]) => onChange([...value.filter((g) => g !== key && !g.startsWith(key + "@")), ...grants]);

  return (
    <div className="api-grants">
      {API_GRANTS.map(({ key, label, scoped }) => {
        const mode = modeOf(key);
        const chosen = scopesOf(key).filter((g) => g.includes("@")).map((g) => g.split("@")[1]);
        return (
          <div className="api-grant" key={key}>
            <div className="api-grant-head">
              <span>{label}</span>
              <select
                value={mode}
                onChange={(e) => {
                  const next = e.target.value;
                  setGrants(key, next === "all" ? [key] : next === "some" ? (tasks[0] ? [`${key}@${tasks[0]}`] : []) : []);
                }}
              >
                <option value="none">Nein</option>
                <option value="all">{scoped ? "Für alle Tasks" : "Ja"}</option>
                {scoped && <option value="some">Nur für bestimmte Tasks</option>}
              </select>
            </div>
            {scoped && mode === "some" && (
              <div className="chip-select">
                {tasks.map((t) => (
                  <label key={t} className={`chip${chosen.includes(t) ? " on" : ""}`}>
                    <input
                      type="checkbox"
                      checked={chosen.includes(t)}
                      onChange={(e) =>
                        setGrants(key, (e.target.checked ? [...chosen, t] : chosen.filter((c) => c !== t)).map((c) => `${key}@${c}`))
                      }
                    />
                    {t}
                  </label>
                ))}
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}
