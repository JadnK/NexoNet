import { useMemo, useState } from "react";
import Sortable from "../Sortable";
import MessageEditor, { type Placeholder } from "./MessageEditor";
import { ChannelSelect, RoleSelect, RolesPicker } from "./Pickers";
import type { BotMessage, GuildData } from "./types";

export interface CatalogOption {
  key: string;
  type: string;
  label: string;
  hint: string | null;
  defaultValue: unknown;
  min: number | null;
  max: number | null;
  choices: { value: string; label: string }[] | null;
  fields: CatalogOption[] | null;
  required: boolean;
}

export interface CatalogFeature {
  id: string;
  category: string;
  name: string;
  description: string;
  needs: string[];
  command: string | null;
  options: CatalogOption[];
  placeholders: string[];
}

export interface Catalog {
  categories: { id: string; label: string; description: string }[];
  features: CatalogFeature[];
}

export interface FeatureState {
  enabled: boolean;
  options: Record<string, unknown>;
}

const PLACEHOLDER_LABELS: Record<string, string> = {
  user: "Erwähnung",
  "user.name": "Name",
  "user.avatar": "Avatar-Bild",
  server: "Server",
  members: "Mitglieder",
  date: "Datum",
  level: "Level",
  xp: "XP",
};

const EXTRA_COMMANDS: Record<string, string[]> = { "mod.warnings": ["clearwarns"], "mod.lock": ["unlock"] };

export function defaults(options: CatalogOption[]): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const o of options) out[o.key] = structuredClone(o.defaultValue);
  return out;
}

/** Every switchable bot feature as a card: switch on, open, set up. */
export default function FeatureGrid({
  catalog,
  features,
  onChange,
  guild,
  contentIntent,
  membersIntent,
  connected,
  onPublish,
  busy,
}: {
  catalog: Catalog;
  features: Record<string, FeatureState>;
  onChange: (features: Record<string, FeatureState>) => void;
  guild: GuildData;
  contentIntent: boolean;
  membersIntent: boolean;
  connected: boolean;
  onPublish: (featureId: string) => void;
  busy: boolean;
}) {
  const [query, setQuery] = useState("");
  const [onlyActive, setOnlyActive] = useState(false);
  const [open, setOpen] = useState<string | null>(null);
  const active = catalog.features.filter((f) => features[f.id]?.enabled).length;

  const visible = useMemo(() => {
    const q = query.trim().toLowerCase();
    return catalog.features.filter((f) => {
      if (onlyActive && !features[f.id]?.enabled) return false;
      if (!q) return true;
      return `${f.name} ${f.description} ${f.command ?? ""}`.toLowerCase().includes(q);
    });
  }, [catalog, features, query, onlyActive]);

  const state = (f: CatalogFeature): FeatureState => features[f.id] ?? { enabled: false, options: defaults(f.options) };
  const set = (f: CatalogFeature, next: FeatureState) => onChange({ ...features, [f.id]: next });

  const missing = (f: CatalogFeature) => {
    if (!connected) return null;
    if (f.needs.includes("content") && !contentIntent) return "Braucht „Message Content Intent“ im Developer Portal";
    if (f.needs.includes("members") && !membersIntent) return "Braucht „Server Members Intent“ im Developer Portal";
    return null;
  };

  return (
    <div className="feature-area">
      <div className="feature-toolbar">
        <input type="search" placeholder="Funktion suchen, z. B. ban, level, log" aria-label="Funktion suchen" value={query} onChange={(e) => setQuery(e.target.value)} />
        <label className="check compact">
          <input type="checkbox" checked={onlyActive} onChange={(e) => setOnlyActive(e.target.checked)} />
          <span>Nur aktive</span>
        </label>
        <span className="muted small feature-count">{active} von {catalog.features.length} an</span>
      </div>

      {catalog.categories.map((cat) => {
        const list = visible.filter((f) => f.category === cat.id);
        if (list.length === 0) return null;
        const on = list.filter((f) => features[f.id]?.enabled).length;
        return (
          <section key={cat.id} className="feature-section">
            <header>
              <h2>{cat.label}</h2>
              <span className="muted small">{on > 0 ? `${on} an · ` : ""}{cat.description}</span>
            </header>
            <div className="feature-grid">
              {list.map((f) => {
                const s = state(f);
                const warn = missing(f);
                const isOpen = open === f.id;
                const commands = f.command ? [f.command, ...(EXTRA_COMMANDS[f.id] ?? [])] : [];
                return (
                  <article key={f.id} className={`feature-card${s.enabled ? " on" : ""}${isOpen ? " open" : ""}`}>
                    <div className="feature-card-top">
                      <div className="feature-card-text">
                        <h3>{f.name}</h3>
                        <p>{f.description}</p>
                        <div className="feature-tags">
                          {commands.map((c) => <code key={c}>/{c}</code>)}
                          {warn && <span className="tag yellow" title={warn}>Intent fehlt</span>}
                        </div>
                      </div>
                      <label className="switch" title={s.enabled ? "Ausschalten" : "Einschalten"}>
                        <input type="checkbox" role="switch" aria-label={`${f.name} ${s.enabled ? "aus" : "an"}schalten`} checked={s.enabled}
                          onChange={(e) => {
                            set(f, { ...s, enabled: e.target.checked });
                            const needsSetup = f.options.some((o) => o.required && ["channel", "channels", "role", "voice"].includes(o.type) && !s.options[o.key]?.toString());
                            if (e.target.checked && needsSetup) setOpen(f.id);
                          }} />
                        <span aria-hidden="true" />
                      </label>
                    </div>
                    {f.options.length > 0 && (
                      <button type="button" className="feature-open" aria-expanded={isOpen} onClick={() => setOpen(isOpen ? null : f.id)}>
                        {isOpen ? "Einstellungen zuklappen" : "Einstellungen"}
                      </button>
                    )}
                    {isOpen && (
                      <div className="feature-settings">
                        {warn && <p className="small" style={{ color: "var(--yellow)", margin: 0 }}>{warn}.</p>}
                        {f.options.map((o) => (
                          <OptionField key={o.key} option={o} value={s.options[o.key]} guild={guild}
                            placeholders={f.placeholders}
                            onChange={(v) => set(f, { ...s, options: { ...s.options, [o.key]: v } })} />
                        ))}
                        {f.id === "members.verify" && (
                          <div>
                            <button type="button" className="btn" disabled={!connected || !s.enabled || busy} onClick={() => onPublish(f.id)}>
                              In Discord senden oder aktualisieren
                            </button>
                          </div>
                        )}
                      </div>
                    )}
                  </article>
                );
              })}
            </div>
          </section>
        );
      })}
      {visible.length === 0 && <p className="muted">Keine Funktion gefunden.</p>}
    </div>
  );
}

