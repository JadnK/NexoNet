package de.jadenk.nexonet.node.discord;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.util.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The bot's own features from {@link BotConfig}: welcome and goodbye, tickets, role menus, own slash commands and
 * messages built in the panel. Buttons and forms of NexoNet carry custom ids starting with {@code nx:}; anything else
 * belongs to another bot and is left alone.
 */
public final class BotFeatures {
    private static final Logger LOG = LoggerFactory.getLogger(BotFeatures.class);
    static final String SETTING = "discord.bot";
    static final String COMMAND_IDS = "discord.bot.commandIds";

    private static final long VIEW = 1L << 10;
    private static final long SEND = 1L << 11;
    private static final long EMBED = 1L << 14;
    private static final long ATTACH = 1L << 15;
    private static final long HISTORY = 1L << 16;
    private static final long ADMINISTRATOR = 1L << 3;
    private static final long MANAGE_CHANNELS = 1L << 4;
    private static final int EPHEMERAL = 64;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault());

    /** A ticket as the panel shows it. */
    public record Ticket(long id, String channelId, String userId, String userName, String category, List<Answer> answers,
                         long openedAt, String claimedBy, Long closedAt, String closedBy, boolean hasTranscript) {
    }

    public record Answer(String question, String answer) {
    }

    private final SettingsService settings;
    private final Database db;
    private final Supplier<DiscordClient> client;
    private final Supplier<String> guild;
    private final ScheduledExecutorService worker;
    private volatile String applicationId = "";
    private volatile String botUserId = "";
    private volatile String guildName = "";
    private volatile String cachedJson;
    private volatile BotConfig cached;
    final FeatureRuntime runtime;

    BotFeatures(SettingsService settings, Database db, Supplier<DiscordClient> client, Supplier<String> guild,
                ScheduledExecutorService worker) {
        this(settings, db, client, guild, worker, null);
    }

    BotFeatures(SettingsService settings, Database db, Supplier<DiscordClient> client, Supplier<String> guild,
                ScheduledExecutorService worker, FeatureRuntime.Network network) {
        this.settings = settings;
        this.db = db;
        this.client = client;
        this.guild = guild;
        this.worker = worker;
        this.runtime = new FeatureRuntime(this, db, client, guild, worker, network != null ? network : new FeatureRuntime.Network() {
            @Override
            public int players() {
                return 0;
            }

            @Override
            public int services() {
                return 0;
            }

            @Override
            public Map<String, List<String>> playersByServer() {
                return Map.of();
            }
        });
    }

    String guildName() {
        return guildName;
    }

    /* ---------------------------------------------------------------- config */

    /** Parsed once per change – every message of the server asks for it. Callers must not change it. */
    BotConfig config() {
        String json = settings.get(SETTING);
        BotConfig hit = cached;
        if (hit != null && json != null && json.equals(cachedJson)) return hit;
        BotConfig fresh = load(json);
        cachedJson = json;
        cached = fresh;
        return fresh;
    }

    /** A private copy to change and store – also what leaves this class. */
    BotConfig copy() {
        return load(settings.get(SETTING));
    }

    private static BotConfig load(String json) {
        BotConfig config = json == null || json.isBlank() ? new BotConfig() : Json.read(json, BotConfig.class);
        try {
            config.validate();
        } catch (IllegalArgumentException e) {
            // an old or hand-edited value: the panel shows it, the bot uses what it can
        }
        return config;
    }

    /** Stores the config from the panel; message ids the bot learned stay when the panel sends none. */
    synchronized BotConfig save(BotConfig next) {
        next.validate();
        BotConfig current = copy();
        if (next.tickets.panelMessageId == null || next.tickets.panelMessageId.isBlank()) {
            next.tickets.panelMessageId = current.tickets.panelChannel.equals(next.tickets.panelChannel) ? current.tickets.panelMessageId : "";
        }
        for (BotConfig.RoleMenu menu : next.roleMenus) {
            current.roleMenus.stream().filter(m -> m.id.equals(menu.id) && m.channel.equals(menu.channel)).findFirst()
                    .ifPresent(m -> { if (menu.messageId == null || menu.messageId.isBlank()) menu.messageId = m.messageId; });
        }
        for (BotConfig.Post post : next.messages) {
            current.messages.stream().filter(p -> p.id.equals(post.id) && p.channel.equals(post.channel)).findFirst()
                    .ifPresent(p -> { if (post.messageId == null || post.messageId.isBlank()) post.messageId = p.messageId; });
        }
        settings.set(SETTING, Json.write(next));
        worker.execute(this::syncCommandsQuietly);
        return next;
    }

    private synchronized void store(BotConfig config) {
        settings.set(SETTING, Json.write(config));
    }

    /* ---------------------------------------------------------------- lifecycle */

    void onReady(String applicationId, String guildName) {
        this.applicationId = applicationId;
        this.guildName = guildName;
        try {
            botUserId = requireClient().get("/users/@me").path("id").asText(applicationId);
        } catch (IOException e) {
            botUserId = applicationId;
        }
        runtime.onReady(botUserId);
        runtime.presence();
        syncCommandsQuietly();
    }

    private void syncCommandsQuietly() {
        try {
            syncCommands();
        } catch (IOException | RuntimeException e) {
            LOG.warn("Discord: eigene Befehle nicht angelegt: {}", e.getMessage());
        }
    }

    /** Creates or updates the own slash commands and removes the ones deleted in the panel – never other commands. */
    synchronized void syncCommands() throws IOException {
        DiscordClient c = client.get();
        if (c == null || applicationId.isBlank() || guild.get().isBlank()) return;
        Map<String, String> known = new LinkedHashMap<>();
        String stored = settings.get(COMMAND_IDS);
        if (stored != null && !stored.isBlank()) known.putAll(Json.read(stored, new TypeReference<Map<String, String>>() { }));
        String base = "/applications/" + applicationId + "/guilds/" + guild.get() + "/commands";
        Map<String, String> now = new LinkedHashMap<>();
        BotConfig config = config();
        for (BotConfig.Command command : config.commands) {
            ObjectNode body = Json.object().put("name", command.name).put("description", command.description).put("type", 1);
            now.put(command.name, c.post(base, body).path("id").asText(known.getOrDefault(command.name, "")));
        }
        for (ObjectNode body : FeatureCommands.definitions(config)) {
            String name = body.path("name").asText();
            if (now.containsKey(name)) continue;
            now.put(name, c.post(base, body).path("id").asText(known.getOrDefault(name, "")));
        }
        for (Map.Entry<String, String> old : known.entrySet()) {
            if (!now.containsKey(old.getKey()) && !old.getValue().isBlank()) {
                try {
                    c.delete(base + "/" + old.getValue());
                } catch (DiscordClient.DiscordException e) {
                    if (e.status() != 404) throw e;
                }
            }
        }
        settings.set(COMMAND_IDS, Json.write(now));
    }

    /* ---------------------------------------------------------------- welcome and goodbye */

    void onMemberAdd(JsonNode d) throws IOException {
        if (!guild.get().equals(d.path("guild_id").asText())) return;
        JsonNode user = d.path("user");
        if (user.path("bot").asBoolean(false)) return;
        BotConfig.Welcome w = config().welcome;
        if (!w.enabled) return;
        DiscordClient c = requireClient();
        Map<String, String> values = userValues(user);
        values.put("members", memberCount());
        String userId = user.path("id").asText();
        for (String role : w.roles) {
            try {
                c.put("/guilds/" + guild.get() + "/members/" + userId + "/roles/" + role);
            } catch (DiscordClient.DiscordException e) {
                LOG.warn("Discord: Rolle {} für neues Mitglied nicht vergeben: {}", role, e.getMessage());
            }
        }
        if (!w.channel.isBlank()) {
            ObjectNode body = BotMessages.render(w.message, values);
            BotMessages.allowMentions(body, List.of(userId), List.of());
            c.post("/channels/" + w.channel + "/messages", body);
        }
        if (w.dm) {
            try {
                String dm = c.post("/users/@me/channels", Json.object().put("recipient_id", userId)).path("id").asText();
                c.post("/channels/" + dm + "/messages", BotMessages.render(w.dmMessage, values));
            } catch (DiscordClient.DiscordException e) {
                // DMs closed: nothing to do
            }
        }
    }

    void onMemberRemove(JsonNode d) throws IOException {
        if (!guild.get().equals(d.path("guild_id").asText())) return;
        JsonNode user = d.path("user");
        if (user.path("bot").asBoolean(false)) return;
        BotConfig.Welcome w = config().welcome;
        if (!w.goodbyeEnabled || w.goodbyeChannel.isBlank()) return;
        Map<String, String> values = userValues(user);
        values.put("members", memberCount());
        requireClient().post("/channels/" + w.goodbyeChannel + "/messages", BotMessages.render(w.goodbye, values));
    }

    /** Posts the welcome message with the bot itself as the new member – to see how it looks. */
    void testWelcome(String kind) throws IOException {
        BotConfig.Welcome w = config().welcome;
        DiscordClient c = requireClient();
        JsonNode me = c.get("/users/@me");
        Map<String, String> values = userValues(me);
        values.put("members", memberCount());
        String channel = kind.equals("goodbye") ? w.goodbyeChannel : w.channel;
        if (channel.isBlank()) throw new IOException("Erst einen Kanal wählen und speichern");
        c.post("/channels/" + channel + "/messages", BotMessages.render(kind.equals("goodbye") ? w.goodbye : w.message, values));
    }

    /* ---------------------------------------------------------------- publishing */

    /** Sends the ticket panel, a role menu or a message – or updates it where it already is. Returns the message id. */
    synchronized String publish(String kind, String id) throws IOException {
        if (kind.equals("feature")) {
            if (!"members.verify".equals(id)) throw new IllegalArgumentException("Diese Funktion hat nichts zum Senden");
            return runtime.commands.publishVerify();
        }
        BotConfig config = copy();
        Map<String, String> values = baseValues();
        switch (kind) {
            case "tickets" -> {
                BotConfig.Tickets t = config.tickets;
                if (t.panelChannel.isBlank()) throw new IOException("Erst den Kanal für das Panel wählen und speichern");
                ObjectNode body = BotMessages.render(t.panel, values);
                List<ObjectNode> buttons = new ArrayList<>();
                for (BotConfig.TicketCategory category : t.categories) buttons.add(BotMessages.button(category, "nx:to:" + category.id));
                body.set("components", BotMessages.rows(buttons));
                t.panelMessageId = send(t.panelChannel, t.panelMessageId, body);
                store(config);
                return t.panelMessageId;
            }
            case "role" -> {
                BotConfig.RoleMenu menu = config.roleMenus.stream().filter(m -> m.id.equals(id)).findFirst()
                        .orElseThrow(() -> new IOException("Rollen-Menü nicht gefunden – erst speichern"));
                if (menu.channel.isBlank()) throw new IOException("Erst einen Kanal wählen und speichern");
                ObjectNode body = BotMessages.render(menu.message, values);
                List<ObjectNode> buttons = new ArrayList<>();
                for (BotConfig.RoleButton b : menu.buttons) buttons.add(BotMessages.button(b, "nx:r:" + menu.id + ":" + b.role));
                body.set("components", BotMessages.rows(buttons));
                menu.messageId = send(menu.channel, menu.messageId, body);
                store(config);
                return menu.messageId;
            }
            case "message" -> {
                BotConfig.Post post = config.messages.stream().filter(p -> p.id.equals(id)).findFirst()
                        .orElseThrow(() -> new IOException("Nachricht nicht gefunden – erst speichern"));
                if (post.channel.isBlank()) throw new IOException("Erst einen Kanal wählen und speichern");
                ObjectNode body = BotMessages.render(post.message, values);
                List<ObjectNode> links = new ArrayList<>();
                for (BotConfig.LinkButton l : post.links) links.add(BotMessages.link(l));
                body.set("components", BotMessages.rows(links));
                post.messageId = send(post.channel, post.messageId, body);
                store(config);
                return post.messageId;
            }
            default -> throw new IllegalArgumentException("Unbekannt: " + kind);
        }
    }

    /** Edits the message if it is still there, otherwise posts a new one. */
    private String send(String channel, String messageId, ObjectNode body) throws IOException {
        DiscordClient c = requireClient();
        if (messageId != null && !messageId.isBlank()) {
            try {
                c.patch("/channels/" + channel + "/messages/" + messageId, body);
                return messageId;
            } catch (DiscordClient.DiscordException e) {
                if (e.status() != 404) throw e; // deleted in Discord: post it again
            }
        }
        return c.post("/channels/" + channel + "/messages", body).path("id").asText();
    }

    /* ---------------------------------------------------------------- interactions */

    /** True if the interaction was one of ours. */
    boolean onInteraction(JsonNode d) throws IOException {
        int type = d.path("type").asInt();
        if (type == 2) {
            String name = d.path("data").path("name").asText();
            Optional<BotConfig.Command> command = config().commands.stream().filter(c -> c.name.equals(name)).findFirst();
            if (command.isEmpty()) return guild.get().equals(d.path("guild_id").asText()) && runtime.commands.onCommand(d, name);
            ObjectNode body = BotMessages.render(command.get().response, interactionValues(d));
            if (command.get().ephemeral) body.put("flags", EPHEMERAL);
            respond(d, 4, body);
            return true;
        }
        String customId = d.path("data").path("custom_id").asText();
        if (!customId.startsWith("nx:")) return false;
        if (!guild.get().equals(d.path("guild_id").asText())) {
            respond(d, 4, ephemeral("Das geht nur auf dem Discord-Server des Netzwerks."));
            return true;
        }
        String[] parts = customId.split(":");
        switch (parts[1]) {
            case "to" -> openTicket(d, parts.length > 2 ? parts[2] : "", null);
            case "tf" -> openTicket(d, parts.length > 2 ? parts[2] : "", formAnswers(d));
            case "tc" -> askClose(d);
            case "tcy" -> closeTicket(d);
            case "tk" -> claimTicket(d);
            case "r" -> toggleRole(d, parts.length > 2 ? parts[2] : "", parts.length > 3 ? parts[3] : "");
            default -> {
                if (!runtime.commands.onComponent(d, parts)) respond(d, 4, ephemeral("Dieser Button ist veraltet."));
            }
        }
        return true;
    }

    private void respond(JsonNode d, int type, ObjectNode data) throws IOException {
        ObjectNode response = Json.object().put("type", type);
        if (data != null) response.set("data", data);
        requireClient().post("/interactions/" + d.path("id").asText() + "/" + d.path("token").asText() + "/callback", response);
    }

    private void editOriginal(JsonNode d, ObjectNode data) throws IOException {
        requireClient().patch("/webhooks/" + d.path("application_id").asText(applicationId) + "/" + d.path("token").asText()
                + "/messages/@original", data);
    }

    private static ObjectNode ephemeral(String text) {
        ObjectNode data = Json.object().put("content", text).put("flags", EPHEMERAL);
        data.putObject("allowed_mentions").putArray("parse");
        return data;
    }

    /* ---------------------------------------------------------------- tickets */

    private void openTicket(JsonNode d, String categoryId, List<Answer> answers) throws IOException {
        BotConfig.Tickets t = config().tickets;
        Optional<BotConfig.TicketCategory> category = t.categories.stream().filter(c -> c.id.equals(categoryId)).findFirst();
        if (!t.enabled || category.isEmpty()) {
            respond(d, 4, ephemeral("Tickets sind gerade geschlossen."));
            return;
        }
        JsonNode user = d.path("member").path("user");
        String userId = user.path("id").asText();
        List<String> open = db.query("SELECT channel_id FROM discord_tickets WHERE user_id = ? AND closed_at IS NULL AND channel_id <> ''",
                rs -> rs.getString(1), userId);
        if (open.size() >= t.maxOpenPerUser) {
            respond(d, 4, ephemeral("Du hast schon ein offenes Ticket: <#" + open.get(0) + ">"));
            return;
        }
        BotConfig.TicketCategory cat = category.get();
        if (answers == null && !cat.questions.isEmpty()) {
            ObjectNode modal = Json.object().put("custom_id", "nx:tf:" + cat.id)
                    .put("title", cut(cat.label.isBlank() ? "Ticket" : cat.label, 45));
            ArrayNode rows = modal.putArray("components");
            for (int i = 0; i < cat.questions.size(); i++) {
                BotConfig.Question q = cat.questions.get(i);
                ObjectNode input = Json.object().put("type", 4).put("custom_id", "q" + i).put("label", q.label)
                        .put("style", q.paragraph ? 2 : 1).put("required", q.required).put("max_length", q.paragraph ? 1500 : 200);
                if (!q.placeholder.isBlank()) input.put("placeholder", q.placeholder);
                rows.addObject().put("type", 1).putArray("components").add(input);
            }
            respond(d, 9, modal);
            return;
        }
        respond(d, 5, Json.object().put("flags", EPHEMERAL));
        try {
            String channel = createTicket(t, cat, user, answers == null ? List.of() : answers);
            editOriginal(d, Json.object().put("content", "Dein Ticket ist offen: <#" + channel + ">"));
        } catch (IOException e) {
            editOriginal(d, Json.object().put("content", "Das Ticket konnte nicht angelegt werden. Sag bitte dem Team Bescheid."));
            throw e;
        }
    }

    private List<Answer> formAnswers(JsonNode d) {
        String categoryId = d.path("data").path("custom_id").asText().replaceFirst("^nx:tf:", "");
        List<BotConfig.Question> questions = config().tickets.categories.stream().filter(c -> c.id.equals(categoryId))
                .findFirst().map(c -> c.questions).orElse(List.of());
        List<Answer> answers = new ArrayList<>();
        for (JsonNode row : d.path("data").path("components")) {
            for (JsonNode input : row.path("components")) {
                int index = Integer.parseInt(input.path("custom_id").asText("q0").substring(1));
                String question = index < questions.size() ? questions.get(index).label : "Frage " + (index + 1);
                answers.add(new Answer(question, input.path("value").asText("")));
            }
        }
        return answers;
    }

    private String createTicket(BotConfig.Tickets t, BotConfig.TicketCategory cat, JsonNode user, List<Answer> answers) throws IOException {
        DiscordClient c = requireClient();
        String userId = user.path("id").asText();
        String userName = displayName(user);
        long number = db.insert("INSERT INTO discord_tickets (channel_id, user_id, user_name, category, answers, opened_at) VALUES ('', ?, ?, ?, ?, ?)",
                userId, userName, cat.id, Json.write(answers), System.currentTimeMillis());
        try {
            String name = BotMessages.fill(t.nameFormat, Map.of(
                    "number", String.format(Locale.ROOT, "%04d", number),
                    "user", user.path("username").asText("user"),
                    "category", cat.id)).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-").replaceAll("^-+|-+$", "");
            ObjectNode channel = Json.object().put("name", name.isBlank() ? "ticket-" + number : name).put("type", 0)
                    .put("topic", "Ticket #" + number + " von " + userName + " – " + cat.label);
            if (!t.parent.isBlank()) channel.put("parent_id", t.parent);
            ArrayNode overwrites = channel.putArray("permission_overwrites");
            overwrites.addObject().put("id", guild.get()).put("type", 0).put("deny", String.valueOf(VIEW));
            overwrites.addObject().put("id", userId).put("type", 1).put("allow", String.valueOf(VIEW | SEND | HISTORY | ATTACH | EMBED));
            for (String role : t.supportRoles) {
                overwrites.addObject().put("id", role).put("type", 0).put("allow", String.valueOf(VIEW | SEND | HISTORY | ATTACH | EMBED));
            }
            if (!botUserId.isBlank()) {
                overwrites.addObject().put("id", botUserId).put("type", 1).put("allow", String.valueOf(VIEW | SEND | HISTORY | ATTACH | EMBED));
            }
            String channelId = c.post("/guilds/" + guild.get() + "/channels", channel).path("id").asText();
            db.update("UPDATE discord_tickets SET channel_id = ? WHERE id = ?", channelId, number);

            Map<String, String> values = userValues(user);
            values.put("ticket.number", String.valueOf(number));
            values.put("ticket.category", cat.label);
            ObjectNode body = BotMessages.render(t.opened, values);
            StringBuilder pings = new StringBuilder("<@").append(userId).append('>');
            for (String role : t.pingRoles) pings.append(" <@&").append(role).append('>');
            String content = body.path("content").asText();
            body.put("content", (pings + " " + (content.equals("\u200b") ? "" : content)).trim());
            if (!answers.isEmpty()) {
                ObjectNode embed = ((ArrayNode) body.get("embeds")).addObject().put("color", 0x4F545C);
                ArrayNode fields = embed.putArray("fields");
                for (Answer a : answers) {
                    fields.addObject().put("name", cut(a.question(), 256))
                            .put("value", a.answer().isBlank() ? "–" : cut(a.answer(), 1024)).put("inline", false);
                }
            }
            List<ObjectNode> buttons = new ArrayList<>();
            buttons.add(BotMessages.button("Schließen", "🔒", "danger", "nx:tc"));
            if (t.claimButton) buttons.add(BotMessages.button("Übernehmen", "🙋", "secondary", "nx:tk"));
            body.set("components", BotMessages.rows(buttons));
            BotMessages.allowMentions(body, List.of(userId), t.pingRoles);
            c.post("/channels/" + channelId + "/messages", body);
            log(t, "📥 Ticket **#" + number + "** (" + cat.label + ") von <@" + userId + "> geöffnet: <#" + channelId + ">");
            return channelId;
        } catch (IOException | RuntimeException e) {
            db.update("DELETE FROM discord_tickets WHERE id = ? AND channel_id = ''", number);
            throw e;
        }
    }

    private Optional<Ticket> ticketByChannel(String channelId) {
        return db.one("SELECT * FROM discord_tickets WHERE channel_id = ? AND closed_at IS NULL", this::ticket, channelId);
    }

    private boolean isSupport(JsonNode member, BotConfig.Tickets t) {
        long permissions = 0;
        try {
            permissions = Long.parseLong(member.path("permissions").asText("0"));
        } catch (NumberFormatException ignored) {
            // no permissions sent
        }
        if ((permissions & (ADMINISTRATOR | MANAGE_CHANNELS)) != 0) return true;
        for (JsonNode role : member.path("roles")) {
            if (t.supportRoles.contains(role.asText())) return true;
        }
        return false;
    }

    private void askClose(JsonNode d) throws IOException {
        BotConfig.Tickets t = config().tickets;
        Optional<Ticket> ticket = ticketByChannel(d.path("channel_id").asText());
        if (ticket.isEmpty()) {
            respond(d, 4, ephemeral("Dieses Ticket ist schon geschlossen."));
            return;
        }
        String userId = d.path("member").path("user").path("id").asText();
        boolean owner = userId.equals(ticket.get().userId());
        if (!(owner && t.userMayClose) && !isSupport(d.path("member"), t)) {
            respond(d, 4, ephemeral("Nur das Team kann dieses Ticket schließen."));
            return;
        }
        ObjectNode data = ephemeral("Ticket wirklich schließen? Der Kanal wird gelöscht" + (t.logChannel.isBlank() ? "." : ", der Verlauf landet im Protokoll."));
        data.set("components", BotMessages.rows(List.of(BotMessages.button("Ja, schließen", "🔒", "danger", "nx:tcy"))));
        respond(d, 4, data);
    }

    private void closeTicket(JsonNode d) throws IOException {
        BotConfig.Tickets t = config().tickets;
        String channelId = d.path("channel_id").asText();
        Optional<Ticket> found = ticketByChannel(channelId);
        JsonNode member = d.path("member");
        String closer = member.path("user").path("id").asText();
        if (found.isEmpty()) {
            respond(d, 4, ephemeral("Dieses Ticket ist schon geschlossen."));
            return;
        }
        Ticket ticket = found.get();
        if (!(closer.equals(ticket.userId()) && t.userMayClose) && !isSupport(member, t)) {
            respond(d, 4, ephemeral("Nur das Team kann dieses Ticket schließen."));
            return;
        }
        ObjectNode notice = Json.object().put("content", "🔒 Ticket wird von <@" + closer + "> geschlossen …");
        notice.putObject("allowed_mentions").putArray("parse");
        respond(d, 4, notice);
        String transcript = transcript(channelId, ticket);
        long now = System.currentTimeMillis();
        int changed = db.update("UPDATE discord_tickets SET closed_at = ?, closed_by = ?, transcript = ? WHERE id = ? AND closed_at IS NULL",
                now, displayName(member.path("user")), transcript, ticket.id());
        if (changed == 0) return;
        byte[] file = transcript.getBytes(StandardCharsets.UTF_8);
        String fileName = "ticket-" + ticket.id() + ".txt";
        if (!t.logChannel.isBlank()) {
            ObjectNode body = Json.object().put("content", "🔒 Ticket **#" + ticket.id() + "** von <@" + ticket.userId()
                    + "> geschlossen von <@" + closer + ">");
            body.putObject("allowed_mentions").putArray("parse");
            try {
                requireClient().postFile("/channels/" + t.logChannel + "/messages", body, fileName, file);
            } catch (IOException e) {
                LOG.warn("Discord: Transkript nicht ins Protokoll geschickt: {}", e.getMessage());
            }
        }
        if (t.transcriptToUser) {
            try {
                String dm = requireClient().post("/users/@me/channels", Json.object().put("recipient_id", ticket.userId())).path("id").asText();
                requireClient().postFile("/channels/" + dm + "/messages",
                        Json.object().put("content", "Dein Ticket #" + ticket.id() + " auf **" + guildName + "** wurde geschlossen. Hier der Verlauf."),
                        fileName, file);
            } catch (IOException e) {
                // DMs closed
            }
        }
        worker.schedule(() -> {
            try {
                requireClient().delete("/channels/" + channelId);
            } catch (IOException e) {
                LOG.warn("Discord: Ticket-Kanal {} nicht gelöscht: {}", channelId, e.getMessage());
            }
        }, 4, TimeUnit.SECONDS);
    }

    private void claimTicket(JsonNode d) throws IOException {
        BotConfig.Tickets t = config().tickets;
        Optional<Ticket> ticket = ticketByChannel(d.path("channel_id").asText());
        if (ticket.isEmpty()) {
            respond(d, 4, ephemeral("Dieses Ticket ist schon geschlossen."));
            return;
        }
        if (!isSupport(d.path("member"), t)) {
            respond(d, 4, ephemeral("Übernehmen kann nur das Team."));
            return;
        }
        if (ticket.get().claimedBy() != null) {
            respond(d, 4, ephemeral(ticket.get().claimedBy() + " kümmert sich schon darum."));
            return;
        }
        JsonNode user = d.path("member").path("user");
        db.update("UPDATE discord_tickets SET claimed_by = ? WHERE id = ?", displayName(user), ticket.get().id());
        ObjectNode data = Json.object().put("content", "🙋 <@" + user.path("id").asText() + "> kümmert sich um dieses Ticket.");
        data.putObject("allowed_mentions").putArray("parse");
        respond(d, 4, data);
    }

    /** The channel's messages as plain text, oldest first (at most 2000). */
    private String transcript(String channelId, Ticket ticket) {
        List<JsonNode> messages = new ArrayList<>();
        String before = null;
        try {
            for (int page = 0; page < 20; page++) {
                JsonNode batch = requireClient().get("/channels/" + channelId + "/messages?limit=100" + (before == null ? "" : "&before=" + before));
                if (!batch.isArray() || batch.isEmpty()) break;
                batch.forEach(messages::add);
                before = batch.get(batch.size() - 1).path("id").asText();
                if (batch.size() < 100) break;
            }
        } catch (IOException e) {
            LOG.warn("Discord: Verlauf von Ticket #{} nicht gelesen: {}", ticket.id(), e.getMessage());
        }
        Collections.reverse(messages);
        StringBuilder out = new StringBuilder();
        out.append("Ticket #").append(ticket.id()).append(" – ").append(ticket.category()).append('\n');
        out.append("Von: ").append(ticket.userName()).append(" (").append(ticket.userId()).append(")\n");
        out.append("Geöffnet: ").append(TIME.format(Instant.ofEpochMilli(ticket.openedAt()))).append('\n');
        for (Answer a : ticket.answers()) out.append(a.question()).append(": ").append(a.answer()).append('\n');
        out.append("----------------------------------------\n");
        for (JsonNode m : messages) {
            String time = TIME.format(Instant.parse(m.path("timestamp").asText(Instant.now().toString())));
            out.append('[').append(time).append("] ").append(displayName(m.path("author"))).append(": ");
            String content = m.path("content").asText("");
            out.append(content);
            for (JsonNode embed : m.path("embeds")) {
                String title = embed.path("title").asText("");
                String description = embed.path("description").asText("");
                if (!title.isEmpty() || !description.isEmpty()) out.append(content.isEmpty() ? "" : " ").append("[Embed: ")
                        .append(title).append(title.isEmpty() || description.isEmpty() ? "" : " – ").append(description).append(']');
            }
            for (JsonNode file : m.path("attachments")) out.append(" [Datei: ").append(file.path("url").asText()).append(']');
            out.append('\n');
        }
        List<JsonNode> fromPeople = messages.stream().filter(m -> !m.path("author").path("bot").asBoolean(false)).toList();
        if (!fromPeople.isEmpty() && fromPeople.stream().allMatch(m -> m.path("content").asText("").isEmpty()
                && m.path("attachments").isEmpty())) {
            out.append("\n(Keine Texte lesbar: im Discord Developer Portal „Message Content Intent“ für den Bot anschalten.)\n");
        }
        return out.length() > 2_000_000 ? out.substring(0, 2_000_000) : out.toString();
    }

    private void log(BotConfig.Tickets t, String text) {
        if (t.logChannel.isBlank()) return;
        try {
            ObjectNode body = Json.object().put("content", text);
            body.putObject("allowed_mentions").putArray("parse");
            requireClient().post("/channels/" + t.logChannel + "/messages", body);
        } catch (IOException e) {
            LOG.warn("Discord: Protokoll-Kanal nicht erreichbar: {}", e.getMessage());
        }
    }

    List<Ticket> tickets(int limit) {
        return db.query("SELECT id, channel_id, user_id, user_name, category, answers, opened_at, claimed_by, closed_at, closed_by, "
                + "transcript IS NOT NULL AS has_transcript, NULL AS transcript FROM discord_tickets ORDER BY id DESC LIMIT ?", this::ticket, limit);
    }

    Optional<String> transcript(long id) {
        return db.one("SELECT transcript FROM discord_tickets WHERE id = ?", rs -> rs.getString(1), id).filter(t -> t != null);
    }

    private Ticket ticket(java.sql.ResultSet rs) throws java.sql.SQLException {
        List<Answer> answers;
        try {
            answers = Json.read(rs.getString("answers"), new TypeReference<List<Answer>>() { });
        } catch (RuntimeException e) {
            answers = List.of();
        }
        boolean hasTranscript;
        try {
            hasTranscript = rs.getBoolean("has_transcript");
        } catch (java.sql.SQLException e) {
            hasTranscript = rs.getString("transcript") != null;
        }
        return new Ticket(rs.getLong("id"), rs.getString("channel_id"), rs.getString("user_id"), rs.getString("user_name"),
                rs.getString("category"), answers, rs.getLong("opened_at"), rs.getString("claimed_by"),
                Database.nullableLong(rs, "closed_at"), rs.getString("closed_by"), hasTranscript);
    }

    /* ---------------------------------------------------------------- role menus */

    private void toggleRole(JsonNode d, String menuId, String roleId) throws IOException {
        Optional<BotConfig.RoleMenu> menu = config().roleMenus.stream().filter(m -> m.id.equals(menuId)).findFirst();
        if (menu.isEmpty() || menu.get().buttons.stream().noneMatch(b -> b.role.equals(roleId))) {
            respond(d, 4, ephemeral("Diese Rolle gibt es hier nicht mehr."));
            return;
        }
        DiscordClient c = requireClient();
        String userId = d.path("member").path("user").path("id").asText();
        List<String> has = new ArrayList<>();
        d.path("member").path("roles").forEach(r -> has.add(r.asText()));
        String base = "/guilds/" + guild.get() + "/members/" + userId + "/roles/";
        try {
            if (has.contains(roleId)) {
                c.delete(base + roleId);
                respond(d, 4, ephemeral("Rolle <@&" + roleId + "> entfernt."));
                return;
            }
            if (menu.get().single) {
                for (BotConfig.RoleButton other : menu.get().buttons) {
                    if (!other.role.equals(roleId) && has.contains(other.role)) c.delete(base + other.role);
                }
            }
            c.put(base + roleId);
            respond(d, 4, ephemeral("Du hast jetzt <@&" + roleId + ">."));
        } catch (DiscordClient.DiscordException e) {
            respond(d, 4, ephemeral(e.status() == 403
                    ? "Das darf der Bot nicht – seine Rolle muss über dieser Rolle stehen."
                    : "Das hat nicht geklappt, versuch es gleich noch mal."));
        }
    }

    /* ---------------------------------------------------------------- placeholders */

    private Map<String, String> baseValues() {
        Map<String, String> values = new HashMap<>();
        values.put("server", guildName);
        values.put("date", DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.systemDefault()).format(Instant.now()));
        return values;
    }

    private Map<String, String> userValues(JsonNode user) {
        Map<String, String> values = baseValues();
        String id = user.path("id").asText();
        values.put("user", "<@" + id + ">");
        values.put("user.name", displayName(user));
        values.put("user.tag", user.path("username").asText(""));
        values.put("user.id", id);
        String avatar = user.path("avatar").asText("");
        values.put("user.avatar", avatar.isEmpty() || avatar.equals("null")
                ? "https://cdn.discordapp.com/embed/avatars/0.png"
                : "https://cdn.discordapp.com/avatars/" + id + "/" + avatar + ".png?size=256");
        return values;
    }

    private Map<String, String> interactionValues(JsonNode d) {
        JsonNode user = d.path("member").path("user");
        Map<String, String> values = userValues(user.isMissingNode() ? d.path("user") : user);
        values.put("channel", "<#" + d.path("channel_id").asText() + ">");
        return values;
    }

    private String memberCount() {
        try {
            JsonNode g = requireClient().get("/guilds/" + guild.get() + "?with_counts=true");
            return String.valueOf(g.path("approximate_member_count").asInt(0));
        } catch (IOException e) {
            return "?";
        }
    }

    private static String displayName(JsonNode user) {
        String global = user.path("global_name").asText("");
        return !global.isBlank() && !global.equals("null") ? global : user.path("username").asText(user.path("id").asText("?"));
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    private DiscordClient requireClient() throws IOException {
        DiscordClient c = client.get();
        if (c == null) throw new IOException("Der Discord-Bot ist nicht verbunden");
        return c;
    }
}
