import { Fragment, type ReactNode } from "react";
import type { BotButton, BotMessage, GuildData } from "./types";

/** Example values for the placeholders, so the preview reads like the real message. */
export function sampleValues(guild: GuildData): Record<string, string> {
  return {
    user: "<@me>",
    "user.name": "Jaden",
    "user.tag": "jaden",
    "user.id": "300000000000000001",
    "user.avatar": "",
    server: guild.guildName || "Dein Server",
    members: "128",
    date: new Date().toLocaleDateString("de-DE"),
    channel: "<#here>",
    "ticket.number": "0001",
    "ticket.category": "Support",
  };
}

const fill = (text: string, values: Record<string, string>) =>
  (text ?? "").replace(/\{([a-z.]{2,30})}/g, (all, key: string) => values[key] ?? all);

/** The part of Discord's Markdown people use in announcements. */
function inline(text: string, guild: GuildData, key: string): ReactNode[] {
  const out: ReactNode[] = [];
  const pattern =
    /(\*\*[^*]+\*\*|__[^_]+__|\*[^*\n]+\*|~~[^~]+~~|`[^`\n]+`|<@&?\d+>|<@me>|<#\d+>|<#here>|\[[^\]]+]\(https?:\/\/[^)\s]+\)|https?:\/\/\S+)/g;
  let last = 0;
  let i = 0;
  for (const m of text.matchAll(pattern)) {
    const at = m.index ?? 0;
    if (at > last) out.push(text.slice(last, at));
    const token = m[0];
    const k = `${key}-${i++}`;
    if (token.startsWith("**")) out.push(<strong key={k}>{inline(token.slice(2, -2), guild, k)}</strong>);
    else if (token.startsWith("__")) out.push(<u key={k}>{inline(token.slice(2, -2), guild, k)}</u>);
    else if (token.startsWith("~~")) out.push(<s key={k}>{token.slice(2, -2)}</s>);
    else if (token.startsWith("`")) out.push(<code key={k}>{token.slice(1, -1)}</code>);
    else if (token.startsWith("*")) out.push(<em key={k}>{inline(token.slice(1, -1), guild, k)}</em>);
    else if (token === "<@me>") out.push(<span key={k} className="dc-mention">@Jaden</span>);
    else if (token.startsWith("<@&")) {
      const role = guild.roles?.find((r) => r.id === token.slice(3, -1));
      out.push(<span key={k} className="dc-mention">@{role?.name ?? "Rolle"}</span>);
    } else if (token.startsWith("<@")) out.push(<span key={k} className="dc-mention">@Nutzer</span>);
    else if (token.startsWith("<#")) {
      const channel = guild.channels?.find((c) => c.id === token.slice(2, -1));
      out.push(<span key={k} className="dc-mention">#{channel?.name ?? (token === "<#here>" ? "kanal" : "kanal")}</span>);
    } else if (token.startsWith("[")) {
      const label = token.slice(1, token.indexOf("]("));
      out.push(<span key={k} className="dc-link">{label}</span>);
    } else out.push(<span key={k} className="dc-link">{token}</span>);
    last = at + token.length;
  }
  if (last < text.length) out.push(text.slice(last));
  return out;
}

