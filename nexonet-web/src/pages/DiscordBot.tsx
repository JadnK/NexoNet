import { Fragment, useEffect, useState, type ReactNode } from "react";
import { api } from "../api";
import { dateTime } from "../format";
import Sortable from "../components/Sortable";
import ButtonList from "../components/discord/ButtonList";
import FeatureGrid, { type Catalog } from "../components/discord/FeatureGrid";
import MessageEditor, { USER_PLACEHOLDERS, type Placeholder } from "../components/discord/MessageEditor";
import { ChannelSelect, RoleSelect, RolesPicker } from "../components/discord/Pickers";
import {
  emptyEmbed,
  newId,
  type BotCommand,
  type BotConfig,
  type GuildData,
  type LinkButton,
  type Post,
  type RoleMenu,
  type TicketCategory,
} from "../components/discord/types";
import { Check, Empty, Field, Loading, Notice, useFeedback, useLoad } from "../ui";

export type BotTab = "features" | "welcome" | "tickets" | "roles" | "commands" | "messages" | "history";

const TICKET_PLACEHOLDERS: Placeholder[] = [
  ...USER_PLACEHOLDERS.filter((p) => p.key !== "members"),
  { key: "ticket.number", label: "Ticket-Nr." },
  { key: "ticket.category", label: "Kategorie" },
];
const COMMAND_PLACEHOLDERS: Placeholder[] = [...USER_PLACEHOLDERS.filter((p) => p.key !== "members"), { key: "channel", label: "Kanal" }];
const PLAIN_PLACEHOLDERS: Placeholder[] = [
  { key: "server", label: "Server" },
  { key: "date", label: "Datum" },
];

interface Ticket {
  id: number;
  channelId: string;
  userId: string;
  userName: string;
  category: string;
  answers: { question: string; answer: string }[];
  openedAt: number;
  claimedBy: string | null;
  closedAt: number | null;
  closedBy: string | null;
  hasTranscript: boolean;
}

