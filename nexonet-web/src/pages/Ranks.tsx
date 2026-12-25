import { Fragment, useEffect, useMemo, useRef, useState } from "react";
import PlayerDialog, { OwnPermissionsTag, type PlayerRef } from "../components/PlayerDialog";
import {
  api,
  enc,
  type RankGroup,
  type RankImportResult,
  type RankMember,
  type RankNode,
  type RankPending,
  type RanksOverview,
} from "../api";
import { useCan } from "../auth";
import { dateTime, relTime } from "../format";
import { Check, Empty, Field, Loading, Modal, Notice, PageHeader, Tabs, useFeedback, useLoad } from "../ui";

const TASK = "nexonet-task";

/* ------------------------------------------------------------------ Minecraft colour codes */

const COLORS: Record<string, string> = {
  "0": "#000000", "1": "#0000aa", "2": "#00aa00", "3": "#00aaaa", "4": "#aa0000", "5": "#aa00aa", "6": "#ffaa00",
  "7": "#aaaaaa", "8": "#555555", "9": "#5555ff", a: "#55ff55", b: "#55ffff", c: "#ff5555", d: "#ff55ff",
  e: "#ffff55", f: "#ffffff",
};

/** Renders &-colour codes (and &#rrggbb) the way the chat shows them. */
export function LegacyText({ text }: { text: string }) {
  const parts: { text: string; color: string; bold: boolean; italic: boolean }[] = [];
  let color = "#ffffff";
  let bold = false;
  let italic = false;
  let buffer = "";
  const flush = () => {
    if (buffer) parts.push({ text: buffer, color, bold, italic });
    buffer = "";
  };
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if ((c === "&" || c === "§") && i + 1 < text.length) {
      const code = text[i + 1].toLowerCase();
      const hex = text.slice(i + 1, i + 8);
      if (/^#[0-9a-f]{6}$/i.test(hex)) {
        flush();
        color = hex;
        bold = italic = false;
        i += 7;
        continue;
      }
      if (COLORS[code]) {
        flush();
        color = COLORS[code];
        bold = italic = false;
        i++;
        continue;
      }
      if ("lor".includes(code)) {
        flush();
        if (code === "l") bold = true;
        if (code === "o") italic = true;
        if (code === "r") {
          color = "#ffffff";
          bold = italic = false;
        }
        i++;
        continue;
      }
      if ("kmn".includes(code)) {
        i++;
        continue;
      }
    }
    buffer += c;
  }
  flush();
  return (
    <span className="legacy-text">
      {parts.map((p, i) => (
        <span key={i} style={{ color: p.color, fontWeight: p.bold ? 700 : undefined, fontStyle: p.italic ? "italic" : undefined }}>
          {p.text}
        </span>
      ))}
    </span>
  );
}

/* ------------------------------------------------------------------ node helpers */

function plain(node: RankNode) {
  return Object.keys(node.contexts ?? {}).length === 0;
}

function metaValue(nodes: RankNode[], type: "prefix" | "suffix") {
  const node = nodes.find((n) => n.key.startsWith(type + ".") && plain(n) && n.value);
  if (!node) return "";
  const rest = node.key.slice(type.length + 1);
  const dot = rest.indexOf(".");
  return dot < 0 ? "" : rest.slice(dot + 1);
}

function weightOf(nodes: RankNode[]) {
  const node = nodes.find((n) => n.key.startsWith("weight.") && plain(n));
  return node ? node.key.slice(7) : "";
}

function displayNameOf(nodes: RankNode[]) {
  const node = nodes.find((n) => n.key.startsWith("displayname.") && plain(n));
  return node ? node.key.slice(12) : "";
}

function parentsOf(nodes: RankNode[]) {
  return nodes.filter((n) => n.key.startsWith("group.") && plain(n) && n.value && !n.expiry).map((n) => n.key.slice(6));
}

/** Nodes the editor shows as permission rows – everything except the fields above. */
function isRow(node: RankNode) {
  if (!plain(node)) return true;
  if (/^(prefix|suffix)\./.test(node.key) && node.value) return false;
  if (node.key.startsWith("weight.") || node.key.startsWith("displayname.")) return false;
  if (node.key.startsWith("group.") && node.value && !node.expiry) return false;
  return true;
}

function scopeOf(node: RankNode) {
  const keys = Object.keys(node.contexts ?? {});
  if (keys.length === 0) return "";
  if (keys.length === 1 && keys[0] === TASK) return node.contexts[TASK];
  return null; // a context the editor cannot show as a simple choice
}

function contextLabel(contexts: Record<string, string>) {
  return Object.entries(contexts)
    .map(([k, v]) => (k === TASK ? v : `${k}=${v}`))
    .join(", ");
}

function groupLabel(group: RankGroup) {
  return displayNameOf(group.nodes) || group.name;
}

/* ------------------------------------------------------------------ page */

type Tab = "ranks" | "players" | "game";

