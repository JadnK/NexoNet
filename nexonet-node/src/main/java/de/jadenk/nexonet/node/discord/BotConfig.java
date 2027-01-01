package de.jadenk.nexonet.node.discord;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What the bot does on the Discord server, set up in the panel (Discord → Bot): welcome and goodbye messages, a ticket
 * system, role menus, own slash commands and freely built messages. Stored as JSON in the setting {@code discord.bot}.
 * Plain public fields, so the panel sends and gets the same shape.
 */
public final class BotConfig {
    static final Pattern SNOWFLAKE = Pattern.compile("\\d{5,25}");
    static final Pattern ID = Pattern.compile("[a-z0-9]{1,16}");
    static final Pattern COMMAND_NAME = Pattern.compile("[a-z0-9_-]{1,32}");
    public static final Set<String> STYLES = Set.of("primary", "secondary", "success", "danger");

    public Welcome welcome = new Welcome();
    public Tickets tickets = new Tickets();
    public List<RoleMenu> roleMenus = new ArrayList<>();
    public List<Command> commands = new ArrayList<>();
    public List<Post> messages = new ArrayList<>();
    /** Switchable features from {@link FeatureCatalog}, by id. */
    public java.util.Map<String, FeatureState> features = new java.util.LinkedHashMap<>();

    public static final class FeatureState {
        public boolean enabled;
        public com.fasterxml.jackson.databind.node.ObjectNode options = de.jadenk.nexonet.node.util.Json.object();
    }

    /* ---------------------------------------------------------------- building blocks */

    /** A Discord message: text plus up to three embeds. */
    public static final class Message {
        public String content = "";
        public List<Embed> embeds = new ArrayList<>();

        public static Message text(String content) {
            Message m = new Message();
            m.content = content;
            return m;
        }

        public static Message embed(String title, String description, int color) {
            Message m = new Message();
            Embed e = new Embed();
            e.title = title;
            e.description = description;
            e.color = color;
            m.embeds.add(e);
            return m;
        }

        boolean isEmpty() {
            return (content == null || content.isBlank()) && (embeds == null || embeds.isEmpty());
        }
    }

    public static final class Embed {
        public String title = "";
        public String url = "";
        public String description = "";
        /** 0xRRGGBB; -1 = no colour bar. */
        public int color = 0x5865F2;
        public String authorName = "";
        public String authorIcon = "";
        public String thumbnail = "";
        public String image = "";
        public String footer = "";
        public String footerIcon = "";
        public boolean timestamp;
        public List<Field> fields = new ArrayList<>();
    }

    public static final class Field {
        public String name = "";
        public String value = "";
        public boolean inline;
    }

    /** A button under a message. */
    public static class Button {
        public String label = "";
        public String emoji = "";
        public String style = "primary";
    }

    /* ---------------------------------------------------------------- welcome */

    public static final class Welcome {
        public boolean enabled;
        /** Channel for the welcome message; empty = none. */
        public String channel = "";
        public Message message = Message.embed("Willkommen auf {server}!", "Schön, dass du da bist, {user}. Du bist Mitglied Nummer {members}.", 0x3BA55D);
        public boolean dm;
        public Message dmMessage = Message.text("Hey {user.name}, willkommen auf **{server}**!");
        /** Roles every new member gets. */
        public List<String> roles = new ArrayList<>();
        public boolean goodbyeEnabled;
        public String goodbyeChannel = "";
        public Message goodbye = Message.text("**{user.name}** hat den Server verlassen.");
    }

    /* ---------------------------------------------------------------- tickets */