function Markdown({ text, guild }: { text: string; guild: GuildData }) {
  const lines = text.split("\n");
  return (
    <>
      {lines.map((line, i) => {
        const heading = /^(#{1,3}) (.*)$/.exec(line);
        const quote = /^> (.*)$/.exec(line);
        const item = /^[-*] (.*)$/.exec(line);
        const key = `l${i}`;
        if (heading) return <div key={key} className={`dc-h${heading[1].length}`}>{inline(heading[2], guild, key)}</div>;
        if (quote) return <div key={key} className="dc-quote">{inline(quote[1], guild, key)}</div>;
        if (item) return <div key={key} className="dc-li">{inline(item[1], guild, key)}</div>;
        return (
          <Fragment key={key}>
            {inline(line, guild, key)}
            {i < lines.length - 1 && <br />}
          </Fragment>
        );
      })}
    </>
  );
}

const hex = (color: number) => `#${Math.max(0, color).toString(16).padStart(6, "0")}`;

/** How the message will look in Discord (dark theme), with the buttons underneath. */
export default function DiscordPreview({
  message,
  guild,
  buttons = [],
  links = [],
  ephemeral,
  extra,
}: {
  message: BotMessage;
  guild: GuildData;
  buttons?: BotButton[];
  links?: { label: string; emoji: string }[];
  ephemeral?: boolean;
  extra?: ReactNode;
}) {
  const values = sampleValues(guild);
  const content = fill(message.content, values);
  const now = new Date().toLocaleTimeString("de-DE", { hour: "2-digit", minute: "2-digit" });
  return (
    <div className="dc-preview" aria-label="Vorschau in Discord">
      <div className="dc-msg">
        <div className="dc-avatar" aria-hidden="true">{(guild.botName || "B").slice(0, 1).toUpperCase()}</div>
        <div className="dc-body">
          <div className="dc-head">
            <span className="dc-name">{guild.botName || "Bot"}</span>
            <span className="dc-badge">APP</span>
            <span className="dc-time">Heute um {now}</span>
          </div>
          {content.trim() && (
            <div className="dc-content">
              <Markdown text={content} guild={guild} />
            </div>
          )}
          {message.embeds.map((embed, i) => {
            const title = fill(embed.title, values);
            const description = fill(embed.description, values);
            const author = fill(embed.authorName, values);
            const footer = fill(embed.footer, values);
            const empty = !title && !description && !author && !footer && embed.fields.length === 0 && !embed.image && !embed.thumbnail;
            if (empty) return null;
            return (
              <div key={i} className="dc-embed" style={{ borderLeftColor: embed.color >= 0 ? hex(embed.color) : "#1e1f22" }}>
                <div className="dc-embed-grid">
                  <div className="dc-embed-main">
                    {author && (
                      <div className="dc-author">
                        {embed.authorIcon && <img src={embed.authorIcon} alt="" />}
                        {author}
                      </div>
                    )}
                    {title && <div className={`dc-title${embed.url ? " dc-link" : ""}`}><Markdown text={title} guild={guild} /></div>}
                    {description && <div className="dc-desc"><Markdown text={description} guild={guild} /></div>}
                    {embed.fields.length > 0 && (
                      <div className="dc-fields">
                        {embed.fields.map((f, j) => (
                          <div key={j} className={`dc-field${f.inline ? " inline" : ""}`}>
                            <div className="dc-field-name"><Markdown text={fill(f.name, values) || "\u200b"} guild={guild} /></div>
                            <div className="dc-field-value"><Markdown text={fill(f.value, values) || "\u200b"} guild={guild} /></div>
                          </div>
                        ))}
                      </div>
                    )}
                  </div>
                  {embed.thumbnail && <img className="dc-thumb" src={fill(embed.thumbnail, values)} alt="" />}
                </div>
                {embed.image && <img className="dc-image" src={fill(embed.image, values)} alt="" />}
                {(footer || embed.timestamp) && (
                  <div className="dc-footer">
                    {embed.footerIcon && <img src={embed.footerIcon} alt="" />}
                    {footer}
                    {footer && embed.timestamp && " • "}
                    {embed.timestamp && `Heute um ${now}`}
                  </div>
                )}
              </div>
            );
          })}
          {extra}
          {(buttons.length > 0 || links.length > 0) && (
            <div className="dc-buttons">
              {buttons.slice(0, 25).map((b, i) => (
                <span key={i} className={`dc-btn ${b.style}`}>
                  {b.emoji && <span className="dc-emoji">{b.emoji.startsWith("<") ? "🙂" : b.emoji}</span>}
                  {b.label}
                </span>
              ))}
              {links.map((l, i) => (
                <span key={`l${i}`} className="dc-btn secondary">
                  {l.emoji && <span className="dc-emoji">{l.emoji}</span>}
                  {l.label || "Link"}
                  <svg width="12" height="12" viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M14 3h7v7h-2V6.4l-9.3 9.3-1.4-1.4L17.6 5H14V3zM5 5h5v2H5v12h12v-5h2v7H3V5h2z" /></svg>
                </span>
              ))}
            </div>
          )}
          {ephemeral && <div className="dc-ephemeral">Nur du kannst das sehen</div>}
        </div>
      </div>
    </div>
  );
}