function OptionField({
  option: o,
  value,
  onChange,
  guild,
  placeholders,
}: {
  option: CatalogOption;
  value: unknown;
  onChange: (value: unknown) => void;
  guild: GuildData;
  placeholders: string[];
}) {
  const label = (
    <span className="label">
      {o.label}
      {o.required && ["channel", "channels", "role", "roles", "voice", "category"].includes(o.type) && <span className="req" aria-hidden="true"> *</span>}
    </span>
  );
  const hint = o.hint ? <span className="hint">{o.hint}</span> : null;
  switch (o.type) {
    case "bool":
      return (
        <label className="check">
          <input type="checkbox" checked={!!value} onChange={(e) => onChange(e.target.checked)} />
          <span>{o.label}{hint}</span>
        </label>
      );
    case "int":
      return (
        <label className="field">
          {label}
          <input type="number" min={o.min ?? undefined} max={o.max ?? undefined} value={Number(value ?? 0)}
            onChange={(e) => onChange(e.target.value === "" ? 0 : Number(e.target.value))} />
          {hint}
        </label>
      );
    case "text":
    case "emoji":
      return (
        <label className="field">
          {label}
          <input value={String(value ?? "")} maxLength={o.max ?? undefined} onChange={(e) => onChange(e.target.value)} />
          {hint}
        </label>
      );
    case "textarea":
      return (
        <label className="field">
          {label}
          <textarea rows={2} value={String(value ?? "")} maxLength={o.max ?? undefined} onChange={(e) => onChange(e.target.value)} />
          {hint}
        </label>
      );
    case "choice":
      return (
        <label className="field">
          {label}
          <select value={String(value ?? "")} onChange={(e) => onChange(e.target.value)}>
            {o.choices?.map((c) => <option key={c.value} value={c.value}>{c.label}</option>)}
          </select>
          {hint}
        </label>
      );
    case "channel":
    case "category":
    case "voice":
      return (
        <div className="field">
          {label}
          <ChannelSelect value={String(value ?? "")} onChange={onChange} guild={guild} label={o.label}
            kind={o.type === "channel" ? "text" : o.type === "voice" ? "voice" : "category"}
            none={o.required ? "Auswählen" : "Keiner"} />
          {hint}
        </div>
      );
    case "channels":
      return (
        <div className="field">
          {label}
          <ChannelsPicker value={(value as string[]) ?? []} onChange={onChange} guild={guild} label={o.label} />
          {hint}
        </div>
      );
    case "role":
      return (
        <div className="field">
          {label}
          <RoleSelect value={String(value ?? "")} onChange={onChange} guild={guild} label={o.label} />
          {hint}
        </div>
      );
    case "roles":
      return (
        <div className="field">
          {label}
          <RolesPicker value={(value as string[]) ?? []} onChange={onChange} guild={guild} label={o.label} max={o.max ?? 25} />
          {hint}
        </div>
      );
    case "words":
      return <WordsField option={o} value={(value as string[]) ?? []} onChange={onChange} />;
    case "message":
      return (
        <div className="field">
          {label}
          <MessageEditor value={value as BotMessage} onChange={onChange} guild={guild}
            placeholders={placeholders.map((k): Placeholder => ({ key: k, label: PLACEHOLDER_LABELS[k] ?? k }))} />
        </div>
      );
    case "entries":
      return <EntriesField option={o} value={(value as Record<string, unknown>[]) ?? []} onChange={onChange} guild={guild} placeholders={placeholders} />;
    default:
      return null;
  }
}

