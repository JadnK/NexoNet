package de.jadenk.nexonet.node.discord;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.util.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Every switchable feature of the Discord bot (Discord → Funktionen): what it is called, what it needs and which
 * settings it has. The panel draws its forms from this, the server checks saved settings against it – so a new
 * feature is one entry here plus its behaviour in {@link FeatureRuntime}.
 */
public final class FeatureCatalog {

    public record Category(String id, String label, String description) {
    }

    public record Choice(String value, String label) {
    }

    /**
     * One setting. Types: bool, int, text, textarea, channel, channels, category, voice, role, roles, words,
     * choice, emoji, message, entries (a list of objects with {@code fields}).
     */
    public record Option(String key, String type, String label, String hint, JsonNode defaultValue, Integer min,
                         Integer max, List<Choice> choices, List<Option> fields, boolean required) {
    }

    /** needs: content (Message Content Intent), members (Server Members Intent), voice. */
    public record Feature(String id, String category, String name, String description, List<String> needs,
                          String command, List<Option> options, List<String> placeholders) {
    }

    public static final List<Category> CATEGORIES = List.of(
            new Category("moderation", "Moderation", "Befehle fürs Team – nur sichtbar für Mitglieder mit dem passenden Recht."),
            new Category("automod", "Auto-Mod", "Filtert Nachrichten automatisch. Braucht den „Message Content Intent“."),
            new Category("log", "Server-Log", "Schreibt mit, was auf dem Server passiert."),
            new Category("levels", "Level & XP", "Aktivität belohnen: XP für Nachrichten und Sprachkanal, Level-Rollen, Rangliste."),
            new Category("channels", "Kanäle", "Automatische Helfer für einzelne Kanäle."),
            new Category("voice", "Sprachkanäle", "Eigene Sprachkanäle und Zähler im Kanalnamen."),
            new Category("commands", "Nützliche Befehle", "Slash-Befehle für alle."),
            new Category("fun", "Spaß", "Kleine Befehle für zwischendurch."),
            new Category("network", "NexoNet", "Zeigt das Minecraft-Netzwerk in Discord."),
            new Category("members", "Mitglieder", "Rund um neue und bestehende Mitglieder."));

    public static final List<Feature> FEATURES;
    private static final Map<String, Feature> BY_ID = new LinkedHashMap<>();

    /* ---------------------------------------------------------------- building helpers */

    private static Option bool(String key, String label, boolean def, String hint) {
        return new Option(key, "bool", label, hint, Json.mapper().getNodeFactory().booleanNode(def), null, null, null, null, false);
    }

    private static Option num(String key, String label, int def, int min, int max, String hint) {
        return new Option(key, "int", label, hint, Json.mapper().getNodeFactory().numberNode(def), min, max, null, null, true);
    }

    private static Option text(String key, String label, String def, int max, String hint) {
        return new Option(key, "text", label, hint, Json.mapper().getNodeFactory().textNode(def), 0, max, null, null, false);
    }

    private static Option area(String key, String label, String def, int max, String hint) {
        return new Option(key, "textarea", label, hint, Json.mapper().getNodeFactory().textNode(def), 0, max, null, null, false);
    }

    private static Option ref(String key, String type, String label, boolean required, String hint) {
        JsonNode def = type.endsWith("s") || type.equals("words") ? Json.array() : Json.mapper().getNodeFactory().textNode("");
        return new Option(key, type, label, hint, def, null, type.equals("roles") || type.equals("channels") ? 25 : null, null, null, required);
    }

    private static Option words(String key, String label, int max, String hint, String... def) {
        ArrayNode list = Json.array();
        for (String d : def) list.add(d);
        return new Option(key, "words", label, hint, list, null, max, null, null, false);
    }

