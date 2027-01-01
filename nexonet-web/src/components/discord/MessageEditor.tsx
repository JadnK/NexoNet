import { useRef, type ReactNode } from "react";
import Sortable from "../Sortable";
import DiscordPreview from "./DiscordPreview";
import { emptyEmbed, type BotButton, type BotEmbed, type BotMessage, type GuildData } from "./types";

export interface Placeholder {
  key: string;
  label: string;
}

export const USER_PLACEHOLDERS: Placeholder[] = [
  { key: "user", label: "Erwähnung" },
  { key: "user.name", label: "Name" },
  { key: "user.avatar", label: "Avatar-Bild" },
  { key: "server", label: "Server" },
  { key: "members", label: "Mitglieder" },
  { key: "date", label: "Datum" },
];

const toHex = (color: number) => `#${Math.max(0, color).toString(16).padStart(6, "0")}`;

type Target = HTMLInputElement | HTMLTextAreaElement;

/**
 * Builds a Discord message: text, up to three embeds with fields. Fields and embeds are reordered by dragging;
 * placeholders go in where the cursor is. The preview on the right shows the result.
 */
export default function MessageEditor({
  value,
  onChange,
  guild,
  placeholders = USER_PLACEHOLDERS,
  buttons,
  links,
  ephemeral,
  previewExtra,
  children,
}: {
  value: BotMessage;
  onChange: (message: BotMessage) => void;
  guild: GuildData;
  placeholders?: Placeholder[];
  buttons?: BotButton[];
  links?: { label: string; emoji: string }[];
  ephemeral?: boolean;
  previewExtra?: ReactNode;
  /** Shown under the message fields, e.g. the button editor. */
  children?: ReactNode;
}) {
  const focused = useRef<{ el: Target; set: (text: string) => void } | null>(null);

  const track = (set: (text: string) => void) => ({
    onFocus: (e: { currentTarget: Target }) => {
      focused.current = { el: e.currentTarget, set };
    },
  });

  const insert = (key: string) => {
    const f = focused.current;
    const token = `{${key}}`;
    if (!f || !document.body.contains(f.el)) {
      onChange({ ...value, content: value.content + token });
      return;
    }
    const el = f.el;
    const start = el.selectionStart ?? el.value.length;
    const end = el.selectionEnd ?? start;
    f.set(el.value.slice(0, start) + token + el.value.slice(end));
    requestAnimationFrame(() => {
      el.focus();
      el.setSelectionRange(start + token.length, start + token.length);
    });
  };

  const setEmbed = (index: number, patch: Partial<BotEmbed>) =>
    onChange({ ...value, embeds: value.embeds.map((e, i) => (i === index ? { ...e, ...patch } : e)) });

  return (
    <div className="msg-builder">
      <div className="msg-edit">
        <div className="placeholder-bar" aria-label="Platzhalter einfügen">
          <span className="muted small">Einfügen:</span>
          {placeholders.map((p) => (
            <button key={p.key} type="button" className="ph-chip" title={`{${p.key}}`} onMouseDown={(e) => e.preventDefault()} onClick={() => insert(p.key)}>
              {p.label}
            </button>
          ))}
        </div>

        <label className="field">
          <span className="label">Text über dem Embed</span>
          <textarea rows={2} value={value.content} maxLength={2000} placeholder="Optional – **fett**, *kursiv*, `code`"
            {...track((content) => onChange({ ...value, content }))}
            onChange={(e) => onChange({ ...value, content: e.target.value })} />
        </label>

        <Sortable
          items={value.embeds}
          label="Embed"
          onChange={(embeds) => onChange({ ...value, embeds })}
          render={(embed, index, handle) => (
            <div className="embed-card" style={{ borderLeftColor: embed.color >= 0 ? toHex(embed.color) : "var(--line)" }}>
              <div className="embed-card-head">
                {value.embeds.length > 1 && handle}
                <strong>Embed{value.embeds.length > 1 ? ` ${index + 1}` : ""}</strong>
                <label className="color-field" title="Farbe des Balkens">
                  <input type="color" value={toHex(embed.color)} onChange={(e) => setEmbed(index, { color: parseInt(e.target.value.slice(1), 16) })} />
                  <span className="mono small">{toHex(embed.color)}</span>
                </label>
                <button type="button" className="btn small ghost" onClick={() => onChange({ ...value, embeds: value.embeds.filter((_, i) => i !== index) })}>
                  Entfernen
                </button>
              </div>
              <label className="field">
                <span className="label">Titel</span>
                <input value={embed.title} maxLength={256} {...track((title) => setEmbed(index, { title }))} onChange={(e) => setEmbed(index, { title: e.target.value })} />
              </label>
              <label className="field">
                <span className="label">Text</span>
                <textarea rows={4} value={embed.description} maxLength={4096}
                  {...track((description) => setEmbed(index, { description }))}
                  onChange={(e) => setEmbed(index, { description: e.target.value })} />
              </label>

              <div className="fields-head">
                <span className="label">Felder</span>
                <button type="button" className="btn small" disabled={embed.fields.length >= 25}
                  onClick={() => setEmbed(index, { fields: [...embed.fields, { name: "", value: "", inline: true }] })}>
                  Feld hinzufügen
                </button>
              </div>
              <Sortable
                items={embed.fields}
                label="Feld"
                onChange={(fields) => setEmbed(index, { fields })}
                render={(field, j, fieldHandle) => {
                  const setField = (patch: Partial<typeof field>) =>
                    setEmbed(index, { fields: embed.fields.map((f, k) => (k === j ? { ...f, ...patch } : f)) });
                  return (
                    <div className="field-row">
                      {fieldHandle}
                      <input aria-label="Feld-Name" placeholder="Name" value={field.name} maxLength={256}
                        {...track((name) => setField({ name }))} onChange={(e) => setField({ name: e.target.value })} />
                      <textarea aria-label="Feld-Inhalt" placeholder="Inhalt" rows={1} value={field.value} maxLength={1024}
                        {...track((v) => setField({ value: v }))} onChange={(e) => setField({ value: e.target.value })} />
                      <label className="inline-check" title="Neben anderen Feldern">
                        <input type="checkbox" checked={field.inline} onChange={(e) => setField({ inline: e.target.checked })} />
                        nebeneinander
                      </label>
                      <button type="button" className="btn small ghost icon" aria-label="Feld entfernen"
                        onClick={() => setEmbed(index, { fields: embed.fields.filter((_, k) => k !== j) })}>×</button>
                    </div>
                  );
                }}
              />

              <details className="embed-more">
                <summary>Autor, Bilder, Fußzeile</summary>
                <div className="grid-2">
                  <label className="field"><span className="label">Autor</span>
                    <input value={embed.authorName} {...track((authorName) => setEmbed(index, { authorName }))} onChange={(e) => setEmbed(index, { authorName: e.target.value })} /></label>
                  <label className="field"><span className="label">Autor-Bild (URL)</span>
                    <input value={embed.authorIcon} placeholder="https://" {...track((authorIcon) => setEmbed(index, { authorIcon }))} onChange={(e) => setEmbed(index, { authorIcon: e.target.value.trim() })} /></label>
                  <label className="field"><span className="label">Vorschaubild rechts (URL)</span>
                    <input value={embed.thumbnail} placeholder="https:// oder {user.avatar}" {...track((thumbnail) => setEmbed(index, { thumbnail }))} onChange={(e) => setEmbed(index, { thumbnail: e.target.value.trim() })} /></label>
                  <label className="field"><span className="label">Großes Bild (URL)</span>
                    <input value={embed.image} placeholder="https://" {...track((image) => setEmbed(index, { image }))} onChange={(e) => setEmbed(index, { image: e.target.value.trim() })} /></label>
                  <label className="field"><span className="label">Link auf dem Titel</span>
                    <input value={embed.url} placeholder="https://" onChange={(e) => setEmbed(index, { url: e.target.value.trim() })} /></label>
                  <label className="field"><span className="label">Fußzeile</span>
                    <input value={embed.footer} {...track((footer) => setEmbed(index, { footer }))} onChange={(e) => setEmbed(index, { footer: e.target.value })} /></label>
                  <label className="field"><span className="label">Fußzeilen-Bild (URL)</span>
                    <input value={embed.footerIcon} placeholder="https://" onChange={(e) => setEmbed(index, { footerIcon: e.target.value.trim() })} /></label>
                  <label className="check" style={{ alignSelf: "end" }}>
                    <input type="checkbox" checked={embed.timestamp} onChange={(e) => setEmbed(index, { timestamp: e.target.checked })} />
                    <span>Uhrzeit in der Fußzeile</span>
                  </label>
                </div>
              </details>
            </div>
          )}
        />
        {value.embeds.length < 3 && (
          <div>
            <button type="button" className="btn small" onClick={() => onChange({ ...value, embeds: [...value.embeds, emptyEmbed()] })}>
              Embed hinzufügen
            </button>
          </div>
        )}
        {children}
      </div>
      <div className="msg-preview">
        <DiscordPreview message={value} guild={guild} buttons={buttons} links={links} ephemeral={ephemeral} extra={previewExtra} />
      </div>
    </div>
  );
}
