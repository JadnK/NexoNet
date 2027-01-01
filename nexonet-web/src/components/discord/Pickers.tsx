import type { ButtonStyle, GuildData } from "./types";

const roleColor = (color: number) => (color ? `#${color.toString(16).padStart(6, "0")}` : "var(--muted)");

/** A text channel or a category; falls back to typing the ID while the bot is not connected. */
export function ChannelSelect({
  value,
  onChange,
  guild,
  kind = "text",
  none = "Keiner",
  label,
}: {
  value: string;
  onChange: (id: string) => void;
  guild: GuildData;
  kind?: "text" | "category" | "voice";
  none?: string;
  label?: string;
}) {
  const list = guild.channels?.filter((c) => c.type === kind) ?? null;
  if (!list) {
    return (
      <input aria-label={label} value={value} inputMode="numeric" placeholder={kind === "category" ? "Kategorie-ID" : kind === "voice" ? "Sprachkanal-ID" : "Kanal-ID"}
        onChange={(e) => onChange(e.target.value.replace(/\D/g, ""))} />
    );
  }
  const categoryName = (id: string) => guild.channels?.find((c) => c.id === id)?.name;
  return (
    <select aria-label={label} value={value} onChange={(e) => onChange(e.target.value)}>
      <option value="">{none}</option>
      {value && !list.some((c) => c.id === value) && <option value={value}>Unbekannt ({value})</option>}
      {list.map((c) => (
        <option key={c.id} value={c.id}>
          {kind === "category" ? c.name : kind === "voice" ? `🔊 ${c.name}` : `#${c.name}`}
          {kind !== "category" && c.parent && categoryName(c.parent) ? ` · ${categoryName(c.parent)}` : ""}
        </option>
      ))}
    </select>
  );
}

export function RoleSelect({
  value,
  onChange,
  guild,
  label,
}: {
  value: string;
  onChange: (id: string) => void;
  guild: GuildData;
  label?: string;
}) {
  if (!guild.roles) {
    return <input aria-label={label} value={value} inputMode="numeric" placeholder="Rollen-ID" onChange={(e) => onChange(e.target.value.replace(/\D/g, ""))} />;
  }
  return (
    <select aria-label={label} value={value} onChange={(e) => onChange(e.target.value)}>
      <option value="">Rolle wählen</option>
      {value && !guild.roles.some((r) => r.id === value) && <option value={value}>Unbekannt ({value})</option>}
      {guild.roles.map((r) => (
        <option key={r.id} value={r.id}>@{r.name}</option>
      ))}
    </select>
  );
}

/** Several roles as chips. */
export function RolesPicker({
  value,
  onChange,
  guild,
  max = 10,
  label,
}: {
  value: string[];
  onChange: (ids: string[]) => void;
  guild: GuildData;
  max?: number;
  label: string;
}) {
  const name = (id: string) => guild.roles?.find((r) => r.id === id);
  const free = guild.roles?.filter((r) => !value.includes(r.id)) ?? [];
  return (
    <div className="role-chips">
      {value.map((id) => {
        const role = name(id);
        return (
          <span key={id} className="role-chip" style={{ borderColor: role ? roleColor(role.color) : undefined }}>
            <span className="dot" style={{ background: role ? roleColor(role.color) : "var(--muted)" }} />
            {role ? role.name : id}
            <button type="button" aria-label={`${role?.name ?? id} entfernen`} onClick={() => onChange(value.filter((v) => v !== id))}>×</button>
          </span>
        );
      })}
      {value.length < max &&
        (guild.roles ? (
          <select aria-label={label} value="" onChange={(e) => e.target.value && onChange([...value, e.target.value])}>
            <option value="">+ Rolle</option>
            {free.map((r) => (
              <option key={r.id} value={r.id}>@{r.name}</option>
            ))}
          </select>
        ) : (
          <input aria-label={label} placeholder="Rollen-ID + Enter" inputMode="numeric"
            onKeyDown={(e) => {
              const input = e.currentTarget;
              if (e.key === "Enter" && /^\d{5,25}$/.test(input.value)) {
                e.preventDefault();
                onChange([...value, input.value]);
                input.value = "";
              }
            }} />
        ))}
    </div>
  );
}

const STYLES: { id: ButtonStyle; label: string }[] = [
  { id: "primary", label: "Blau" },
  { id: "secondary", label: "Grau" },
  { id: "success", label: "Grün" },
  { id: "danger", label: "Rot" },
];

/** The four Discord button colours as small swatches. */
export function StylePicker({ value, onChange }: { value: ButtonStyle; onChange: (style: ButtonStyle) => void }) {
  return (
    <div className="style-picker" role="radiogroup" aria-label="Farbe">
      {STYLES.map((s) => (
        <button key={s.id} type="button" role="radio" aria-checked={value === s.id} title={s.label} aria-label={s.label}
          className={`swatch ${s.id}${value === s.id ? " on" : ""}`} onClick={() => onChange(s.id)} />
      ))}
    </div>
  );
}