export default function Ranks() {
  const overview = useLoad(() => api.get<RanksOverview>("/api/ranks"));
  const { can } = useCan();
  const canManage = can("ranks.manage");
  const { toast, fail } = useFeedback();
  const [tab, setTab] = useState<Tab>("ranks");
  const [importFiles, setImportFiles] = useState<File[] | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);

  useEffect(() => {
    const timer = window.setInterval(() => overview.reload(), 10_000);
    return () => window.clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [overview.reload]);

  const data = overview.data;
  if (!data) return overview.error ? <Notice kind="error">{overview.error}</Notice> : <Loading />;

  const missing = data.servers.filter((s) => !s.luckperms);

  const installLuckPerms = async () => {
    try {
      const result = await api.post<{ template: string; skipped?: string }[]>("/api/ranks/luckperms/install");
      const started = result.filter((r) => !r.skipped).map((r) => r.template);
      toast(
        started.length
          ? `LuckPerms wird in ${started.join(" und ")} gelegt – danach die Server neu starten`
          : "LuckPerms liegt schon in beiden globalen Templates – starte die Server neu",
      );
    } catch (e) {
      fail(e);
    }
  };

  const setNetworkDb = async (on: boolean) => {
    try {
      await api.post("/api/ranks/settings", { luckpermsNetworkDb: on });
      toast(on ? "LuckPerms nutzt ab dem nächsten Neustart die Netzwerk-Datenbank" : "NexoNet lässt die LuckPerms-Speicher wieder in Ruhe");
      overview.reload();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <>
      <PageHeader
        title="Ränge"
        sub="Ränge und Rechte im Spiel. NexoNet verteilt sie über LuckPerms auf alle Server und Proxies."
        actions={
          <>
            <a className="btn ghost" href="/api/ranks/export.yml" download>
              Als YAML exportieren
            </a>
            {canManage && (
              <button className="btn ghost" onClick={() => fileInput.current?.click()}>
                YAML hochladen
              </button>
            )}
            {canManage && (missing.length > 0 || data.servers.length === 0) && (
              <button className="btn" onClick={installLuckPerms}>
                LuckPerms installieren
              </button>
            )}
          </>
        }
      />
      <input
        ref={fileInput}
        type="file"
        accept=".yml,.yaml"
        multiple
        hidden
        onChange={(e) => {
          const files = Array.from(e.target.files ?? []);
          e.target.value = "";
          if (files.length) setImportFiles(files);
        }}
      />
      {importFiles && (
        <ImportDialog
          files={importFiles}
          onClose={() => setImportFiles(null)}
          onDone={() => {
            setImportFiles(null);
            overview.reload();
          }}
        />
      )}

      {data.servers.length === 0 ? (
        <p className="muted small" style={{ marginBottom: 12 }}>
          Gerade läuft kein Server. Ränge werden verteilt, sobald einer startet.
        </p>
      ) : missing.length > 0 ? (
        <Notice>
          Auf {missing.length === data.servers.length ? "keinem Server" : `${missing.length} von ${data.servers.length} Servern`} läuft
          LuckPerms ({missing.map((s) => s.name).join(", ")}). „LuckPerms installieren“ legt es in die globalen Templates
          – danach die Server neu starten.
        </Notice>
      ) : (
        <p className="muted small" style={{ marginBottom: 12 }}>
          {data.servers.length === 1 ? `LuckPerms läuft auf ${data.servers[0].name}.` : `LuckPerms läuft auf allen ${data.servers.length} Servern und Proxies.`}
        </p>
      )}

      {canManage && (
        <div style={{ marginBottom: 14 }}>
          <Check
            checked={data.luckpermsNetworkDb}
            disabled={!data.networkDb && !data.luckpermsNetworkDb}
            onChange={setNetworkDb}
            label="LuckPerms auf allen Servern in der Netzwerk-Datenbank speichern"
            hint={
              data.networkDb
                ? "Vor jedem Start setzt NexoNet storage-method und data: in der LuckPerms-config.yml auf die Netzwerk-Datenbank. Greift beim nächsten Neustart."
                : "Erst unter Datenbank eine Netzwerk-Datenbank einrichten."
            }
          />
        </div>
      )}

      <Tabs<Tab>
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "ranks", label: `Ränge (${data.groups.length})` },
          { id: "players", label: `Spieler (${data.users.length})` },
          { id: "game", label: data.pending.length ? `Aus dem Spiel (${data.pending.length})` : "Aus dem Spiel" },
        ]}
      />

      {tab === "ranks" && <RankTab data={data} canManage={canManage} reload={overview.reload} />}
      {tab === "players" && <PlayerTab data={data} canManage={canManage} reload={overview.reload} />}
      {tab === "game" && <GameTab data={data} canManage={canManage} reload={overview.reload} />}
    </>
  );
}

/* ------------------------------------------------------------------ import */

const ACTION_LABEL: Record<string, string> = { create: "Neu", update: "Ändert sich", unchanged: "Gleich", error: "Fehler" };