    public static final class Tickets {
        public boolean enabled;
        /** Where the panel (the message with the buttons) is posted. */
        public String panelChannel = "";
        public String panelMessageId = "";
        public Message panel = Message.embed("Support", "Du brauchst Hilfe? Wähle unten, worum es geht – dann öffnet sich ein privater Kanal nur für dich und das Team.", 0x5865F2);
        /** Discord category the ticket channels are created in; empty = top level. */
        public String parent = "";
        /** Roles that see every ticket and may claim and close them. */
        public List<String> supportRoles = new ArrayList<>();
        /** Roles mentioned when a ticket opens, e.g. @Support. */
        public List<String> pingRoles = new ArrayList<>();
        public int maxOpenPerUser = 1;
        /** Channel name; {number}, {user}, {category}. */
        public String nameFormat = "ticket-{number}";
        public Message opened = Message.embed("Ticket #{ticket.number} – {ticket.category}", "Hallo {user}, danke für dein Ticket. Beschreib dein Anliegen, das Team meldet sich gleich.", 0x5865F2);
        public boolean claimButton = true;
        public boolean userMayClose = true;
        /** Channel that gets a line and the transcript when a ticket closes; empty = none. */
        public String logChannel = "";
        public boolean transcriptToUser;
        public List<TicketCategory> categories = new ArrayList<>(List.of(TicketCategory.of("support", "Allgemeiner Support", "❓", "primary")));
    }

    public static final class TicketCategory extends Button {
        public String id = "";
        public String description = "";
        /** Up to five questions asked in a form before the ticket opens. */
        public List<Question> questions = new ArrayList<>();

        static TicketCategory of(String id, String label, String emoji, String style) {
            TicketCategory c = new TicketCategory();
            c.id = id;
            c.label = label;
            c.emoji = emoji;
            c.style = style;
            return c;
        }
    }

    public static final class Question {
        public String label = "";
        public String placeholder = "";
        public boolean paragraph;
        public boolean required = true;
    }

    /* ---------------------------------------------------------------- role menus */

    public static final class RoleMenu {
        public String id = "";
        public String name = "";
        public String channel = "";
        public String messageId = "";
        public Message message = Message.embed("Rollen", "Klick auf einen Button, um die Rolle zu bekommen – noch mal klicken nimmt sie wieder weg.", 0xFAA61A);
        /** Only one role of this menu at a time. */
        public boolean single;
        public List<RoleButton> buttons = new ArrayList<>();
    }

    public static final class RoleButton extends Button {
        public String role = "";
    }

    /* ---------------------------------------------------------------- own commands and messages */

    public static final class Command {
        public String name = "";
        public String description = "";
        /** Only the one who used the command sees the answer. */
        public boolean ephemeral;
        public Message response = Message.text("");
    }

    public static final class Post {
        public String id = "";
        public String name = "";
        public String channel = "";
        public String messageId = "";
        public Message message = Message.embed("", "", 0x5865F2);
        /** Link buttons under the message. */
        public List<LinkButton> links = new ArrayList<>();
    }

    public static final class LinkButton {
        public String label = "";
        public String emoji = "";
        public String url = "";
    }

    /* ---------------------------------------------------------------- checking */