/** Welcome, tickets, role menus, own commands and messages of the Discord bot. */
export default function DiscordBot({ tab, guild, connected, membersIntent, contentIntent }: {
  tab: BotTab;
  guild: GuildData;
  connected: boolean;
  membersIntent: boolean;
  contentIntent: boolean;
}) {
  const loaded = useLoad(() => api.get<BotConfig>("/api/discord/bot"));
  const catalog = useLoad(() => api.get<Catalog>("/api/discord/features"));
  const { toast, fail, confirm } = useFeedback();
  const [draft, setDraft] = useState<BotConfig | null>(null);
  const [saved, setSaved] = useState<string>("");
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (loaded.data && !draft) {
      setDraft(loaded.data);
      setSaved(JSON.stringify(loaded.data));
    }
  }, [loaded.data, draft]);

  const dirty = !!draft && JSON.stringify(draft) !== saved;

  // leaving the page with unsaved changes asks first
  useEffect(() => {
    if (!dirty) return;
    const warn = (e: BeforeUnloadEvent) => e.preventDefault();
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [dirty]);

  if (tab === "history") return <TicketHistory config={draft} />;
  if (loaded.error) return <Notice kind="error">{loaded.error}</Notice>;
  if (!draft) return <Loading />;

  const update = (patch: (c: BotConfig) => BotConfig) => setDraft((c) => (c ? patch(c) : c));

  const save = async (quiet = false): Promise<BotConfig | null> => {
    setBusy(true);
    try {
      const next = await api.put<BotConfig>("/api/discord/bot", draft);
      setDraft(next);
      setSaved(JSON.stringify(next));
      if (!quiet) toast("Bot-Einstellungen gespeichert");
      return next;
    } catch (e) {
      fail(e);
      return null;
    } finally {
      setBusy(false);
    }
  };

  /** Saves if needed, then sends or updates the message in Discord. */
  const publish = async (kind: "tickets" | "role" | "message" | "feature", id = "", already = false) => {
    if (dirty && !(await save(true))) return;
    setBusy(true);
    try {
      const result = await api.post<{ messageId: string; config: BotConfig }>("/api/discord/bot/publish", { kind, id });
      setDraft(result.config);
      setSaved(JSON.stringify(result.config));
      toast(already ? "In Discord aktualisiert" : "In Discord gesendet");
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  const test = async (kind: "welcome" | "goodbye") => {
    if (dirty && !(await save(true))) return;
    try {
      await api.post("/api/discord/bot/test", { kind });
      toast("Testnachricht gesendet – mit dem Bot als neuem Mitglied");
    } catch (e) {
      fail(e);
    }
  };

  const offline = !connected && (
    <Notice>Der Bot ist nicht verbunden. Du kannst alles einrichten und speichern – senden geht, sobald er verbunden ist.</Notice>
  );

  let body: ReactNode = null;
  if (tab === "features") {
    body = (
      <>
        {offline}
        {catalog.error && <Notice kind="error">{catalog.error}</Notice>}
        {!catalog.data ? <Loading /> : (
          <FeatureGrid catalog={catalog.data} features={draft.features ?? {}} guild={guild} connected={connected}
            contentIntent={contentIntent} membersIntent={membersIntent} busy={busy}
            onChange={(features) => update((c) => ({ ...c, features }))}
            onPublish={(id) => void publish("feature", id, true)} />
        )}
      </>
    );
  }
  if (tab === "welcome") {
    const w = draft.welcome;
    const setW = (patch: Partial<BotConfig["welcome"]>) => update((c) => ({ ...c, welcome: { ...c.welcome, ...patch } }));
    body = (
      <>
        {offline}
        {connected && !membersIntent && (
          <Notice kind="error">
            Für Willkommens- und Abschiedsnachrichten muss im Discord Developer Portal unter Bot der „Server Members Intent“ an sein.
          </Notice>
        )}
        <Block title="Willkommensnachricht" text={<p>Kommt, sobald jemand dem Server beitritt.</p>}>
          <Check checked={w.enabled} onChange={(enabled) => setW({ enabled })} label="Neue Mitglieder begrüßen" />
          <Field label="Kanal" hint="Leer lassen, wenn nur eine private Nachricht kommen soll">
            <ChannelSelect value={w.channel} onChange={(channel) => setW({ channel })} guild={guild} none="Kein Kanal" />
          </Field>
          <MessageEditor value={w.message} onChange={(message) => setW({ message })} guild={guild} />
          <div><button className="btn small" disabled={!connected || !w.channel || busy} onClick={() => void test("welcome")}>Testnachricht senden</button></div>
        </Block>
        <Block title="Private Nachricht" text={<p>Geht als DM an das neue Mitglied. Wer DMs vom Server aus hat, bekommt sie nicht.</p>}>
          <Check checked={w.dm} onChange={(dm) => setW({ dm })} label="Zusätzlich privat schreiben" />
          {w.dm && <MessageEditor value={w.dmMessage} onChange={(dmMessage) => setW({ dmMessage })} guild={guild} />}
        </Block>
        <Block title="Rollen beim Beitritt" text={<p>Jedes neue Mitglied bekommt diese Rollen. Die Rolle des Bots muss über ihnen stehen.</p>}>
          <RolesPicker value={w.roles} onChange={(roles) => setW({ roles })} guild={guild} label="Rolle beim Beitritt" />
        </Block>
        <Block title="Abschied" text={<p>Kommt, wenn jemand den Server verlässt oder entfernt wird.</p>}>
          <Check checked={w.goodbyeEnabled} onChange={(goodbyeEnabled) => setW({ goodbyeEnabled })} label="Abschiedsnachricht senden" />
          {w.goodbyeEnabled && (
            <>
              <Field label="Kanal">
                <ChannelSelect value={w.goodbyeChannel} onChange={(goodbyeChannel) => setW({ goodbyeChannel })} guild={guild} none="Kanal wählen" />
              </Field>
              <MessageEditor value={w.goodbye} onChange={(goodbye) => setW({ goodbye })} guild={guild}
                placeholders={USER_PLACEHOLDERS.filter((p) => p.key !== "user")} />
              <div><button className="btn small" disabled={!connected || !w.goodbyeChannel || busy} onClick={() => void test("goodbye")}>Testnachricht senden</button></div>
            </>
          )}
        </Block>
      </>
    );
  }

  if (tab === "tickets") {
    const t = draft.tickets;
    const setT = (patch: Partial<BotConfig["tickets"]>) => update((c) => ({ ...c, tickets: { ...c.tickets, ...patch } }));
    body = (
      <>
        {offline}
        <Block title="Ticket-System" text={<p>Ein Panel mit einem Button pro Kategorie. Ein Klick öffnet einen privaten Kanal nur für die Person und das Team.</p>}>
          <Check checked={t.enabled} onChange={(enabled) => setT({ enabled })} label="Tickets annehmen" hint="Aus: die Buttons antworten, dass Tickets gerade geschlossen sind." />
        </Block>
        <Block
          title="Panel"
          text={
            <>
              <p>Die Nachricht mit den Buttons. Reihenfolge der Kategorien per Ziehen am Griff.</p>
              <p>Hat eine Kategorie Fragen, kommt vor dem Ticket ein Formular (höchstens 5 Fragen, Grenze von Discord).</p>
            </>
          }
        >
          <Field label="Kanal">
            <ChannelSelect value={t.panelChannel} onChange={(panelChannel) => setT({ panelChannel })} guild={guild} none="Kanal wählen" />
          </Field>
          <MessageEditor value={t.panel} onChange={(panel) => setT({ panel })} guild={guild} placeholders={PLAIN_PLACEHOLDERS} buttons={t.categories}>
            <div className="sub-head"><span className="label">Kategorien</span></div>
            <ButtonList<TicketCategory>
              items={t.categories}
              label="Kategorie"
              addLabel="Kategorie hinzufügen"
              onChange={(categories) => setT({ categories })}
              make={() => ({ id: newId(), label: "", emoji: "", style: "secondary", description: "", questions: [] })}
              extra={(cat, set) => <Questions category={cat} set={set} />}
            />
          </MessageEditor>
          <div className="row">
            <button className="btn" disabled={!connected || !t.panelChannel || busy} onClick={() => void publish("tickets", "", !!t.panelMessageId)}>
              {t.panelMessageId ? "Panel in Discord aktualisieren" : "Panel in Discord senden"}
            </button>
            {t.panelMessageId && <span className="muted small">Steht schon im Kanal – wird dort geändert.</span>}
          </div>
        </Block>
        <Block title="Ticket-Kanäle" text={<p>Platzhalter im Namen: <code>{"{number}"}</code>, <code>{"{user}"}</code>, <code>{"{category}"}</code>.</p>}>
          <div className="grid-2">
            <Field label="Kategorie in Discord" hint="Ticket-Kanäle landen darin">
              <ChannelSelect value={t.parent} onChange={(parent) => setT({ parent })} guild={guild} kind="category" none="Ohne Kategorie" />
            </Field>
            <Field label="Kanalname">
              <input value={t.nameFormat} maxLength={60} onChange={(e) => setT({ nameFormat: e.target.value })} />
            </Field>
            <Field label="Offene Tickets pro Person">
              <input type="number" min={1} max={10} value={t.maxOpenPerUser} onChange={(e) => setT({ maxOpenPerUser: Math.max(1, Math.min(10, Number(e.target.value) || 1)) })} />
            </Field>
          </div>
        </Block>
        <Block title="Team" text={<p>Support-Rollen sehen alle Tickets und dürfen sie übernehmen und schließen. Admins dürfen das immer.</p>}>
          <Field label="Support-Rollen">
            <RolesPicker value={t.supportRoles} onChange={(supportRoles) => setT({ supportRoles })} guild={guild} label="Support-Rolle" />
          </Field>
          <Field label="Beim Öffnen erwähnen">
            <RolesPicker value={t.pingRoles} onChange={(pingRoles) => setT({ pingRoles })} guild={guild} max={5} label="Rolle erwähnen" />
          </Field>
          <Check checked={t.claimButton} onChange={(claimButton) => setT({ claimButton })} label="Button „Übernehmen“" hint="Zeigt im Ticket, wer sich kümmert." />
          <Check checked={t.userMayClose} onChange={(userMayClose) => setT({ userMayClose })} label="Wer das Ticket geöffnet hat, darf es schließen" />
        </Block>
        <Block title="Nachricht im Ticket" text={<p>Die erste Nachricht im neuen Kanal. Antworten aus dem Formular kommen automatisch darunter.</p>}>
          <MessageEditor value={t.opened} onChange={(opened) => setT({ opened })} guild={guild} placeholders={TICKET_PLACEHOLDERS}
            buttons={[{ label: "Schließen", emoji: "🔒", style: "danger" }, ...(t.claimButton ? [{ label: "Übernehmen", emoji: "🙋", style: "secondary" as const }] : [])]} />
        </Block>
        <Block title="Protokoll" text={<p>Beim Schließen landet der ganze Verlauf als Datei im Protokoll-Kanal und unter Ticket-Verlauf. Damit Texte darin stehen, im Developer Portal „Message Content Intent“ anschalten.</p>}>
          <Field label="Protokoll-Kanal">
            <ChannelSelect value={t.logChannel} onChange={(logChannel) => setT({ logChannel })} guild={guild} none="Kein Protokoll" />
          </Field>
          <Check checked={t.transcriptToUser} onChange={(transcriptToUser) => setT({ transcriptToUser })} label="Verlauf auch privat an die Person schicken" />
        </Block>
      </>
    );
  }

  if (tab === "roles") {
    const setMenu = (index: number, patch: Partial<RoleMenu>) =>
      update((c) => ({ ...c, roleMenus: c.roleMenus.map((m, i) => (i === index ? { ...m, ...patch } : m)) }));
    body = (
      <>
        {offline}
        <p className="muted small">Mitglieder holen sich Rollen per Klick – noch mal klicken nimmt sie wieder weg. Die Rolle des Bots muss über diesen Rollen stehen.</p>
        {draft.roleMenus.length === 0 && <Empty title="Noch kein Rollen-Menü" />}
        {draft.roleMenus.map((menu, index) => (
          <Card key={menu.id} title={menu.name || "Neues Rollen-Menü"} sub={menu.messageId ? "In Discord" : "Noch nicht gesendet"}
            onRemove={async () => {
              if (await confirm({ title: `„${menu.name || "Rollen-Menü"}“ entfernen?`, text: "Die Nachricht in Discord bleibt stehen, ihre Buttons funktionieren dann nicht mehr.", confirm: "Entfernen", danger: true }))
                update((c) => ({ ...c, roleMenus: c.roleMenus.filter((_, i) => i !== index) }));
            }}>
            <div className="grid-2">
              <Field label="Name (nur im Panel)"><input value={menu.name} onChange={(e) => setMenu(index, { name: e.target.value })} /></Field>
              <Field label="Kanal"><ChannelSelect value={menu.channel} onChange={(channel) => setMenu(index, { channel })} guild={guild} none="Kanal wählen" /></Field>
            </div>
            <Check checked={menu.single} onChange={(single) => setMenu(index, { single })} label="Nur eine Rolle aus diesem Menü" hint="Eine neue ersetzt die alte, z. B. für Farben." />
            <MessageEditor value={menu.message} onChange={(message) => setMenu(index, { message })} guild={guild} placeholders={PLAIN_PLACEHOLDERS} buttons={menu.buttons}>
              <div className="sub-head"><span className="label">Rollen</span></div>
              <ButtonList
                items={menu.buttons}
                label="Rolle"
                addLabel="Rolle hinzufügen"
                onChange={(buttons) => setMenu(index, { buttons })}
                make={() => ({ role: "", label: "", emoji: "", style: "secondary" })}
                extra={(b, set) => (
                  <RoleSelect value={b.role} guild={guild} label="Rolle"
                    onChange={(role) => set({ role, label: b.label || guild.roles?.find((r) => r.id === role)?.name || "" })} />
                )}
              />
            </MessageEditor>
            <div className="row">
              <button className="btn" disabled={!connected || !menu.channel || menu.buttons.length === 0 || busy} onClick={() => void publish("role", menu.id, !!menu.messageId)}>
                {menu.messageId ? "In Discord aktualisieren" : "In Discord senden"}
              </button>
            </div>
          </Card>
        ))}
        <div>
          <button className="btn" onClick={() => update((c) => ({ ...c, roleMenus: [...c.roleMenus, {
            id: newId(), name: "", channel: "", messageId: "", single: false, buttons: [],
            message: { content: "", embeds: [{ ...emptyEmbed(), title: "Rollen", color: 0xfaa61a, description: "Klick auf einen Button, um die Rolle zu bekommen." }] },
          }] }))}>Rollen-Menü hinzufügen</button>
        </div>
      </>
    );
  }

  if (tab === "commands") {
    const setCmd = (index: number, patch: Partial<BotCommand>) =>
      update((c) => ({ ...c, commands: c.commands.map((m, i) => (i === index ? { ...m, ...patch } : m)) }));
    body = (
      <>
        {offline}
        <p className="muted small">Eigene Slash-Befehle wie <code>/ip</code> oder <code>/regeln</code>. Nach dem Speichern legt der Bot sie auf deinem Server an; gelöschte verschwinden wieder. Andere Befehle des Bots bleiben unberührt.</p>
        {draft.commands.length === 0 && <Empty title="Noch keine eigenen Befehle" />}
        {draft.commands.map((cmd, index) => (
          <Card key={index} title={cmd.name ? `/${cmd.name}` : "Neuer Befehl"} sub={cmd.description}
            onRemove={() => update((c) => ({ ...c, commands: c.commands.filter((_, i) => i !== index) }))}>
            <div className="grid-2">
              <Field label="Befehl" hint="a–z, 0–9, - und _">
                <div className="prefix-input"><span>/</span>
                  <input value={cmd.name} maxLength={32} onChange={(e) => setCmd(index, { name: e.target.value.toLowerCase().replace(/[^a-z0-9_-]/g, "") })} />
                </div>
              </Field>
              <Field label="Beschreibung" hint="Steht in Discord neben dem Befehl">
                <input value={cmd.description} maxLength={100} onChange={(e) => setCmd(index, { description: e.target.value })} />
              </Field>
            </div>
            <Check checked={cmd.ephemeral} onChange={(ephemeral) => setCmd(index, { ephemeral })} label="Antwort sieht nur, wer den Befehl benutzt" />
            <MessageEditor value={cmd.response} onChange={(response) => setCmd(index, { response })} guild={guild} placeholders={COMMAND_PLACEHOLDERS} ephemeral={cmd.ephemeral} />
          </Card>
        ))}
        <div>
          <button className="btn" onClick={() => update((c) => ({ ...c, commands: [...c.commands, {
            name: "", description: "", ephemeral: false, response: { content: "", embeds: [emptyEmbed()] },
          }] }))}>Befehl hinzufügen</button>
        </div>
      </>
    );
  }

  if (tab === "messages") {
    const setPost = (index: number, patch: Partial<Post>) =>
      update((c) => ({ ...c, messages: c.messages.map((m, i) => (i === index ? { ...m, ...patch } : m)) }));
    body = (
      <>
        {offline}
        <p className="muted small">Regeln, Infos, Ankündigungen: bauen, in einen Kanal senden und später dort ändern – die Nachricht bleibt dieselbe.</p>
        {draft.messages.length === 0 && <Empty title="Noch keine Nachrichten" />}
        {draft.messages.map((post, index) => (
          <Card key={post.id} title={post.name || "Neue Nachricht"} sub={post.messageId ? "In Discord" : "Noch nicht gesendet"}
            onRemove={async () => {
              if (await confirm({ title: `„${post.name || "Nachricht"}“ entfernen?`, text: "Nur hier im Panel – in Discord bleibt sie stehen.", confirm: "Entfernen", danger: true }))
                update((c) => ({ ...c, messages: c.messages.filter((_, i) => i !== index) }));
            }}>
            <div className="grid-2">
              <Field label="Name (nur im Panel)"><input value={post.name} onChange={(e) => setPost(index, { name: e.target.value })} /></Field>
              <Field label="Kanal"><ChannelSelect value={post.channel} onChange={(channel) => setPost(index, { channel })} guild={guild} none="Kanal wählen" /></Field>
            </div>
            <MessageEditor value={post.message} onChange={(message) => setPost(index, { message })} guild={guild} placeholders={PLAIN_PLACEHOLDERS} links={post.links}>
              <div className="sub-head"><span className="label">Link-Buttons</span></div>
              <LinkButtons items={post.links} onChange={(links) => setPost(index, { links })} />
            </MessageEditor>
            <div className="row">
              <button className="btn" disabled={!connected || !post.channel || busy} onClick={() => void publish("message", post.id, !!post.messageId)}>
                {post.messageId ? "In Discord aktualisieren" : "In Discord senden"}
              </button>
            </div>
          </Card>
        ))}
        <div>
          <button className="btn" onClick={() => update((c) => ({ ...c, messages: [...c.messages, {
            id: newId(), name: "", channel: "", messageId: "", links: [], message: { content: "", embeds: [emptyEmbed()] },
          }] }))}>Nachricht hinzufügen</button>
        </div>
      </>
    );
  }

  return (
    <>
      {body}
      <div className={`save-bar${dirty ? " show" : ""}`} aria-hidden={!dirty}>
        <span>Ungespeicherte Änderungen</span>
        <button className="btn ghost small" tabIndex={dirty ? 0 : -1} onClick={() => setDraft(JSON.parse(saved) as BotConfig)}>Verwerfen</button>
        <button className="btn primary small" tabIndex={dirty ? 0 : -1} disabled={busy} onClick={() => void save()}>Speichern</button>
      </div>
    </>
  );
}

function Block({ title, text, children }: { title: string; text?: ReactNode; children: ReactNode }) {
  return (
    <div className="form-block bot-block">
      <div className="explain">
        <h2>{title}</h2>
        {text}
      </div>
      <div className="fields">{children}</div>
    </div>
  );
}

function Card({ title, sub, onRemove, children }: { title: string; sub?: string; onRemove: () => void; children: ReactNode }) {
  // new entries open, saved ones stay folded so a long list stays short
  const [open, setOpen] = useState(title.startsWith("Neu"));
  return (
    <section className={`bot-card${open ? " open" : ""}`}>
      <header>
        <button type="button" className="bot-card-toggle" aria-expanded={open} onClick={() => setOpen(!open)}>
          <span className="chev" aria-hidden="true">▸</span>
          <strong>{title}</strong>
          {sub && <span className="muted small">{sub}</span>}
        </button>
        <button type="button" className="btn small ghost" onClick={onRemove}>Entfernen</button>
      </header>
      {open && <div className="bot-card-body">{children}</div>}
    </section>
  );
}

function Questions({ category, set }: { category: TicketCategory; set: (patch: Partial<TicketCategory>) => void }) {
  const questions = category.questions;
  const change = (index: number, patch: Partial<TicketCategory["questions"][number]>) =>
    set({ questions: questions.map((q, i) => (i === index ? { ...q, ...patch } : q)) });
  return (
    <div className="questions">
      <input aria-label="Beschreibung der Kategorie" placeholder="Kurze Beschreibung (nur im Panel sichtbar)" value={category.description} maxLength={100}
        onChange={(e) => set({ description: e.target.value })} />
      {questions.length > 0 && (
        <Sortable
          items={questions}
          label="Frage"
          onChange={(next) => set({ questions: next })}
          render={(q, index, handle) => (
            <div className="question-row">
              {handle}
              <input aria-label="Frage" placeholder="Frage, z. B. Dein Minecraft-Name" value={q.label} maxLength={45} onChange={(e) => change(index, { label: e.target.value })} />
              <input aria-label="Platzhalter" placeholder="Beispiel-Antwort" value={q.placeholder} maxLength={100} onChange={(e) => change(index, { placeholder: e.target.value })} />
              <label className="inline-check"><input type="checkbox" checked={q.paragraph} onChange={(e) => change(index, { paragraph: e.target.checked })} />lang</label>
              <label className="inline-check"><input type="checkbox" checked={q.required} onChange={(e) => change(index, { required: e.target.checked })} />Pflicht</label>
              <button type="button" className="btn small ghost icon" aria-label="Frage entfernen" onClick={() => set({ questions: questions.filter((_, i) => i !== index) })}>×</button>
            </div>
          )}
        />
      )}
      {questions.length < 5 && (
        <button type="button" className="btn small ghost" onClick={() => set({ questions: [...questions, { label: "", placeholder: "", paragraph: false, required: true }] })}>
          + Frage vor dem Ticket
        </button>
      )}
    </div>
  );
}

function LinkButtons({ items, onChange }: { items: LinkButton[]; onChange: (items: LinkButton[]) => void }) {
  return (
    <div className="button-list">
      <Sortable
        items={items}
        label="Link"
        onChange={onChange}
        render={(item, index, handle) => {
          const set = (patch: Partial<LinkButton>) => onChange(items.map((b, i) => (i === index ? { ...b, ...patch } : b)));
          return (
            <div className="button-row">
              <div className="button-row-main">
                {handle}
                <input className="emoji-input" aria-label="Emoji" placeholder="🔗" value={item.emoji} onChange={(e) => set({ emoji: e.target.value.trim() })} />
                <input aria-label="Text" placeholder="Text" value={item.label} maxLength={80} onChange={(e) => set({ label: e.target.value })} />
                <input aria-label="Adresse" placeholder="https://" value={item.url} onChange={(e) => set({ url: e.target.value.trim() })} />
                <button type="button" className="btn small ghost icon" aria-label="Link entfernen" onClick={() => onChange(items.filter((_, i) => i !== index))}>×</button>
              </div>
            </div>
          );
        }}
      />
      {items.length < 5 && (
        <div><button type="button" className="btn small" onClick={() => onChange([...items, { label: "", emoji: "", url: "" }])}>Link hinzufügen</button></div>
      )}
    </div>
  );
}

function TicketHistory({ config }: { config: BotConfig | null }) {
  const tickets = useLoad(() => api.get<Ticket[]>("/api/discord/tickets"));
  const [open, setOpen] = useState<number | null>(null);
  if (tickets.loading && !tickets.data) return <Loading />;
  if (tickets.error) return <Notice kind="error">{tickets.error}</Notice>;
  const list = tickets.data ?? [];
  if (list.length === 0) return <Empty title="Noch keine Tickets">Sobald jemand im Panel einen Button drückt, steht das Ticket hier.</Empty>;
  const label = (id: string) => config?.tickets.categories.find((c) => c.id === id)?.label ?? id;
  return (
    <div className="table-wrap">
      <table className="table">
        <thead>
          <tr><th>#</th><th>Kategorie</th><th>Von</th><th>Geöffnet</th><th>Stand</th><th /></tr>
        </thead>
        <tbody>
          {list.map((t) => (
            <Fragment key={t.id}>
              <tr>
                <td className="mono">{t.id}</td>
                <td>{label(t.category)}</td>
                <td>{t.userName}</td>
                <td>{dateTime(t.openedAt)}</td>
                <td>
                  {t.closedAt ? (
                    <span className="muted">Geschlossen {t.closedBy ? `von ${t.closedBy}` : ""}</span>
                  ) : (
                    <span className="tag green">Offen{t.claimedBy ? ` · ${t.claimedBy}` : ""}</span>
                  )}
                </td>
                <td className="actions">
                  {t.answers.length > 0 && (
                    <button className="btn small ghost" onClick={() => setOpen(open === t.id ? null : t.id)}>Antworten</button>
                  )}
                  {t.hasTranscript && (
                    <a className="btn small ghost" href={`/api/discord/tickets/${t.id}/transcript`} target="_blank" rel="noreferrer">Verlauf</a>
                  )}
                </td>
              </tr>
              {open === t.id && (
                <tr className="answers-row">
                  <td colSpan={6}>
                    <dl className="answers">
                      {t.answers.map((a, i) => (
                        <div key={i}><dt>{a.question}</dt><dd>{a.answer || "–"}</dd></div>
                      ))}
                    </dl>
                  </td>
                </tr>
              )}
            </Fragment>
          ))}
        </tbody>
      </table>
    </div>
  );
}