    private static Option choice(String key, String label, String def, String hint, String... pairs) {
        List<Choice> choices = new ArrayList<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) choices.add(new Choice(pairs[i], pairs[i + 1]));
        return new Option(key, "choice", label, hint, Json.mapper().getNodeFactory().textNode(def), null, null, choices, null, true);
    }

    private static Option message(String key, String label, BotConfig.Message def, String hint) {
        return new Option(key, "message", label, hint, Json.toTree(def), null, null, null, null, true);
    }

    private static Option entries(String key, String label, int max, String hint, Option... fields) {
        return new Option(key, "entries", label, hint, Json.array(), null, max, null, List.of(fields), false);
    }

    private static final List<String> USER_PH = List.of("user", "user.name", "user.avatar", "server", "members", "date");

    private static Feature f(String id, String category, String name, String description, List<String> needs, String command,
                             List<String> placeholders, Option... options) {
        return new Feature(id, category, name, description, needs, command, List.of(options), placeholders);
    }

    private static List<Option> automod(Option... specific) {
        List<Option> list = new ArrayList<>(List.of(specific));
        list.add(choice("action", "Was passiert", "delete", null,
                "delete", "Nachricht löschen", "warn", "Löschen und verwarnen", "timeout", "Löschen und Timeout"));
        list.add(num("timeoutMinutes", "Timeout (Minuten)", 10, 1, 40320, "Nur bei „Löschen und Timeout“"));
        list.add(bool("notice", "Kurzen Hinweis im Kanal zeigen", true, "Verschwindet nach 6 Sekunden"));
        list.add(ref("exemptRoles", "roles", "Ausgenommene Rollen", false, "Team und Admins sind immer ausgenommen"));
        list.add(ref("exemptChannels", "channels", "Ausgenommene Kanäle", false, null));
        return list;
    }

    private static Feature automodFeature(String id, String name, String description, Option... specific) {
        return new Feature(id, "automod", name, description, List.of("content"), null, automod(specific), List.of());
    }

    private static Feature log(String id, String name, String description, List<String> needs) {
        return f(id, "log", name, description, needs, null, List.of(), ref("channel", "channel", "Log-Kanal", true, null));
    }

    private static Feature command(String id, String category, String name, String command, String description, Option... options) {
        return f(id, category, name, description, List.of(), command, List.of(), options);
    }

    static {
        List<Feature> all = new ArrayList<>();
        List<String> none = List.of();

        /* moderation */
        all.add(command("mod.ban", "moderation", "Bannen", "ban", "/ban Nutzer [Grund] – sperrt dauerhaft und kann die letzten Nachrichten löschen.",
                num("deleteDays", "Nachrichten der letzten Tage löschen", 0, 0, 7, null),
                bool("dm", "Gebannte per DM informieren", true, null)));
        all.add(command("mod.kick", "moderation", "Kicken", "kick", "/kick Nutzer [Grund] – wirft vom Server, Wiederkommen geht per Einladung.",
                bool("dm", "Gekickte per DM informieren", true, null)));
        all.add(command("mod.timeout", "moderation", "Timeout", "timeout", "/timeout Nutzer Minuten [Grund] – stummschalten auf Zeit.",
                num("maxMinutes", "Höchstens (Minuten)", 40320, 1, 40320, "Discord erlaubt bis 28 Tage")));
        all.add(command("mod.untimeout", "moderation", "Timeout aufheben", "untimeout", "/untimeout Nutzer – hebt einen Timeout vorzeitig auf."));
        all.add(command("mod.warn", "moderation", "Verwarnen", "warn", "/warn Nutzer Grund – mit automatischer Strafe ab einer Anzahl Verwarnungen.",
                bool("dm", "Verwarnte per DM informieren", true, null),
                num("threshold", "Strafe ab Verwarnungen", 3, 0, 20, "0 = keine automatische Strafe"),
                choice("punishment", "Strafe", "timeout", null, "timeout", "Timeout", "kick", "Kick", "ban", "Bann"),
                num("punishMinutes", "Timeout (Minuten)", 60, 1, 40320, null)));
        all.add(command("mod.warnings", "moderation", "Verwarnungen ansehen", "warnings", "/warnings Nutzer zeigt alle Verwarnungen, /clearwarns löscht sie."));
        all.add(command("mod.purge", "moderation", "Nachrichten löschen", "purge", "/purge Anzahl [Nutzer] – löscht bis zu 100 Nachrichten der letzten 14 Tage.",
                num("max", "Höchstens pro Befehl", 100, 2, 100, null)));
        all.add(command("mod.slowmode", "moderation", "Slowmode", "slowmode", "/slowmode Sekunden – Wartezeit zwischen Nachrichten im Kanal (0 = aus)."));
        all.add(command("mod.lock", "moderation", "Kanal sperren", "lock", "/lock und /unlock – niemand außer dem Team kann im Kanal schreiben."));
        all.add(f("mod.log", "moderation", "Mod-Log", "Alle Strafen – per Befehl und vom Auto-Mod – landen mit Grund und Team-Mitglied in diesem Kanal.",
                none, null, List.of(), ref("channel", "channel", "Kanal", true, null)));

        /* auto-mod */
        all.add(automodFeature("automod.invites", "Einladungen blocken", "Löscht Einladungen zu anderen Discord-Servern.",
                bool("allowOwn", "Einladungen zu diesem Server erlauben", true, null)));
        all.add(automodFeature("automod.links", "Links blocken", "Löscht Links – außer zu erlaubten Seiten.",
                words("allowed", "Erlaubte Seiten", 50, "z. B. youtube.com – gilt auch für Unterseiten", "youtube.com", "twitch.tv")));
        all.add(automodFeature("automod.words", "Wortfilter", "Löscht Nachrichten mit verbotenen Wörtern. * steht für beliebige Zeichen.",
                words("words", "Verbotene Wörter", 300, "Groß/klein egal, z. B. spam* oder *hack*")));
        all.add(automodFeature("automod.caps", "Großbuchstaben", "Löscht Nachrichten, die fast nur aus Großbuchstaben bestehen.",
                num("minLength", "Ab Länge", 12, 5, 200, null), num("percent", "Anteil Großbuchstaben (%)", 75, 50, 100, null)));
        all.add(automodFeature("automod.spam", "Spam-Schutz", "Greift, wenn jemand zu viele Nachrichten in kurzer Zeit schickt oder dieselbe wiederholt.",
                num("messages", "Nachrichten", 6, 3, 30, null), num("seconds", "in Sekunden", 8, 2, 60, null),
                num("duplicates", "Gleiche Nachricht höchstens", 3, 2, 10, "hintereinander")));
        all.add(automodFeature("automod.mentions", "Massen-Erwähnungen", "Löscht Nachrichten mit zu vielen Erwähnungen.",
                num("max", "Höchstens Erwähnungen", 5, 1, 50, null), bool("everyone", "@everyone/@here von Mitgliedern blocken", true, null)));
        all.add(automodFeature("automod.emojis", "Emoji-Spam", "Löscht Nachrichten mit zu vielen Emojis.",
                num("max", "Höchstens Emojis", 10, 3, 100, null)));
        all.add(automodFeature("automod.lines", "Zeilenflut", "Löscht sehr lange Nachrichten mit vielen Zeilen.",
                num("max", "Höchstens Zeilen", 15, 3, 100, null)));

        /* logs */
        all.add(f("log.messageDelete", "log", "Gelöschte Nachrichten", "Zeigt Inhalt und Verfasser gelöschter Nachrichten (der letzten 5000).",
                List.of("content"), null, List.of(), ref("channel", "channel", "Log-Kanal", true, null)));
        all.add(f("log.messageEdit", "log", "Bearbeitete Nachrichten", "Zeigt vorher und nachher.",
                List.of("content"), null, List.of(), ref("channel", "channel", "Log-Kanal", true, null)));
        all.add(log("log.join", "Beitritte", "Mit Kontoalter – neue Konten werden markiert.", List.of("members")));
        all.add(log("log.leave", "Austritte", "Mit der Zeit, die jemand auf dem Server war.", List.of("members")));
        all.add(log("log.bans", "Banns", "Banns und Entbannungen.", none));
        all.add(log("log.roles", "Rollen-Änderungen", "Welche Rollen jemand bekommen oder verloren hat.", List.of("members")));
        all.add(log("log.nicknames", "Spitznamen", "Alte und neue Spitznamen.", List.of("members")));
        all.add(log("log.timeouts", "Timeouts", "Wer wie lange stumm ist.", List.of("members")));
        all.add(log("log.voice", "Sprachkanäle", "Betreten, Verlassen und Wechseln von Sprachkanälen.", List.of("voice")));
        all.add(log("log.channels", "Kanäle", "Angelegte und gelöschte Kanäle.", none));

        /* levels */
        all.add(f("level.xp", "levels", "XP für Nachrichten", "Pro Nachricht zufällig XP – mit Abklingzeit, damit Spam nichts bringt.",
                none, null, List.of(),
                num("min", "XP mindestens", 15, 1, 500, null), num("max", "XP höchstens", 25, 1, 500, null),
                num("cooldown", "Abklingzeit (Sekunden)", 60, 0, 3600, null),
                ref("noXpChannels", "channels", "Kanäle ohne XP", false, null), ref("noXpRoles", "roles", "Rollen ohne XP", false, null)));
        all.add(f("level.voice", "levels", "XP im Sprachkanal", "XP pro Minute im Sprachkanal (nicht allein, nicht stumm).",
                List.of("voice"), null, List.of(), num("perMinute", "XP pro Minute", 5, 1, 100, null)));
        all.add(f("level.announce", "levels", "Level-Aufstieg", "Nachricht, wenn jemand ein Level aufsteigt.",
                none, null, List.of("user", "user.name", "level", "xp", "server"),
                ref("channel", "channel", "Kanal", false, "Leer = im Kanal der Nachricht"),
                message("message", "Nachricht", BotConfig.Message.text("🎉 {user} ist jetzt **Level {level}**!"), null)));
        all.add(f("level.rewards", "levels", "Level-Rollen", "Rollen ab einem Level.",
                none, null, List.of(),
                entries("rewards", "Belohnungen", 50, null, num("level", "Ab Level", 5, 1, 500, null), ref("role", "role", "Rolle", true, null)),
                bool("stack", "Frühere Level-Rollen behalten", true, "Aus: nur die höchste Rolle")));
        all.add(command("level.rank", "levels", "/rank", "rank", "Zeigt Level, XP und Platz – von sich oder jemand anderem."));
        all.add(command("level.leaderboard", "levels", "/leaderboard", "leaderboard", "Die zehn Aktivsten des Servers."));

        /* channels */
        all.add(f("auto.responder", "channels", "Auto-Antworten", "Antwortet auf Stichwörter, z. B. „ip“ → Serveradresse.",
                List.of("content"), null, List.of("user", "user.name", "server"),
                entries("rules", "Regeln", 50, null,
                        text("trigger", "Stichwort", "", 100, null),
                        choice("match", "Wann", "contains", null, "contains", "enthält", "exact", "genau", "starts", "beginnt mit"),
                        area("response", "Antwort", "", 2000, null), bool("reply", "Als Antwort", true, null)),
                num("cooldown", "Pro Kanal höchstens alle (Sekunden)", 20, 0, 3600, null)));
        all.add(f("auto.react", "channels", "Auto-Reaktionen", "Reagiert mit Emojis auf Stichwörter oder auf jede Nachricht in einem Kanal.",
                List.of("content"), null, List.of(),
                entries("rules", "Regeln", 50, null, text("trigger", "Stichwort", "", 100, "Leer = jede Nachricht"),
                        ref("channel", "channel", "Nur in Kanal", false, null), text("emoji", "Emoji", "👍", 60, null))));
        all.add(f("channel.sticky", "channels", "Angeheftete Nachricht", "Hält eine Nachricht immer ganz unten im Kanal.",
                none, null, List.of(),
                entries("stickies", "Kanäle", 20, null, ref("channel", "channel", "Kanal", true, null), area("text", "Text", "", 2000, null))));
        all.add(f("channel.suggestions", "channels", "Vorschläge", "Nachrichten im Vorschlagskanal werden zu einem Embed mit Abstimmung und eigenem Thread.",
                none, null, List.of(),
                ref("channel", "channel", "Vorschlagskanal", true, null), bool("thread", "Thread für die Diskussion", true, null),
                text("up", "Dafür-Emoji", "👍", 60, null), text("down", "Dagegen-Emoji", "👎", 60, null)));
        all.add(f("channel.autopublish", "channels", "Automatisch veröffentlichen", "Neue Nachrichten in Ankündigungskanälen werden sofort an folgende Server verteilt.",
                none, null, List.of(), ref("channels", "channels", "Ankündigungskanäle", true, null)));
        all.add(f("channel.autothread", "channels", "Auto-Threads", "Jede Nachricht im Kanal bekommt einen eigenen Thread.",
                none, null, List.of(), ref("channels", "channels", "Kanäle", true, null), text("name", "Thread-Name", "Diskussion: {user.name}", 100, null)));
        all.add(f("channel.autodelete", "channels", "Auto-Löschen", "Löscht Nachrichten nach einer Zeit – z. B. in einem Befehlskanal.",
                none, null, List.of(),
                entries("channels", "Kanäle", 20, null, ref("channel", "channel", "Kanal", true, null),
                        num("seconds", "Nach Sekunden", 60, 5, 86400, null), bool("keepPinned", "Angepinnte behalten", true, null))));
        all.add(f("channel.counting", "channels", "Zählen", "Das Zählspiel: jede Nachricht ist die nächste Zahl, niemand zweimal hintereinander.",
                List.of("content"), null, List.of(), ref("channel", "channel", "Kanal", true, null),
                bool("resetOnFail", "Bei Fehler von vorn", true, null)));
        all.add(f("channel.mediaonly", "channels", "Nur Bilder & Links", "In diesen Kanälen bleiben nur Nachrichten mit Bild, Video, Datei oder Link.",
                List.of("content"), null, List.of(), ref("channels", "channels", "Kanäle", true, null)));
        all.add(f("members.verify", "members", "Verifizierung", "Ein Button „Regeln akzeptieren“ gibt eine Rolle – nach dem Speichern unter dieser Funktion senden.",
                none, null, List.of("server"),
                ref("channel", "channel", "Kanal", true, null), ref("role", "role", "Rolle", true, null),
                text("button", "Button-Text", "Regeln akzeptieren", 80, null),
                message("message", "Nachricht", BotConfig.Message.embed("Willkommen!", "Lies die Regeln und klick dann unten, um freigeschaltet zu werden.", 0x3BA55D), null)));

        /* voice */
        all.add(f("voice.temp", "voice", "Eigene Sprachkanäle", "Wer den „Join to create“-Kanal betritt, bekommt einen eigenen Kanal. Leer wird er gelöscht.",
                List.of("voice"), null, List.of(),
                ref("lobby", "voice", "Join-to-create-Kanal", true, null), ref("category", "category", "Kategorie für neue Kanäle", false, null),
                text("name", "Kanalname", "🔊 {user.name}", 100, null), num("limit", "Platzlimit", 0, 0, 99, "0 = ohne Limit"),
                bool("ownerManage", "Besitzer darf den Kanal verwalten", true, null)));
        all.add(f("voice.stats", "voice", "Zähler-Kanäle", "Kanalnamen zeigen Zahlen, z. B. „👥 Mitglieder: 1284“. Alle 10 Minuten aktuell (Grenze von Discord).",
                none, null, List.of(),
                entries("counters", "Zähler", 10, "Platzhalter: {members}, {online}, {players}, {services}",
                        ref("channel", "voice", "Kanal", true, null), text("format", "Name", "👥 Mitglieder: {members}", 100, null))));

        /* commands */
        all.add(command("cmd.ping", "commands", "/ping", "ping", "Antwortet mit der Reaktionszeit des Bots."));
        all.add(command("cmd.serverinfo", "commands", "/serverinfo", "serverinfo", "Mitglieder, Kanäle, Rollen, Boosts und Alter des Servers."));
        all.add(command("cmd.userinfo", "commands", "/userinfo", "userinfo", "Beitritt, Kontoalter und Rollen eines Mitglieds."));
        all.add(command("cmd.avatar", "commands", "/avatar", "avatar", "Zeigt das Profilbild groß."));
        all.add(command("cmd.poll", "commands", "/poll", "poll", "Umfrage mit bis zu 5 Antworten als Buttons – mit Live-Ergebnis.",
                num("maxHours", "Läuft höchstens (Stunden)", 168, 1, 720, null)));
        all.add(command("cmd.giveaway", "commands", "/giveaway", "giveaway", "Gewinnspiel mit Teilnehmen-Button; am Ende werden Gewinner gezogen. Nur fürs Team.",
                ref("role", "role", "Nur mit Rolle teilnehmen", false, null)));
        all.add(command("cmd.remind", "commands", "/remind", "remind", "Erinnert nach einer Zeit per Erwähnung im Kanal.",
                num("maxHours", "Höchstens (Stunden)", 720, 1, 8760, null)));
        all.add(command("cmd.say", "commands", "/say", "say", "Das Team lässt den Bot etwas schreiben."));

        /* fun */
        all.add(command("fun.coinflip", "fun", "/coinflip", "coinflip", "Kopf oder Zahl."));
        all.add(command("fun.roll", "fun", "/roll", "roll", "Würfel mit beliebig vielen Seiten."));
        all.add(command("fun.8ball", "fun", "/8ball", "8ball", "Die magische Kugel beantwortet jede Ja/Nein-Frage."));
        all.add(command("fun.choose", "fun", "/choose", "choose", "Wählt zufällig aus mehreren Möglichkeiten (mit Komma trennen)."));

        /* network */
        all.add(command("nexo.status", "network", "/status", "status", "Spieler online und laufende Server des Netzwerks.",
                text("address", "Serveradresse", "", 100, "Wird mit angezeigt, z. B. play.greenore.de")));
        all.add(command("nexo.online", "network", "/online", "online", "Liste der Spieler, die gerade online sind – nach Server."));
        all.add(f("nexo.presence", "network", "Bot-Status", "Der Bot zeigt die Spielerzahl als Status, z. B. „Spielt: 42 Spieler online“.",
                none, null, List.of(), text("format", "Text", "{players} Spieler online", 100, "{players}, {services}"),
                choice("type", "Art", "0", null, "0", "Spielt", "3", "Schaut", "2", "Hört zu")));

        /* members */
        all.add(f("members.boost", "members", "Boost-Danke", "Bedankt sich, wenn jemand den Server boostet.",
                List.of("members"), null, USER_PH, ref("channel", "channel", "Kanal", true, null),
                message("message", "Nachricht", BotConfig.Message.embed("Danke für den Boost! 💜", "{user} hat **{server}** geboostet.", 0xF47FFF), null)));
        all.add(f("members.botrole", "members", "Rolle für Bots", "Neue Bots bekommen diese Rolle statt der Willkommens-Rollen.",
                List.of("members"), null, List.of(), ref("role", "role", "Rolle", true, null)));
        all.add(f("members.rejoin", "members", "Rollen beim Wiederkommen", "Wer den Server verlässt und wiederkommt, bekommt seine Rollen zurück.",
                List.of("members"), null, List.of(), ref("exclude", "roles", "Diese Rollen nicht zurückgeben", false, null)));
        all.add(f("members.accountage", "members", "Neue Konten", "Konten, die jünger sind als X Tage, werden gekickt oder bekommen eine Rolle.",
                List.of("members"), null, List.of(), num("days", "Mindestalter (Tage)", 7, 1, 365, null),
                choice("action", "Was passiert", "role", null, "role", "Rolle geben", "kick", "Kicken"),
                ref("role", "role", "Rolle", false, "Bei „Rolle geben“")));

        FEATURES = List.copyOf(all);
        for (Feature feature : FEATURES) {
            if (BY_ID.put(feature.id(), feature) != null) throw new IllegalStateException("doppelt: " + feature.id());
        }
    }

    private FeatureCatalog() {
    }

    public static Optional<Feature> find(String id) {
        return Optional.ofNullable(BY_ID.get(id));
    }

    /* ---------------------------------------------------------------- checking saved settings */

    /** Keeps known features and options only, fills in defaults and checks every value. */
    static Map<String, BotConfig.FeatureState> sanitize(Map<String, BotConfig.FeatureState> input) {
        Map<String, BotConfig.FeatureState> out = new LinkedHashMap<>();
        if (input == null) return out;
        for (Map.Entry<String, BotConfig.FeatureState> e : input.entrySet()) {
            Feature feature = BY_ID.get(e.getKey());
            if (feature == null || e.getValue() == null) continue;
            BotConfig.FeatureState state = new BotConfig.FeatureState();
            state.enabled = e.getValue().enabled;
            state.options = options(feature.options(), e.getValue().options, feature.name(), state.enabled);
            out.put(feature.id(), state);
        }
        return out;
    }

    static ObjectNode defaults(Feature feature) {
        return options(feature.options(), null, feature.name(), false);
    }

    private static ObjectNode options(List<Option> schema, JsonNode given, String where, boolean enabled) {
        ObjectNode out = Json.object();
        for (Option o : schema) {
            JsonNode v = given == null ? null : given.get(o.key());
            out.set(o.key(), value(o, v == null || v.isNull() ? o.defaultValue() : v, where, enabled));
        }
        return out;
    }

    private static IllegalArgumentException bad(String where, Option o, String problem) {
        return new IllegalArgumentException(where + " – " + o.label() + ": " + problem);
    }

    private static JsonNode value(Option o, JsonNode v, String where, boolean enabled) {
        var nodes = Json.mapper().getNodeFactory();
        switch (o.type()) {
            case "bool":
                return nodes.booleanNode(v.asBoolean(o.defaultValue().asBoolean()));
            case "int": {
                if (!v.isNumber() && !(v.isTextual() && v.asText().matches("-?\\d{1,9}"))) throw bad(where, o, "keine Zahl");
                int n = v.asInt();
                if (o.min() != null && n < o.min() || o.max() != null && n > o.max()) {
                    throw bad(where, o, "zwischen " + o.min() + " und " + o.max());
                }
                return nodes.numberNode(n);
            }
            case "text", "textarea", "emoji": {
                String s = v.isTextual() ? v.asText() : v.isNumber() ? v.asText() : "";
                if (o.max() != null && s.length() > o.max()) throw bad(where, o, "höchstens " + o.max() + " Zeichen");
                return nodes.textNode(s);
            }
            case "choice": {
                String s = v.asText("");
                if (o.choices().stream().noneMatch(c -> c.value().equals(s))) return o.defaultValue();
                return nodes.textNode(s);
            }
            case "channel", "category", "voice", "role": {
                String s = v.asText("").trim();
                if (!s.isEmpty() && !BotConfig.SNOWFLAKE.matcher(s).matches()) throw bad(where, o, "ungültige ID");
                if (s.isEmpty() && o.required() && enabled) throw bad(where, o, "bitte auswählen");
                return nodes.textNode(s);
            }
            case "channels", "roles": {
                ArrayNode list = Json.array();
                if (v.isArray()) {
                    for (JsonNode id : v) {
                        String s = id.asText("").trim();
                        if (!BotConfig.SNOWFLAKE.matcher(s).matches()) throw bad(where, o, "ungültige ID");
                        if (list.size() >= 25) throw bad(where, o, "höchstens 25");
                        list.add(s);
                    }
                }
                if (list.isEmpty() && o.required() && enabled) throw bad(where, o, "mindestens einen auswählen");
                return list;
            }
            case "words": {
                ArrayNode list = Json.array();
                if (v.isArray()) {
                    for (JsonNode w : v) {
                        String s = w.asText("").trim();
                        if (s.isEmpty()) continue;
                        if (s.length() > 100) throw bad(where, o, "Eintrag höchstens 100 Zeichen");
                        list.add(s);
                    }
                }
                if (o.max() != null && list.size() > o.max()) throw bad(where, o, "höchstens " + o.max() + " Einträge");
                return list;
            }
            case "message": {
                BotConfig.Message m;
                try {
                    m = Json.mapper().treeToValue(v, BotConfig.Message.class);
                } catch (Exception e) {
                    throw bad(where, o, "ungültige Nachricht");
                }
                BotConfig.message(m, where + " – " + o.label(), enabled);
                return Json.toTree(m);
            }
            case "entries": {
                ArrayNode list = Json.array();
                if (v.isArray()) {
                    int i = 0;
                    for (JsonNode entry : v) {
                        i++;
                        if (o.max() != null && i > o.max()) throw bad(where, o, "höchstens " + o.max() + " Einträge");
                        list.add(options(o.fields(), entry, where + " – " + o.label() + " " + i, enabled));
                    }
                }
                return list;
            }
            default:
                throw new IllegalStateException(o.type());
        }
    }

    /** What the panel needs to draw the forms. */
    static ObjectNode describe() {
        ObjectNode out = Json.object();
        out.set("categories", Json.toTree(CATEGORIES));
        out.set("features", Json.toTree(FEATURES));
        return out;
    }
}