function ImportDialog({ files, onClose, onDone }: { files: File[]; onClose: () => void; onDone: () => void }) {
  const { toast, fail } = useFeedback();
  const [mode, setMode] = useState<"merge" | "replace">("merge");
  const [preview, setPreview] = useState<RankImportResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let current = true;
    setPreview(null);
    setError(null);
    api
      .upload<RankImportResult>(`/api/ranks/import?dryRun=true&mode=${mode}`, files)
      .then((r) => current && setPreview(r))
      .catch((e) => current && setError(e instanceof Error ? e.message : String(e)));
    return () => {
      current = false;
    };
  }, [files, mode]);

  const changes = preview?.ranks.filter((r) => r.action === "create" || r.action === "update") ?? [];

  const apply = async () => {
    setBusy(true);
    try {
      const result = await api.upload<RankImportResult>(`/api/ranks/import?dryRun=false&mode=${mode}`, files);
      const done = result.ranks.filter((r) => r.action === "create" || r.action === "update").length;
      toast(`${done} ${done === 1 ? "Rang" : "Ränge"} übernommen – wird auf alle Server verteilt`);
      onDone();
    } catch (e) {
      fail(e);
      setBusy(false);
    }
  };

  return (
    <Modal
      wide
      title={files.length === 1 ? `${files[0].name} hochladen` : `${files.length} Dateien hochladen`}
      onClose={onClose}
      footer={
        <>
          <button className="btn ghost" onClick={onClose}>
            Abbrechen
          </button>
          <button className="btn" disabled={busy || !changes.length} onClick={apply}>
            {changes.length ? `${changes.length} ${changes.length === 1 ? "Rang" : "Ränge"} übernehmen` : "Nichts zu übernehmen"}
          </button>
        </>
      }
    >
      <p className="muted small" style={{ marginTop: 0 }}>
        Einzelne Ränge wie owner.yml (Name = Dateiname), LuckPerms-Gruppen (groups/*.yml) oder eine Rangliste mit ranks:.
        Mehrere Dateien gehen auf einmal. Danach gehen die Ränge an alle laufenden Server und Proxies.
      </p>
      <div className="row" style={{ marginBottom: 12 }}>
        <label className="check">
          <input type="radio" checked={mode === "merge"} onChange={() => setMode("merge")} />
          <span>
            Zusammenführen
            <span className="hint">Vorhandene Rechte bleiben, die Datei ergänzt sie.</span>
          </span>
        </label>
        <label className="check">
          <input type="radio" checked={mode === "replace"} onChange={() => setMode("replace")} />
          <span>
            Ersetzen
            <span className="hint">Jeder Rang aus der Datei bekommt genau ihren Stand.</span>
          </span>
        </label>
      </div>

      {error && <Notice kind="error">{error}</Notice>}
      {!preview && !error && <Loading />}
      {preview && (
        <>
          {preview.fileErrors.map((f) => (
            <Notice kind="error" key={f.file}>
              {f.error}
            </Notice>
          ))}
          {preview.ranks.length > 0 && (
            <div className="table-wrap">
              <table className="table">
                <thead>
                  <tr>
                    <th>Rang</th>
                    <th>Was passiert</th>
                    <th>Einträge</th>
                  </tr>
                </thead>
                <tbody>
                  {preview.ranks.map((r) => (
                    <tr key={r.name + r.source}>
                      <td>
                        <strong>{r.name}</strong>
                        {files.length > 1 && <div className="muted small">{r.source}</div>}
                      </td>
                      <td>
                        <span className={`tag ${r.action === "create" ? "green" : r.action === "update" ? "yellow" : r.action === "error" ? "red" : ""}`}>
                          {ACTION_LABEL[r.action]}
                        </span>
                        {r.action === "update" && (
                          <span className="muted small" style={{ marginLeft: 8 }}>
                            +{r.added}
                            {r.removed > 0 && ` / −${r.removed}`}
                          </span>
                        )}
                        {r.error && <div className="small" style={{ color: "#f0a597" }}>{r.error}</div>}
                        {r.warnings.map((w, i) => (
                          <div className="muted small" key={i}>
                            {w}
                          </div>
                        ))}
                      </td>
                      <td>{r.action === "error" ? "–" : r.nodes}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </Modal>
  );
}

/* ------------------------------------------------------------------ ranks */

function RankTab({ data, canManage, reload }: { data: RanksOverview; canManage: boolean; reload: () => void }) {
  const [selected, setSelected] = useState<string | null>(data.groups[0]?.name ?? null);
  const group = data.groups.find((g) => g.name === selected) ?? null;

  return (
    <div className="split" style={{ gridTemplateColumns: "minmax(220px, 0.55fr) minmax(0, 1.45fr)" }}>
      <div>
        <div className="table-wrap" style={{ alignSelf: "start" }}>
          <table className="table">
            <tbody>
              {data.groups.map((g) => (
                <tr
                  key={g.name}
                  className="clickable"
                  onClick={() => setSelected(g.name)}
                  style={selected === g.name ? { background: "var(--raise)" } : undefined}
                >
                  <td>
                    <div className="rank-name">
                      {metaValue(g.nodes, "prefix") && <LegacyText text={metaValue(g.nodes, "prefix")} />}
                      <span className="name">{groupLabel(g)}</span>
                    </div>
                    <div className="muted small">
                      {g.name !== groupLabel(g) && <span className="mono">{g.name} · </span>}
                      Gewicht {weightOf(g.nodes) || "0"} · {g.nodes.filter(isRow).length === 1 ? "1 Recht" : `${g.nodes.filter(isRow).length} Rechte`}
                      {parentsOf(g.nodes).length > 0 && ` · erbt ${parentsOf(g.nodes).join(", ")}`}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {canManage && (
          <button className="btn" style={{ marginTop: 10 }} onClick={() => setSelected("")}>
            Rang anlegen
          </button>
        )}
      </div>
      <div>
        {selected === "" ? (
          <GroupEditor
            key="new"
            group={null}
            data={data}
            canManage={canManage}
            onSaved={(name) => {
              reload();
              setSelected(name);
            }}
            onDeleted={() => undefined}
          />
        ) : group ? (
          <GroupEditor
            key={group.name}
            group={group}
            data={data}
            canManage={canManage}
            onSaved={() => reload()}
            onDeleted={() => {
              reload();
              setSelected(null);
            }}
          />
        ) : (
          <p className="muted">Wähle links einen Rang aus.</p>
        )}
      </div>
    </div>
  );
}

interface Row {
  key: string;
  value: boolean;
  contexts: Record<string, string>;
  expiry?: number | null;
}

function GroupEditor({
  group,
  data,
  canManage,
  onSaved,
  onDeleted,
}: {
  group: RankGroup | null;
  data: RanksOverview;
  canManage: boolean;
  onSaved: (name: string) => void;
  onDeleted: () => void;
}) {
  const { toast, fail, confirm } = useFeedback();
  const nodes = group?.nodes ?? [];
  const [name, setName] = useState(group?.name ?? "");
  const [displayName, setDisplayName] = useState(displayNameOf(nodes));
  const [prefix, setPrefix] = useState(metaValue(nodes, "prefix"));
  const [suffix, setSuffix] = useState(metaValue(nodes, "suffix"));
  const [weight, setWeight] = useState(weightOf(nodes));
  const [parents, setParents] = useState<string[]>(parentsOf(nodes));
  const [rows, setRows] = useState<Row[]>(nodes.filter(isRow).map((n) => ({ ...n, contexts: { ...(n.contexts ?? {}) } })));
  const [filter, setFilter] = useState("");
  const [bulk, setBulk] = useState(false);
  const [bulkText, setBulkText] = useState("");

  const others = data.groups.filter((g) => g.name !== group?.name);
  const known = useLoad(() => api.get<string[]>("/api/ranks/permissions"));
  const tasks = data.tasks;

  const build = (): RankNode[] => {
    const result: RankNode[] = [];
    const w = weight.trim();
    const priority = /^\d+$/.test(w) ? w : "100";
    if (/^\d+$/.test(w)) result.push({ key: `weight.${w}`, value: true, contexts: {} });
    if (displayName.trim()) result.push({ key: `displayname.${displayName.trim()}`, value: true, contexts: {} });
    if (prefix) result.push({ key: `prefix.${priority}.${prefix}`, value: true, contexts: {} });
    if (suffix) result.push({ key: `suffix.${priority}.${suffix}`, value: true, contexts: {} });
    parents.forEach((p) => result.push({ key: `group.${p}`, value: true, contexts: {} }));
    rows.filter((r) => r.key.trim()).forEach((r) => result.push({ ...r, key: r.key.trim() }));
    return result;
  };

  const save = async () => {
    const target = (group?.name ?? name).trim().toLowerCase();
    if (!target) {
      fail(new Error("Gib dem Rang einen Namen"));
      return;
    }
    try {
      await api.put(`/api/ranks/groups/${enc(target)}`, { nodes: build() });
      toast(`Rang ${target} gespeichert – wird auf alle Server verteilt`);
      onSaved(target);
    } catch (e) {
      fail(e);
    }
  };

  const remove = async () => {
    if (!group) return;
    const ok = await confirm({
      title: `Rang ${group.name} löschen?`,
      text: "Spieler mit diesem Rang fallen auf ihre übrigen Ränge zurück. Ränge, die von ihm erben, verlieren diese Vererbung.",
      confirm: "Löschen",
      danger: true,
    });
    if (!ok) return;
    try {
      await api.del(`/api/ranks/groups/${enc(group.name)}`);
      toast(`Rang ${group.name} gelöscht`);
      onDeleted();
    } catch (e) {
      fail(e);
    }
  };

  const addBulk = () => {
    const added: Row[] = [];
    for (const line of bulkText.split(/\r?\n/)) {
      const text = line.trim();
      if (!text) continue;
      const negated = text.startsWith("-");
      const key = negated ? text.slice(1).trim() : text;
      if (key && !rows.some((r) => r.key === key && scopeOf(r) === "")) added.push({ key, value: !negated, contexts: {} });
    }
    setRows([...rows, ...added]);
    setBulk(false);
    setBulkText("");
  };

  const visibleRows = rows
    .map((row, index) => ({ row, index }))
    .filter(({ row }) => !filter || row.key.toLowerCase().includes(filter.toLowerCase()));

  const setRow = (index: number, patch: Partial<Row>) => setRows(rows.map((r, i) => (i === index ? { ...r, ...patch } : r)));

  return (
    <div className="panel">
      <fieldset disabled={!canManage} className="panel-body" style={{ display: "flex", flexDirection: "column", gap: 16, border: 0, margin: 0 }}>
        <div className="grid-3" style={{ gridTemplateColumns: "1fr 1fr 110px" }}>
          <Field label="Name" hint={group ? "Wird in LuckPerms als Gruppenname benutzt" : "a–z, 0–9, _ und -"}>
            <input value={name} onChange={(e) => setName(e.target.value.toLowerCase())} disabled={!!group} placeholder="vip" />
          </Field>
          <Field label="Anzeigename" hint="Optional, z. B. für Tablisten-Plugins">
            <input value={displayName} onChange={(e) => setDisplayName(e.target.value)} placeholder="VIP" />
          </Field>
          <Field label="Gewicht" hint="Höher = wichtiger">
            <input value={weight} onChange={(e) => setWeight(e.target.value.replace(/[^0-9]/g, ""))} inputMode="numeric" placeholder="10" />
          </Field>
        </div>
        <div className="grid-2">
          <Field label="Prefix" hint="Mit &-Farbcodes, z. B. &6[VIP] ">
            <input value={prefix} onChange={(e) => setPrefix(e.target.value)} className="mono" />
          </Field>
          <Field label="Suffix">
            <input value={suffix} onChange={(e) => setSuffix(e.target.value)} className="mono" />
          </Field>
        </div>
        {(prefix || suffix) && (
          <div className="chat-preview">
            <LegacyText text={prefix} />
            <span style={{ color: "#fff" }}>Spieler</span>
            <LegacyText text={suffix} />
            <span style={{ color: "#aaa" }}>: Hallo!</span>
          </div>
        )}

        <div className="field">
          <span className="label">Erbt von</span>
          {others.length === 0 ? (
            <span className="hint">Es gibt noch keine anderen Ränge.</span>
          ) : (
            <div className="chip-select">
              {others.map((g) => (
                <label key={g.name} className={`chip${parents.includes(g.name) ? " on" : ""}`}>
                  <input
                    type="checkbox"
                    checked={parents.includes(g.name)}
                    onChange={(e) => setParents(e.target.checked ? [...parents, g.name] : parents.filter((p) => p !== g.name))}
                  />
                  {groupLabel(g)}
                </label>
              ))}
            </div>
          )}
          <span className="hint">Der Rang bekommt alle Rechte der gewählten Ränge.</span>
        </div>

        <div className="field">
          <div className="row">
            <span className="label" style={{ marginRight: "auto" }}>
              Rechte ({rows.length})
            </span>
            {rows.length > 8 && (
              <input placeholder="Rechte filtern" value={filter} onChange={(e) => setFilter(e.target.value)} style={{ maxWidth: 220 }} />
            )}
          </div>
          {rows.length === 0 ? (
            <p className="muted small">Noch keine Rechte. Füge welche hinzu oder lass den Rang nur erben.</p>
          ) : (
            <div className="table-wrap">
              <table className="table perm-table">
                <thead>
                  <tr>
                    <th>Berechtigung</th>
                    <th style={{ width: 120 }}>Wert</th>
                    <th style={{ width: 170 }}>Gilt auf</th>
                    <th style={{ width: 40 }} />
                  </tr>
                </thead>
                <tbody>
                  {visibleRows.map(({ row, index }) => {
                    const scope = scopeOf(row);
                    return (
                      <tr key={index}>
                        <td>
                          <input
                            className="mono"
                            value={row.key}
                            list="known-permissions"
                            onChange={(e) => setRow(index, { key: e.target.value })}
                            placeholder="z. B. essentials.fly"
                          />
                          {row.expiry ? <div className="faint small">läuft ab {dateTime(row.expiry * 1000)}</div> : null}
                        </td>
                        <td>
                          <select value={row.value ? "1" : "0"} onChange={(e) => setRow(index, { value: e.target.value === "1" })}>
                            <option value="1">Erlaubt</option>
                            <option value="0">Verboten</option>
                          </select>
                        </td>
                        <td>
                          {scope === null ? (
                            <span className="small muted" title="Eigener LuckPerms-Kontext">
                              {contextLabel(row.contexts)}
                            </span>
                          ) : (
                            <select
                              value={tasks.find((t) => t.name.toLowerCase() === scope.toLowerCase())?.name ?? scope}
                              onChange={(e) => setRow(index, { contexts: e.target.value ? { [TASK]: e.target.value } : {} })}
                            >
                              <option value="">Überall</option>
                              {tasks.map((t) => (
                                <option key={t.name} value={t.name}>
                                  Nur {t.name}
                                  {t.proxy ? " (Proxy)" : ""}
                                </option>
                              ))}
                              {scope && !tasks.some((t) => t.name.toLowerCase() === scope.toLowerCase()) && <option value={scope}>Nur {scope}</option>}
                            </select>
                          )}
                        </td>
                        <td>
                          <button className="btn ghost small icon" onClick={() => setRows(rows.filter((_, i) => i !== index))} aria-label="Entfernen">
                            ✕
                          </button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
          <datalist id="known-permissions">
            {(known.data ?? []).map((permission) => (
              <option key={permission} value={permission} />
            ))}
          </datalist>
          {canManage && (
            <div className="row" style={{ marginTop: 8 }}>
              <button className="btn small" onClick={() => setRows([...rows, { key: "", value: true, contexts: {} }])}>
                Recht hinzufügen
              </button>
              <button className="btn small ghost" onClick={() => setBulk(true)}>
                Mehrere einfügen
              </button>
            </div>
          )}
        </div>

        {canManage && (
          <div className="row">
            {group && group.name !== "default" && (
              <button className="btn danger" onClick={remove}>
                Löschen
              </button>
            )}
            <span className="spacer" />
            <button className="btn primary" onClick={save}>
              {group ? "Speichern" : "Rang anlegen"}
            </button>
          </div>
        )}
      </fieldset>

      {bulk && (
        <Modal
          title="Mehrere Rechte einfügen"
          onClose={() => setBulk(false)}
          footer={
            <>
              <button className="btn ghost" onClick={() => setBulk(false)}>
                Abbrechen
              </button>
              <button className="btn primary" onClick={addBulk}>
                Hinzufügen
              </button>
            </>
          }
        >
          <Field label="Eine Berechtigung pro Zeile" hint="Ein - davor verbietet sie, z. B. -essentials.god">
            <textarea className="mono" rows={10} value={bulkText} onChange={(e) => setBulkText(e.target.value)} placeholder={"essentials.fly\nessentials.home.multiple\n-essentials.god"} />
          </Field>
        </Modal>
      )}
    </div>
  );
}

/* ------------------------------------------------------------------ players */

const DURATIONS = [
  { label: "Dauerhaft", days: 0 },
  { label: "1 Tag", days: 1 },
  { label: "7 Tage", days: 7 },
  { label: "30 Tage", days: 30 },
  { label: "90 Tage", days: 90 },
];

export function memberGroups(member: RankMember) {
  return member.nodes.filter((n) => n.key.startsWith("group.") && plain(n) && n.value);
}

function PlayerTab({ data, canManage, reload }: { data: RanksOverview; canManage: boolean; reload: () => void }) {
  const { toast, fail, confirm } = useFeedback();
  const [search, setSearch] = useState("");
  const [filter, setFilter] = useState("");
  const [editing, setEditing] = useState<PlayerRef | null>(null);

  const lookup = async () => {
    try {
      const player = await api.get<{ uuid: string; name: string }>(`/api/ranks/lookup?name=${enc(search.trim())}`);
      setEditing({ uuid: player.uuid, name: player.name });
      setSearch("");
    } catch (e) {
      fail(e);
    }
  };

  const reset = async (member: RankMember) => {
    const ok = await confirm({
      title: `Ränge von ${member.name ?? member.uuid} zurücksetzen?`,
      text: "Der Spieler hat danach nur noch den Rang „default“.",
      confirm: "Zurücksetzen",
      danger: true,
    });
    if (!ok) return;
    try {
      await api.del(`/api/ranks/users/${member.uuid}`);
      toast("Ränge zurückgesetzt");
      reload();
    } catch (e) {
      fail(e);
    }
  };

  const visible = data.users.filter(
    (u) => !filter || (u.name ?? u.uuid).toLowerCase().includes(filter.toLowerCase()) ||
      memberGroups(u).some((n) => n.key.includes(filter.toLowerCase())),
  );

  return (
    <>
      {canManage && (
        <div className="row" style={{ marginBottom: 14 }}>
          <input
            placeholder="Spielername, z. B. JadnK"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            onKeyDown={(e) => e.key === "Enter" && search.trim() && lookup()}
            style={{ maxWidth: 260 }}
          />
          <button className="btn primary" disabled={!search.trim()} onClick={lookup}>
            Rang vergeben
          </button>
          <span className="spacer" />
          {data.users.length > 8 && <input placeholder="Liste filtern" value={filter} onChange={(e) => setFilter(e.target.value)} style={{ maxWidth: 200 }} />}
        </div>
      )}
      {data.users.length === 0 ? (
        <Empty title="Noch keine Spieler mit Rang">Such oben einen Spieler, um ihm einen Rang zu geben – online oder offline.</Empty>
      ) : (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Spieler</th>
                <th>Ränge</th>
                <th>Geändert</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {visible.map((member) => (
                <tr key={member.uuid}>
                  <td>
                    <span className="name">{member.name ?? "Unbekannt"}</span> <OwnPermissionsTag member={member} />
                    <div className="faint small mono">{member.uuid}</div>
                  </td>
                  <td>
                    <span className="tags">
                      {memberGroups(member).map((n) => (
                        <span className="tag" key={n.key}>
                          {n.key.slice(6)}
                          {n.expiry ? ` · bis ${dateTime(n.expiry * 1000)}` : ""}
                        </span>
                      ))}
                      {memberGroups(member).length === 0 && <span className="faint">nur default</span>}
                    </span>
                  </td>
                  <td className="muted">{relTime(member.updatedAt)}</td>
                  <td className="actions">
                    {canManage && (
                      <>
                        <button className="btn ghost small" onClick={() => setEditing({ uuid: member.uuid, name: member.name ?? member.uuid })}>
                          Bearbeiten
                        </button>
                        <button className="btn ghost small" onClick={() => reset(member)}>
                          Zurücksetzen
                        </button>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {editing && (
        <PlayerDialog player={editing} initialTab="ranks" onClose={() => setEditing(null)} onChanged={reload} />
      )}
    </>
  );
}

export function MemberDialog({
  member,
  groups,
  onClose,
  onSaved,
}: {
  member: RankMember;
  groups: RankGroup[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const { toast, fail } = useFeedback();
  const current = useMemo(() => new Map(memberGroups(member).map((n) => [n.key.slice(6), n])), [member]);
  /** group -> null (not assigned) | 0 (permanent) | days | "keep" (existing expiry) */
  const [choice, setChoice] = useState<Record<string, number | "keep" | null>>(() => {
    const initial: Record<string, number | "keep" | null> = {};
    groups.forEach((g) => {
      const node = current.get(g.name);
      initial[g.name] = node ? (node.expiry ? "keep" : 0) : null;
    });
    return initial;
  });
  const others = member.nodes.filter((n) => !(n.key.startsWith("group.") && plain(n) && n.value));

  const save = async () => {
    const now = Math.floor(Date.now() / 1000);
    const nodes: RankNode[] = [...others];
    for (const [name, value] of Object.entries(choice)) {
      if (value === null) continue;
      const existing = current.get(name);
      const expiry = value === "keep" ? existing?.expiry ?? null : value === 0 ? null : now + value * 86400;
      nodes.push({ key: `group.${name}`, value: true, contexts: {}, expiry });
    }
    try {
      await api.put(`/api/ranks/users/${member.uuid}`, { name: member.name, nodes });
      toast(`Ränge von ${member.name ?? "Spieler"} gespeichert`);
      onSaved();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <Modal
      title={`Ränge von ${member.name ?? member.uuid}`}
      onClose={onClose}
      footer={
        <>
          <button className="btn ghost" onClick={onClose}>
            Abbrechen
          </button>
          <button className="btn primary" onClick={save}>
            Speichern
          </button>
        </>
      }
    >
      <div className="member-groups">
        {groups.map((g) => {
          const value = choice[g.name];
          const existing = current.get(g.name);
          return (
            <Fragment key={g.name}>
              <Check
                checked={value !== null}
                onChange={(on) => setChoice({ ...choice, [g.name]: on ? 0 : null })}
                label={
                  <span className="rank-name">
                    {metaValue(g.nodes, "prefix") && <LegacyText text={metaValue(g.nodes, "prefix")} />}
                    {groupLabel(g)}
                  </span>
                }
              />
              {value !== null ? (
                <select
                  value={value === "keep" ? "keep" : String(value)}
                  onChange={(e) => setChoice({ ...choice, [g.name]: e.target.value === "keep" ? "keep" : Number(e.target.value) })}
                >
                  {existing?.expiry && <option value="keep">bis {dateTime(existing.expiry * 1000)}</option>}
                  {DURATIONS.map((d) => (
                    <option key={d.days} value={d.days}>
                      {d.label}
                    </option>
                  ))}
                </select>
              ) : (
                <span />
              )}
            </Fragment>
          );
        })}
      </div>
      {others.length > 0 && (
        <p className="muted small">
          Dazu {others.length} weitere Einträge (einzelne Rechte, per /lp gesetzt) – die bleiben erhalten.
        </p>
      )}
      <p className="muted small">Gilt auf allen Servern und Proxies, sobald der Spieler online ist oder beim nächsten Join.</p>
    </Modal>
  );
}

/* ------------------------------------------------------------------ changes from the game */

function GameTab({ data, canManage, reload }: { data: RanksOverview; canManage: boolean; reload: () => void }) {
  const { toast, fail, confirm } = useFeedback();

  const confirmReject = (imports: RankPending[]) =>
    imports.length === 0 ||
    confirm({
      title: imports.length === 1 ? `${imports[0].label} verwerfen?` : `${imports.length} Importe verwerfen?`,
      text: `Das ist vorhandener Stand vom Server ${[...new Set(imports.map((p) => p.service))].join(", ")}. Verwerfen ersetzt ihn dort durch NexoNets Stand – Rechte, die nur dort stehen, gehen verloren.`,
      confirm: "Verwerfen",
      danger: true,
    });

  const all = async (action: "accept" | "reject") => {
    if (action === "reject" && !(await confirmReject(data.pending.filter((p) => p.imported)))) return;
    let failed = 0;
    for (const p of data.pending) {
      try {
        await api.post(`/api/ranks/pending/${p.id}/${action}`);
      } catch {
        failed++;
      }
    }
    if (failed) fail(new Error(`${failed} Änderungen konnten nicht verarbeitet werden`));
    else toast(action === "accept" ? "Alles übernommen – wird auf alle Server verteilt" : "Alles verworfen");
    reload();
  };

  const act = async (id: number, action: "accept" | "reject") => {
    const pending = data.pending.find((p) => p.id === id);
    if (action === "reject" && pending?.imported && !(await confirmReject([pending]))) return;
    try {
      await api.post(`/api/ranks/pending/${id}/${action}`);
      toast(action === "accept" ? "Übernommen – wird auf alle Server verteilt" : "Verworfen – der Server wird zurückgesetzt");
      reload();
    } catch (e) {
      fail(e);
    }
  };

  const setAuto = async (auto: boolean) => {
    try {
      await api.post("/api/ranks/settings", { autoAccept: auto });
      reload();
    } catch (e) {
      fail(e);
    }
  };

  const currentNodes = (kind: string, target: string) =>
    kind === "group" ? data.groups.find((g) => g.name === target)?.nodes ?? [] : data.users.find((u) => u.uuid === target)?.nodes ?? [];

  const describe = (node: RankNode) =>
    `${node.value ? "" : "−"}${node.key}${Object.keys(node.contexts ?? {}).length ? ` (${contextLabel(node.contexts)})` : ""}`;

  return (
    <>
      <p className="muted" style={{ maxWidth: 720 }}>
        Wird im Spiel mit /lp etwas an Rängen geändert, meldet der Server es hier. Erst nach „Übernehmen“ gilt es im ganzen
        Netzwerk – so kann ein Server mit einem bösartigen Plugin sich keine Rechte auf anderen Servern geben.
      </p>
      {canManage && (
        <Check
          checked={data.autoAccept}
          onChange={setAuto}
          label="Änderungen aus dem Spiel automatisch übernehmen"
          hint="Bequemer, aber dann kann jeder Server mit LuckPerms-Zugriff Ränge für alle ändern."
        />
      )}
      {data.pending.some((p) => p.imported) && (
        <Notice>
          Mit „Import“ markiert ist, was schon in der LuckPerms-Datenbank eines Servers stand. NexoNet überschreibt es dort
          nicht. Übernimmst du es, gilt es im ganzen Netzwerk.
        </Notice>
      )}
      {canManage && data.pending.length > 1 && (
        <div className="row" style={{ marginTop: 10 }}>
          <span className="spacer" />
          <button className="btn ghost small" onClick={() => all("reject")}>
            Alle verwerfen
          </button>
          <button className="btn small" onClick={() => all("accept")}>
            Alle {data.pending.length} übernehmen
          </button>
        </div>
      )}
      <div style={{ marginTop: 14 }}>
        {data.pending.length === 0 ? (
          <Empty title="Keine offenen Änderungen" />
        ) : (
          <div className="table-wrap">
            <table className="table">
              <tbody>
                {data.pending.map((p) => {
                  const before = currentNodes(p.kind, p.target).map(describe);
                  const after = p.nodes.map(describe);
                  const added = after.filter((n) => !before.includes(n) && n !== "group.default");
                  const removed = before.filter((n) => !after.includes(n) && n !== "group.default");
                  return (
                    <tr key={p.id}>
                      <td>
                        <span className="name">{p.kind === "group" ? `Rang ${p.label}` : `Spieler ${p.label}`}</span>
                        {p.imported && <span className="tag" style={{ marginLeft: 8 }}>Import</span>}
                        <div className="muted small">
                          {p.imported ? "vorhanden" : p.deleted ? "gelöscht" : before.length === 0 && p.kind === "group" ? "neu angelegt" : "geändert"} auf {p.service} ·{" "}
                          {relTime(p.createdAt)}
                        </div>
                        {!p.deleted && (
                          <div className="diff small mono">
                            {added.map((n) => (
                              <div key={"+" + n} className="add">+ {n}</div>
                            ))}
                            {removed.map((n) => (
                              <div key={"-" + n} className="del">− {n}</div>
                            ))}
                          </div>
                        )}
                      </td>
                      <td className="actions" style={{ verticalAlign: "top" }}>
                        {canManage && (
                          <>
                            <button className="btn ghost small" onClick={() => act(p.id, "reject")}>
                              Verwerfen
                            </button>
                            <button className="btn primary small" onClick={() => act(p.id, "accept")}>
                              Übernehmen
                            </button>
                          </>
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </>
  );
}