    /** Throws IllegalArgumentException with a message for the panel if something breaks Discord's limits. */
    public void validate() {
        if (welcome == null) welcome = new Welcome();
        if (tickets == null) tickets = new Tickets();
        if (roleMenus == null) roleMenus = new ArrayList<>();
        if (commands == null) commands = new ArrayList<>();
        if (messages == null) messages = new ArrayList<>();
        features = FeatureCatalog.sanitize(features);
        for (BotConfig.Command c : commands) {
            String name = c.name == null ? "" : c.name.trim().toLowerCase(java.util.Locale.ROOT);
            FeatureCatalog.FEATURES.stream().filter(f -> name.equals(f.command()) && features.containsKey(f.id()) && features.get(f.id()).enabled)
                    .findFirst().ifPresent(f -> { throw bad("Befehl /" + name + " gibt es schon als Funktion „" + f.name() + "“"); });
        }

        channel(welcome.channel, "Willkommen: Kanal");
        channel(welcome.goodbyeChannel, "Abschied: Kanal");
        message(welcome.message, "Willkommensnachricht", welcome.enabled && !welcome.channel.isBlank());
        message(welcome.dmMessage, "Willkommens-DM", welcome.enabled && welcome.dm);
        message(welcome.goodbye, "Abschiedsnachricht", welcome.goodbyeEnabled);
        roles(welcome.roles, "Willkommen: Rollen", 10);

        Tickets t = tickets;
        channel(t.panelChannel, "Tickets: Kanal für das Panel");
        channel(t.parent, "Tickets: Kategorie");
        channel(t.logChannel, "Tickets: Protokoll-Kanal");
        roles(t.supportRoles, "Tickets: Support-Rollen", 10);
        roles(t.pingRoles, "Tickets: Rollen zum Erwähnen", 5);
        message(t.panel, "Ticket-Panel", t.enabled);
        message(t.opened, "Nachricht im neuen Ticket", t.enabled);
        if (t.maxOpenPerUser < 1 || t.maxOpenPerUser > 10) throw bad("Tickets: offene Tickets pro Person: 1 bis 10");
        t.nameFormat = t.nameFormat == null || t.nameFormat.isBlank() ? "ticket-{number}" : t.nameFormat.trim();
        if (t.nameFormat.length() > 60) throw bad("Tickets: Kanalname zu lang (höchstens 60 Zeichen)");
        if (t.categories == null) t.categories = new ArrayList<>();
        if (t.enabled && t.categories.isEmpty()) throw bad("Tickets: mindestens eine Kategorie anlegen");
        if (t.categories.size() > 25) throw bad("Tickets: höchstens 25 Kategorien");
        Set<String> ids = new HashSet<>();
        for (TicketCategory c : t.categories) {
            id(c.id, "Ticket-Kategorie", ids);
            button(c, "Ticket-Kategorie „" + c.label + "“");
            if (c.description == null) c.description = "";
            if (c.description.length() > 100) throw bad("Ticket-Kategorie „" + c.label + "“: Beschreibung höchstens 100 Zeichen");
            if (c.questions == null) c.questions = new ArrayList<>();
            if (c.questions.size() > 5) throw bad("Ticket-Kategorie „" + c.label + "“: höchstens 5 Fragen (Grenze von Discord)");
            for (Question q : c.questions) {
                if (q.label == null || q.label.isBlank() || q.label.length() > 45) {
                    throw bad("Ticket-Kategorie „" + c.label + "“: jede Frage braucht einen Text mit höchstens 45 Zeichen");
                }
                if (q.placeholder == null) q.placeholder = "";
                if (q.placeholder.length() > 100) throw bad("Frage „" + q.label + "“: Platzhalter höchstens 100 Zeichen");
            }
        }

        if (roleMenus.size() > 20) throw bad("Höchstens 20 Rollen-Menüs");
        Set<String> menuIds = new HashSet<>();
        for (RoleMenu menu : roleMenus) {
            id(menu.id, "Rollen-Menü", menuIds);
            String name = "Rollen-Menü „" + (menu.name == null || menu.name.isBlank() ? menu.id : menu.name) + "“";
            channel(menu.channel, name + ": Kanal");
            message(menu.message, name, true);
            if (menu.buttons == null) menu.buttons = new ArrayList<>();
            if (menu.buttons.isEmpty()) throw bad(name + ": mindestens eine Rolle");
            if (menu.buttons.size() > 25) throw bad(name + ": höchstens 25 Rollen");
            Set<String> menuRoles = new HashSet<>();
            for (RoleButton b : menu.buttons) {
                if (b.role == null || !SNOWFLAKE.matcher(b.role).matches()) throw bad(name + ": jeder Button braucht eine Rolle");
                if (!menuRoles.add(b.role)) throw bad(name + ": eine Rolle ist doppelt");
                button(b, name);
            }
        }

        if (commands.size() > 50) throw bad("Höchstens 50 eigene Befehle");
        Set<String> names = new HashSet<>();
        for (Command c : commands) {
            c.name = c.name == null ? "" : c.name.trim().toLowerCase(java.util.Locale.ROOT);
            if (!COMMAND_NAME.matcher(c.name).matches()) {
                throw bad("Befehl „" + c.name + "“: nur a–z, 0–9, - und _, höchstens 32 Zeichen");
            }
            if (c.name.equals(DiscordService.COMMAND)) throw bad("/" + c.name + " gehört NexoNet selbst");
            if (!names.add(c.name)) throw bad("Befehl /" + c.name + " gibt es doppelt");
            if (c.description == null || c.description.isBlank()) c.description = "Befehl von NexoNet";
            if (c.description.length() > 100) throw bad("/" + c.name + ": Beschreibung höchstens 100 Zeichen");
            message(c.response, "Antwort von /" + c.name, true);
        }

        if (messages.size() > 50) throw bad("Höchstens 50 Nachrichten");
        Set<String> postIds = new HashSet<>();
        for (Post p : messages) {
            id(p.id, "Nachricht", postIds);
            String name = "Nachricht „" + (p.name == null || p.name.isBlank() ? p.id : p.name) + "“";
            channel(p.channel, name + ": Kanal");
            message(p.message, name, true);
            if (p.links == null) p.links = new ArrayList<>();
            if (p.links.size() > 5) throw bad(name + ": höchstens 5 Link-Buttons");
            for (LinkButton l : p.links) {
                if (l.label == null || l.label.isBlank() || l.label.length() > 80) throw bad(name + ": Link-Button braucht eine Beschriftung (höchstens 80 Zeichen)");
                if (l.url == null || !l.url.matches("https?://\\S{3,500}")) throw bad(name + ": Link-Button „" + l.label + "“ braucht eine https-Adresse");
                if (l.emoji == null) l.emoji = "";
            }
        }
    }