function ChannelsPicker({ value, onChange, guild, label }: { value: string[]; onChange: (v: string[]) => void; guild: GuildData; label: string }) {
  const name = (id: string) => guild.channels?.find((c) => c.id === id)?.name ?? id;
  const free = guild.channels?.filter((c) => c.type === "text" && !value.includes(c.id)) ?? [];
  return (
    <div className="role-chips">
      {value.map((id) => (
        <span key={id} className="role-chip">
          #{name(id)}
          <button type="button" aria-label={`#${name(id)} entfernen`} onClick={() => onChange(value.filter((v) => v !== id))}>×</button>
        </span>
      ))}
      {guild.channels ? (
        <select aria-label={label} value="" onChange={(e) => e.target.value && onChange([...value, e.target.value])}>
          <option value="">+ Kanal</option>
          {free.map((c) => <option key={c.id} value={c.id}>#{c.name}</option>)}
        </select>
      ) : (
        <input aria-label={label} placeholder="Kanal-ID + Enter" inputMode="numeric"
          onKeyDown={(e) => {
            const input = e.currentTarget;
            if (e.key === "Enter" && /^\d{5,25}$/.test(input.value)) {
              e.preventDefault();
              onChange([...value, input.value]);
              input.value = "";
            }
          }} />
      )}
    </div>
  );
}

function WordsField({ option: o, value, onChange }: { option: CatalogOption; value: string[]; onChange: (v: string[]) => void }) {
  const [draft, setDraft] = useState("");
  const add = () => {
    const words = draft.split(/[\n,]/).map((w) => w.trim()).filter((w) => w && !value.includes(w));
    if (words.length) onChange([...value, ...words].slice(0, o.max ?? 300));
    setDraft("");
  };
  return (
    <div className="field">
      <span className="label">{o.label}</span>
      <div className="role-chips">
        {value.map((w) => (
          <span key={w} className="role-chip word">
            {w}
            <button type="button" aria-label={`${w} entfernen`} onClick={() => onChange(value.filter((v) => v !== w))}>×</button>
          </span>
        ))}
        <input aria-label={o.label} placeholder="Eintrag + Enter" value={draft} onChange={(e) => setDraft(e.target.value)}
          onBlur={add} onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); add(); } }} />
      </div>
      {o.hint && <span className="hint">{o.hint}</span>}
    </div>
  );
}

function EntriesField({
  option: o,
  value,
  onChange,
  guild,
  placeholders,
}: {
  option: CatalogOption;
  value: Record<string, unknown>[];
  onChange: (v: Record<string, unknown>[]) => void;
  guild: GuildData;
  placeholders: string[];
}) {
  const fields = o.fields ?? [];
  return (
    <div className="field">
      <span className="label">{o.label}</span>
      {o.hint && <span className="hint">{o.hint}</span>}
      <Sortable
        items={value}
        label="Eintrag"
        onChange={onChange}
        render={(entry, index, handle) => (
          <div className="entry-row">
            {handle}
            <div className="entry-fields">
              {fields.map((f) => (
                <OptionField key={f.key} option={f} value={entry[f.key]} guild={guild} placeholders={placeholders}
                  onChange={(v) => onChange(value.map((e, i) => (i === index ? { ...e, [f.key]: v } : e)))} />
              ))}
            </div>
            <button type="button" className="btn small ghost icon" aria-label="Eintrag entfernen" onClick={() => onChange(value.filter((_, i) => i !== index))}>×</button>
          </div>
        )}
      />
      {value.length < (o.max ?? 50) && (
        <div>
          <button type="button" className="btn small" onClick={() => onChange([...value, defaults(fields)])}>Eintrag hinzufügen</button>
        </div>
      )}
    </div>
  );
}