    private static IllegalArgumentException bad(String message) {
        return new IllegalArgumentException(message);
    }

    private static void channel(String id, String what) {
        if (id != null && !id.isEmpty() && !SNOWFLAKE.matcher(id).matches()) throw bad(what + ": ungültige Kanal-ID");
    }

    private static void roles(List<String> roles, String what, int max) {
        if (roles == null) return;
        if (roles.size() > max) throw bad(what + ": höchstens " + max);
        for (String role : roles) {
            if (role == null || !SNOWFLAKE.matcher(role).matches()) throw bad(what + ": ungültige Rollen-ID");
        }
    }

    private static void id(String id, String what, Set<String> seen) {
        if (id == null || !ID.matcher(id).matches()) throw bad(what + ": ungültige interne ID");
        if (!seen.add(id)) throw bad(what + ": interne ID doppelt");
    }

    private static void button(Button b, String what) {
        if (b.label == null) b.label = "";
        if (b.emoji == null) b.emoji = "";
        if (b.label.isBlank() && b.emoji.isBlank()) throw bad(what + ": Button braucht Text oder Emoji");
        if (b.label.length() > 80) throw bad(what + ": Button-Text höchstens 80 Zeichen");
        if (b.emoji.length() > 60) throw bad(what + ": ungültiges Emoji");
        if (b.style == null || !STYLES.contains(b.style)) b.style = "primary";
    }

    /** Discord's limits for messages and embeds. */
    static void message(Message m, String what, boolean required) {
        if (m == null) {
            if (required) throw bad(what + ": leer");
            return;
        }
        if (m.content == null) m.content = "";
        if (m.embeds == null) m.embeds = new ArrayList<>();
        if (required && m.isEmpty()) throw bad(what + ": braucht Text oder ein Embed");
        if (m.content.length() > 2000) throw bad(what + ": Text höchstens 2000 Zeichen");
        if (m.embeds.size() > 3) throw bad(what + ": höchstens 3 Embeds");
        int total = 0;
        for (Embed e : m.embeds) {
            if (e.fields == null) e.fields = new ArrayList<>();
            for (String url : new String[] {e.url, e.authorIcon, e.thumbnail, e.image, e.footerIcon}) {
                if (url != null && !url.isBlank() && !url.matches("https?://\\S{3,1000}")) {
                    throw bad(what + ": Links und Bilder brauchen eine http(s)-Adresse");
                }
            }
            total += len(e.title, 256, what + ": Embed-Titel") + len(e.description, 4096, what + ": Embed-Text")
                    + len(e.authorName, 256, what + ": Autor") + len(e.footer, 2048, what + ": Fußzeile");
            if (e.fields.size() > 25) throw bad(what + ": höchstens 25 Felder pro Embed");
            for (Field f : e.fields) {
                total += len(f.name, 256, what + ": Feld-Name") + len(f.value, 1024, what + ": Feld-Inhalt");
            }
            if (e.color > 0xFFFFFF || e.color < -1) throw bad(what + ": ungültige Farbe");
        }
        if (total > 6000) throw bad(what + ": Embeds zusammen höchstens 6000 Zeichen");
    }

    private static int len(String text, int max, String what) {
        if (text == null) return 0;
        if (text.length() > max) throw bad(what + " höchstens " + max + " Zeichen");
        return text.length();
    }
}
