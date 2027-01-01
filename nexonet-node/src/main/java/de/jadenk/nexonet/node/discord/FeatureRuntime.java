package de.jadenk.nexonet.node.discord;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.util.Json;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the switchable features of {@link FeatureCatalog} on gateway events: auto-mod, server log, levels, channel
 * helpers, voice channels and member features. Slash commands and buttons are in {@link FeatureCommands}.
 * Everything runs on the Discord worker thread, so the caches here need no locking beyond what the maps give.
 */
final class FeatureRuntime {
    private static final Logger LOG = LoggerFactory.getLogger(FeatureRuntime.class);

    static final long ADMINISTRATOR = 1L << 3;
    static final long MANAGE_CHANNELS = 1L << 4;
    static final long MANAGE_GUILD = 1L << 5;
    static final long MANAGE_MESSAGES = 1L << 13;
    static final long SEND = 1L << 11;
    static final long VIEW = 1L << 10;
    static final long CONNECT = 1L << 20;
    static final long MOVE = 1L << 24;
    static final long MODERATE_MEMBERS = 1L << 40;

    private static final Pattern INVITE = Pattern.compile("(?i)(discord\\.gg|discord(?:app)?\\.com/invite|dsc\\.gg)/([a-z0-9-]{2,32})");
    private static final Pattern LINK = Pattern.compile("(?i)\\bhttps?://([^/\\s<>]+)[^\\s<>]*");
    private static final Pattern CUSTOM_EMOJI = Pattern.compile("<a?:\\w{2,32}:\\d{5,25}>");
    private static final Pattern UNICODE_EMOJI = Pattern.compile("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}]");
    private static final Pattern NUMBER = Pattern.compile("^\\s*(\\d{1,12})\\b");

    /** A setting set of one enabled feature. */
    record Feat(ObjectNode o) {
        int i(String key) {
            return o.path(key).asInt();
        }

        String s(String key) {
            return o.path(key).asText("");
        }

        boolean b(String key) {
            return o.path(key).asBoolean(false);
        }

        List<String> list(String key) {
            List<String> out = new ArrayList<>();
            o.path(key).forEach(n -> out.add(n.asText()));
            return out;
        }

        List<ObjectNode> entries(String key) {
            List<ObjectNode> out = new ArrayList<>();
            o.path(key).forEach(n -> { if (n instanceof ObjectNode obj) out.add(obj); });
            return out;
        }

        BotConfig.Message msg(String key) {
            try {
                return Json.mapper().treeToValue(o.path(key), BotConfig.Message.class);
            } catch (Exception e) {
                return BotConfig.Message.text("");
            }
        }
    }

    record Cached(String channel, String authorId, String authorName, String content, int attachments, long at) {
    }

    record MemberState(List<String> roles, String nick, String timeoutUntil, String premiumSince, String name) {
    }

    interface Network {
        int players();

        int services();

        Map<String, List<String>> playersByServer();
    }

    final BotFeatures bot;
    final Database db;
    final Supplier<DiscordClient> client;
    final Supplier<String> guild;
    final ScheduledExecutorService worker;
    final Network network;
    final FeatureCommands commands;

    private final Map<String, Cached> messages = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
            return size() > 5000;
        }
    });
    final Map<String, MemberState> members = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> recent = new ConcurrentHashMap<>();
    private final Map<String, Deque<String>> lastTexts = new ConcurrentHashMap<>();
    private final Map<String, Long> responderCooldown = new ConcurrentHashMap<>();
    private final Map<String, String> voice = new ConcurrentHashMap<>();
    private final Map<String, String> stickyBusy = new ConcurrentHashMap<>();
    private volatile Map<String, Long> rolePermissions = Map.of();
    private volatile Map<String, String> roleNames = Map.of();
    volatile String ownerId = "";
    volatile String botUserId = "";
    private volatile long rolesLoadedAt;
    private volatile boolean timersStarted;

    FeatureRuntime(BotFeatures bot, Database db, Supplier<DiscordClient> client, Supplier<String> guild,
                   ScheduledExecutorService worker, Network network) {
        this.bot = bot;
        this.db = db;
        this.client = client;
        this.guild = guild;
        this.worker = worker;
        this.network = network;
        this.commands = new FeatureCommands(this);
    }

    /* ---------------------------------------------------------------- helpers */

    Feat on(String id) {
        BotConfig.FeatureState state = bot.config().features.get(id);
        if (state == null || !state.enabled) return null;
        return new Feat(state.options);
    }

    DiscordClient c() throws IOException {
        DiscordClient c = client.get();
        if (c == null) throw new IOException("Der Discord-Bot ist nicht verbunden");
        return c;
    }

    boolean ours(JsonNode d) {
        return guild.get().equals(d.path("guild_id").asText());
    }

    static String name(JsonNode user) {
        String global = user.path("global_name").asText("");
        return !global.isBlank() && !global.equals("null") ? global : user.path("username").asText(user.path("id").asText("?"));
    }

    static String cut(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    static ObjectNode noPings(ObjectNode body) {
        body.putObject("allowed_mentions").putArray("parse");
        return body;
    }

    void send(String channel, ObjectNode body) {
        if (channel == null || channel.isBlank()) return;
        try {
            c().post("/channels/" + channel + "/messages", body);
        } catch (IOException e) {
            LOG.debug("Discord: Nachricht an {} nicht gesendet: {}", channel, e.getMessage());
        }
    }

    static ObjectNode embed(String title, String description, int color) {
        ObjectNode body = Json.object();
        ObjectNode e = body.putArray("embeds").addObject().put("color", color);
        if (title != null && !title.isBlank()) e.put("title", cut(title, 256));
        if (description != null && !description.isBlank()) e.put("description", cut(description, 4096));
        e.put("timestamp", Instant.now().toString());
        return noPings(body);
    }

    static ObjectNode field(ObjectNode body, String name, String value, boolean inline) {
        ObjectNode e = (ObjectNode) body.path("embeds").get(0);
        ArrayNode fields = e.has("fields") ? (ArrayNode) e.get("fields") : e.putArray("fields");
        fields.addObject().put("name", cut(name, 256)).put("value", cut(value == null || value.isBlank() ? "–" : value, 1024)).put("inline", inline);
        return body;
    }

    void log(String feature, ObjectNode body) {
        Feat f = on(feature);
        if (f != null) send(f.s("channel"), body);
    }

    String state(String key) {
        return db.one("SELECT value FROM discord_kv WHERE key = ?", rs -> rs.getString(1), key).orElse(null);
    }

    void state(String key, String value) {
        if (value == null) {
            db.update("DELETE FROM discord_kv WHERE key = ?", key);
        } else {
            db.update("INSERT INTO discord_kv (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value", key, value);
        }
    }

    static String emojiPath(String emoji) {
        String e = emoji.trim();
        Matcher custom = Pattern.compile("<a?:(\\w{2,32}):(\\d{5,25})>").matcher(e);
        if (custom.matches()) e = custom.group(1) + ":" + custom.group(2);
        return URLEncoder.encode(e, StandardCharsets.UTF_8);
    }

    void react(String channel, String message, String emoji) {
        if (emoji == null || emoji.isBlank()) return;
        try {
            c().put("/channels/" + channel + "/messages/" + message + "/reactions/" + emojiPath(emoji) + "/@me");
        } catch (IOException e) {
            LOG.debug("Discord: Reaktion {} nicht gesetzt: {}", emoji, e.getMessage());
        }
    }

    void deleteMessage(String channel, String message) {
        try {
            c().delete("/channels/" + channel + "/messages/" + message);
        } catch (IOException e) {
            LOG.debug("Discord: Nachricht {} nicht gelöscht: {}", message, e.getMessage());
        }
    }

    /** Roles and their permissions, refreshed every ten minutes. */
    void loadGuild(boolean force) {
        if (!force && System.currentTimeMillis() - rolesLoadedAt < 600_000) return;
        try {
            JsonNode g = c().get("/guilds/" + guild.get());
            ownerId = g.path("owner_id").asText("");
            Map<String, Long> perms = new HashMap<>();
            Map<String, String> names = new HashMap<>();
            for (JsonNode role : c().get("/guilds/" + guild.get() + "/roles")) {
                perms.put(role.path("id").asText(), Long.parseLong(role.path("permissions").asText("0")));
                names.put(role.path("id").asText(), role.path("name").asText());
            }
            rolePermissions = perms;
            roleNames = names;
            rolesLoadedAt = System.currentTimeMillis();
        } catch (IOException | RuntimeException e) {
            LOG.debug("Discord: Rollen nicht geladen: {}", e.getMessage());
        }
    }

    String roleName(String id) {
        return roleNames.getOrDefault(id, id);
    }

    long permissions(String userId, List<String> roles) {
        if (userId.equals(ownerId)) return ADMINISTRATOR;
        long p = rolePermissions.getOrDefault(guild.get(), 0L);
        for (String r : roles) p |= rolePermissions.getOrDefault(r, 0L);
        return p;
    }

    /** Admins, the owner and anyone who may manage messages – never touched by auto-mod. */
    boolean isStaff(String userId, List<String> roles) {
        long p = permissions(userId, roles);
        return (p & (ADMINISTRATOR | MANAGE_MESSAGES | MANAGE_GUILD)) != 0;
    }

    static List<String> roles(JsonNode member) {
        List<String> out = new ArrayList<>();
        member.path("roles").forEach(r -> out.add(r.asText()));
        return out;
    }

    void remember(String userId, JsonNode member, JsonNode user) {
        if (member == null || member.isMissingNode() || !member.has("roles")) return;
        members.put(userId, new MemberState(roles(member), member.path("nick").asText(""),
                member.path("communication_disabled_until").asText(""), member.path("premium_since").asText(""),
                user != null && !user.isMissingNode() ? name(user) : members.getOrDefault(userId, new MemberState(List.of(), "", "", "", userId)).name()));
    }

    /* ---------------------------------------------------------------- lifecycle */

    void onReady(String botUserId) {
        this.botUserId = botUserId;
        loadGuild(true);
        if (!timersStarted) {
            timersStarted = true;
            worker.scheduleWithFixedDelay(() -> guard(commands::tick), 20, 30, TimeUnit.SECONDS);
            worker.scheduleWithFixedDelay(() -> guard(this::minute), 60, 60, TimeUnit.SECONDS);
            worker.scheduleWithFixedDelay(() -> guard(this::tenMinutes), 15, 600, TimeUnit.SECONDS);
        }
    }

    private void guard(ThrowingRunnable task) {
        if (client.get() == null) return;
        try {
            task.run();
        } catch (Exception e) {
            LOG.warn("Discord-Funktion fehlgeschlagen: {}", e.getMessage());
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    void onGuildCreate(JsonNode d) {
        if (!ours(d)) return;
        for (JsonNode state : d.path("voice_states")) {
            String channel = state.path("channel_id").asText("");
            if (!channel.isEmpty()) voice.put(state.path("user_id").asText(), channel);
        }
    }

    /* ---------------------------------------------------------------- messages */

    void onMessage(JsonNode d) throws IOException {
        if (!ours(d)) return;
        String channel = d.path("channel_id").asText();
        String id = d.path("id").asText();
        JsonNode author = d.path("author");
        String authorId = author.path("id").asText();
        String content = d.path("content").asText("");
        boolean fromBot = author.path("bot").asBoolean(false) || d.has("webhook_id");
        messages.put(id, new Cached(channel, authorId, name(author), content, d.path("attachments").size(), System.currentTimeMillis()));

        Feat publish = on("channel.autopublish");
        if (publish != null && publish.list("channels").contains(channel) && d.path("type").asInt(0) == 0) {
            try {
                c().post("/channels/" + channel + "/messages/" + id + "/crosspost", Json.object());
            } catch (IOException e) {
                LOG.debug("Discord: nicht veröffentlicht: {}", e.getMessage());
            }
        }
        Feat autodelete = on("channel.autodelete");
        if (autodelete != null) {
            for (ObjectNode rule : autodelete.entries("channels")) {
                if (rule.path("channel").asText().equals(channel)) {
                    if (content.startsWith("📌 ") && authorId.equals(botUserId)) break; // the sticky message stays
                    worker.schedule(() -> guard(() -> {
                        if (rule.path("keepPinned").asBoolean(true)) {
                            JsonNode m = c().get("/channels/" + channel + "/messages/" + id);
                            if (m.path("pinned").asBoolean(false)) return;
                        }
                        deleteMessage(channel, id);
                    }), rule.path("seconds").asLong(60), TimeUnit.SECONDS);
                    break;
                }
            }
        }
        if (fromBot) return;
        if (d.path("type").asInt(0) != 0 && d.path("type").asInt(0) != 19) return; // plain messages and replies

        JsonNode member = d.path("member");
        remember(authorId, member, author);
        List<String> roles = roles(member);
        loadGuild(false);
        boolean staff = isStaff(authorId, roles);

        if (!staff && automod(d, channel, id, authorId, author, roles, content)) return;

        Feat media = on("channel.mediaonly");
        if (media != null && media.list("channels").contains(channel) && !staff
                && d.path("attachments").isEmpty() && d.path("embeds").isEmpty() && !LINK.matcher(content).find()) {
            deleteMessage(channel, id);
            return;
        }
        if (counting(channel, id, authorId, content)) return;
        if (suggestion(channel, id, author, content)) return;

        Feat thread = on("channel.autothread");
        if (thread != null && thread.list("channels").contains(channel)) {
            try {
                String threadName = cut(thread.s("name").replace("{user.name}", name(author)).replace("{user}", name(author)), 100);
                c().post("/channels/" + channel + "/messages/" + id + "/threads",
                        Json.object().put("name", threadName.isBlank() ? "Diskussion" : threadName).put("auto_archive_duration", 1440));
            } catch (IOException e) {
                LOG.debug("Discord: Thread nicht angelegt: {}", e.getMessage());
            }
        }
        responder(channel, id, author, content);
        autoReact(channel, id, content);
        sticky(channel);
        xp(d, channel, authorId, author, roles);
    }

    void onMessageUpdate(JsonNode d) {
        if (!ours(d) || !d.has("content")) return;
        String id = d.path("id").asText();
        Cached before = messages.get(id);
        String after = d.path("content").asText("");
        if (before == null || before.content().equals(after) || d.path("author").path("bot").asBoolean(false)) return;
        messages.put(id, new Cached(before.channel(), before.authorId(), before.authorName(), after, before.attachments(), before.at()));
        ObjectNode body = embed("Nachricht bearbeitet", "<@" + before.authorId() + "> in <#" + before.channel() + "> · [zur Nachricht](https://discord.com/channels/"
                + guild.get() + "/" + before.channel() + "/" + id + ")", 0xFAA61A);
        field(body, "Vorher", before.content(), false);
        field(body, "Nachher", after, false);
        log("log.messageEdit", body);
    }

    void onMessageDelete(JsonNode d) {
        if (!ours(d)) return;
        Cached gone = messages.remove(d.path("id").asText());
        if (gone == null || gone.authorId().equals(botUserId)) return;
        ObjectNode body = embed("Nachricht gelöscht", "Von <@" + gone.authorId() + "> in <#" + gone.channel() + ">", 0xED4245);
        field(body, "Inhalt", gone.content().isBlank() ? "(kein Text)" : gone.content(), false);
        if (gone.attachments() > 0) field(body, "Anhänge", String.valueOf(gone.attachments()), true);
        log("log.messageDelete", body);
    }

    /* ---------------------------------------------------------------- auto-mod */

    /** True if the message was removed. */
    private boolean automod(JsonNode d, String channel, String id, String userId, JsonNode author, List<String> roles, String content) throws IOException {
        String lower = content.toLowerCase(Locale.ROOT);
        Feat f;
        if ((f = on("automod.invites")) != null && applies(f, channel, roles)) {
            Matcher m = INVITE.matcher(content);
            while (m.find()) {
                if (f.b("allowOwn") && ownInvite(m.group(2))) continue;
                return punish(f, channel, id, userId, author, "Einladung zu einem anderen Server");
            }
        }
        if ((f = on("automod.links")) != null && applies(f, channel, roles)) {
            Matcher m = LINK.matcher(content);
            while (m.find()) {
                String host = m.group(1).toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
                boolean allowed = f.list("allowed").stream().map(a -> a.toLowerCase(Locale.ROOT).replaceFirst("^www\\.", ""))
                        .anyMatch(a -> host.equals(a) || host.endsWith("." + a));
                if (!allowed && !INVITE.matcher(m.group()).find()) return punish(f, channel, id, userId, author, "Link zu " + host);
            }
        }
        if ((f = on("automod.words")) != null && applies(f, channel, roles)) {
            for (String word : f.list("words")) {
                if (wordMatches(lower, word.toLowerCase(Locale.ROOT))) return punish(f, channel, id, userId, author, "Verbotenes Wort");
            }
        }
        if ((f = on("automod.caps")) != null && applies(f, channel, roles)) {
            String letters = content.replaceAll("[^\\p{L}]", "");
            if (letters.length() >= f.i("minLength")) {
                long upper = letters.chars().filter(Character::isUpperCase).count();
                if (upper * 100 >= (long) f.i("percent") * letters.length()) {
                    return punish(f, channel, id, userId, author, "Zu viele Großbuchstaben");
                }
            }
        }
        if ((f = on("automod.mentions")) != null && applies(f, channel, roles)) {
            int count = d.path("mentions").size() + d.path("mention_roles").size();
            if (count > f.i("max")) return punish(f, channel, id, userId, author, count + " Erwähnungen");
            if (f.b("everyone") && (content.contains("@everyone") || content.contains("@here"))) {
                return punish(f, channel, id, userId, author, "@everyone/@here");
            }
        }
        if ((f = on("automod.emojis")) != null && applies(f, channel, roles)) {
            int count = 0;
            Matcher m = CUSTOM_EMOJI.matcher(content);
            while (m.find()) count++;
            m = UNICODE_EMOJI.matcher(content);
            while (m.find()) count++;
            if (count > f.i("max")) return punish(f, channel, id, userId, author, count + " Emojis");
        }
        if ((f = on("automod.lines")) != null && applies(f, channel, roles)) {
            int lines = content.split("\n", -1).length;
            if (lines > f.i("max")) return punish(f, channel, id, userId, author, lines + " Zeilen");
        }
        if ((f = on("automod.spam")) != null && applies(f, channel, roles)) {
            long now = System.currentTimeMillis();
            Deque<Long> times = recent.computeIfAbsent(userId, k -> new ArrayDeque<>());
            times.addLast(now);
            while (!times.isEmpty() && now - times.peekFirst() > f.i("seconds") * 1000L) times.removeFirst();
            Deque<String> texts = lastTexts.computeIfAbsent(userId, k -> new ArrayDeque<>());
            texts.addLast(lower.trim());
            while (texts.size() > f.i("duplicates")) texts.removeFirst();
            boolean duplicate = !lower.isBlank() && texts.size() >= f.i("duplicates") && texts.stream().distinct().count() == 1;
            if (times.size() > f.i("messages") || duplicate) {
                times.clear();
                texts.clear();
                return punish(f, channel, id, userId, author, duplicate ? "Dieselbe Nachricht wiederholt" : "Zu viele Nachrichten");
            }
        }
        return false;
    }

    private boolean ownInvite(String code) {
        try {
            return guild.get().equals(c().get("/invites/" + code).path("guild").path("id").asText());
        } catch (IOException e) {
            return false;
        }
    }

    static boolean wordMatches(String text, String pattern) {
        if (pattern.isBlank()) return false;
        if (!pattern.contains("*")) {
            return Pattern.compile("(?<![\\p{L}\\d])" + Pattern.quote(pattern) + "(?![\\p{L}\\d])").matcher(text).find();
        }
        StringBuilder regex = new StringBuilder("(?<![\\p{L}\\d])");
        for (String part : pattern.split("\\*", -1)) {
            regex.append(Pattern.quote(part)).append("[\\p{L}\\d]*");
        }
        regex.setLength(regex.length() - "[\\p{L}\\d]*".length());
        if (pattern.endsWith("*")) regex.append("[\\p{L}\\d]*");
        regex.append("(?![\\p{L}\\d])");
        return Pattern.compile(regex.toString()).matcher(text).find();
    }

    private boolean applies(Feat f, String channel, List<String> roles) {
        if (f.list("exemptChannels").contains(channel)) return false;
        for (String r : f.list("exemptRoles")) if (roles.contains(r)) return false;
        return true;
    }

    private boolean punish(Feat f, String channel, String id, String userId, JsonNode author, String reason) throws IOException {
        deleteMessage(channel, id);
        messages.remove(id);
        String action = f.s("action");
        String userName = name(author);
        if (action.equals("warn")) {
            commands.warn(userId, userName, "Auto-Mod", reason);
        } else if (action.equals("timeout")) {
            timeout(userId, f.i("timeoutMinutes"), "Auto-Mod: " + reason);
            modLog("Timeout (Auto-Mod)", userId, userName, "Auto-Mod", reason + " · " + f.i("timeoutMinutes") + " Min.");
        } else {
            modLog("Nachricht gelöscht (Auto-Mod)", userId, userName, "Auto-Mod", reason);
        }
        if (f.b("notice")) {
            try {
                ObjectNode body = noPings(Json.object().put("content", "<@" + userId + ">, deine Nachricht wurde entfernt: " + reason + "."));
                String notice = c().post("/channels/" + channel + "/messages", body).path("id").asText();
                worker.schedule(() -> guard(() -> deleteMessage(channel, notice)), 6, TimeUnit.SECONDS);
            } catch (IOException ignored) {
                // channel not writable
            }
        }
        return true;
    }

    void timeout(String userId, int minutes, String reason) throws IOException {
        String until = minutes <= 0 ? null : Instant.now().plus(Duration.ofMinutes(minutes)).toString();
        ObjectNode body = Json.object();
        if (until == null) body.putNull("communication_disabled_until");
        else body.put("communication_disabled_until", until);
        c().patch("/guilds/" + guild.get() + "/members/" + userId, body);
    }

    void modLog(String action, String userId, String userName, String moderator, String reason) {
        Feat f = on("mod.log");
        if (f == null) return;
        ObjectNode body = embed(action, "<@" + userId + "> (" + userName + ")", 0xED4245);
        field(body, "Von", moderator, true);
        field(body, "Grund", reason, true);
        send(f.s("channel"), body);
    }

    /* ---------------------------------------------------------------- channel helpers */

    private boolean counting(String channel, String id, String userId, String content) {
        Feat f = on("channel.counting");
        if (f == null || !f.s("channel").equals(channel)) return false;
        String raw = state("count." + channel);
        long current = 0;
        String lastUser = "";
        if (raw != null) {
            String[] parts = raw.split(":", 2);
            current = Long.parseLong(parts[0]);
            lastUser = parts.length > 1 ? parts[1] : "";
        }
        Matcher m = NUMBER.matcher(content);
        if (!m.find()) {
            deleteMessage(channel, id);
            return true;
        }
        long number = Long.parseLong(m.group(1));
        if (number == current + 1 && !userId.equals(lastUser)) {
            state("count." + channel, number + ":" + userId);
            react(channel, id, "✅");
        } else {
            react(channel, id, "❌");
            String why = userId.equals(lastUser) ? "Nicht zweimal hintereinander!" : "Falsche Zahl – als Nächstes kam " + (current + 1) + ".";
            if (f.b("resetOnFail")) {
                state("count." + channel, "0:");
                send(channel, noPings(Json.object().put("content", "<@" + userId + "> " + why + " Es geht wieder bei **1** los.")));
            } else {
                deleteMessage(channel, id);
            }
        }
        return true;
    }

    private boolean suggestion(String channel, String id, JsonNode author, String content) throws IOException {
        Feat f = on("channel.suggestions");
        if (f == null || !f.s("channel").equals(channel) || content.isBlank()) return false;
        deleteMessage(channel, id);
        ObjectNode body = embed("Vorschlag", content, 0x5865F2);
        ObjectNode e = (ObjectNode) body.path("embeds").get(0);
        e.putObject("author").put("name", name(author)).put("icon_url", avatar(author));
        e.putObject("footer").put("text", "Abstimmen mit den Reaktionen");
        String posted = c().post("/channels/" + channel + "/messages", body).path("id").asText();
        react(channel, posted, f.s("up"));
        react(channel, posted, f.s("down"));
        if (f.b("thread")) {
            try {
                c().post("/channels/" + channel + "/messages/" + posted + "/threads",
                        Json.object().put("name", cut("Vorschlag von " + name(author), 100)).put("auto_archive_duration", 10080));
            } catch (IOException ignored) {
                // threads not allowed here
            }
        }
        return true;
    }

    static String avatar(JsonNode user) {
        String hash = user.path("avatar").asText("");
        String id = user.path("id").asText();
        return hash.isEmpty() || hash.equals("null") ? "https://cdn.discordapp.com/embed/avatars/0.png"
                : "https://cdn.discordapp.com/avatars/" + id + "/" + hash + (hash.startsWith("a_") ? ".gif" : ".png") + "?size=512";
    }

    private void responder(String channel, String id, JsonNode author, String content) {
        Feat f = on("auto.responder");
        if (f == null) return;
        String lower = content.toLowerCase(Locale.ROOT).trim();
        List<ObjectNode> rules = f.entries("rules");
        for (int i = 0; i < rules.size(); i++) {
            ObjectNode rule = rules.get(i);
            String trigger = rule.path("trigger").asText("").toLowerCase(Locale.ROOT).trim();
            if (trigger.isEmpty() || rule.path("response").asText("").isBlank()) continue;
            boolean hit = switch (rule.path("match").asText("contains")) {
                case "exact" -> lower.equals(trigger);
                case "starts" -> lower.startsWith(trigger);
                default -> wordMatches(lower, trigger);
            };
            if (!hit) continue;
            String key = channel + "|" + i;
            long now = System.currentTimeMillis();
            if (now - responderCooldown.getOrDefault(key, 0L) < f.i("cooldown") * 1000L) return;
            responderCooldown.put(key, now);
            Map<String, String> values = Map.of("user", "<@" + author.path("id").asText() + ">", "user.name", name(author),
                    "server", bot.guildName());
            ObjectNode body = noPings(Json.object().put("content", cut(BotMessages.fill(rule.path("response").asText(), values), 2000)));
            if (rule.path("reply").asBoolean(true)) body.putObject("message_reference").put("message_id", id).put("fail_if_not_exists", false);
            send(channel, body);
            return;
        }
    }

    private void autoReact(String channel, String id, String content) {
        Feat f = on("auto.react");
        if (f == null) return;
        String lower = content.toLowerCase(Locale.ROOT);
        for (ObjectNode rule : f.entries("rules")) {
            String only = rule.path("channel").asText("");
            if (!only.isEmpty() && !only.equals(channel)) continue;
            String trigger = rule.path("trigger").asText("").toLowerCase(Locale.ROOT).trim();
            if (only.isEmpty() && trigger.isEmpty()) continue; // would react to everything everywhere
            if (trigger.isEmpty() || wordMatches(lower, trigger)) react(channel, id, rule.path("emoji").asText());
        }
    }

    private void sticky(String channel) {
        Feat f = on("channel.sticky");
        if (f == null) return;
        for (ObjectNode entry : f.entries("stickies")) {
            if (!entry.path("channel").asText().equals(channel) || entry.path("text").asText("").isBlank()) continue;
            if (stickyBusy.putIfAbsent(channel, "1") != null) return;
            // wait a moment so a burst of messages moves it only once
            worker.schedule(() -> guard(() -> {
                try {
                    String old = state("sticky." + channel);
                    if (old != null) deleteMessage(channel, old);
                    ObjectNode body = noPings(Json.object().put("content", "📌 " + cut(entry.path("text").asText(), 1990)));
                    state("sticky." + channel, c().post("/channels/" + channel + "/messages", body).path("id").asText());
                } finally {
                    stickyBusy.remove(channel);
                }
            }), 4, TimeUnit.SECONDS);
            return;
        }
    }

    /* ---------------------------------------------------------------- levels */

    /** XP from one level to the next – the curve most Discord level bots use. */
    static long xpFor(int level) {
        return 5L * level * level + 50L * level + 100;
    }

    static int level(long xp) {
        int level = 0;
        while (xp >= xpFor(level)) {
            xp -= xpFor(level);
            level++;
        }
        return level;
    }

    static long xpIntoLevel(long xp) {
        int level = 0;
        while (xp >= xpFor(level)) {
            xp -= xpFor(level);
            level++;
        }
        return xp;
    }

    private void xp(JsonNode d, String channel, String userId, JsonNode author, List<String> roles) throws IOException {
        Feat f = on("level.xp");
        if (f == null || f.list("noXpChannels").contains(channel)) return;
        for (String r : f.list("noXpRoles")) if (roles.contains(r)) return;
        long now = System.currentTimeMillis();
        long last = db.one("SELECT last_xp_at FROM discord_levels WHERE user_id = ?", rs -> rs.getLong(1), userId).orElse(0L);
        int min = Math.min(f.i("min"), f.i("max"));
        int max = Math.max(f.i("min"), f.i("max"));
        boolean earns = now - last >= f.i("cooldown") * 1000L;
        int gained = earns ? ThreadLocalRandom.current().nextInt(min, max + 1) : 0;
        addXp(userId, name(author), gained, earns ? now : -1, 1, 0, channel);
    }

    void addXp(String userId, String userName, int gained, long xpAt, int messageCount, int voiceMinutes, String channel) throws IOException {
        long before = db.one("SELECT xp FROM discord_levels WHERE user_id = ?", rs -> rs.getLong(1), userId).orElse(0L);
        db.update("INSERT INTO discord_levels (user_id, user_name, xp, messages, voice_minutes, last_xp_at) VALUES (?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT(user_id) DO UPDATE SET user_name = excluded.user_name, xp = xp + excluded.xp, "
                        + "messages = messages + excluded.messages, voice_minutes = voice_minutes + excluded.voice_minutes, "
                        + "last_xp_at = CASE WHEN excluded.last_xp_at < 0 THEN last_xp_at ELSE excluded.last_xp_at END",
                userId, userName, gained, messageCount, voiceMinutes, xpAt);
        if (gained <= 0) return;
        int oldLevel = level(before);
        int newLevel = level(before + gained);
        if (newLevel <= oldLevel) return;
        Feat announce = on("level.announce");
        if (announce != null) {
            Map<String, String> values = new HashMap<>();
            values.put("user", "<@" + userId + ">");
            values.put("user.name", userName);
            values.put("level", String.valueOf(newLevel));
            values.put("xp", String.valueOf(before + gained));
            values.put("server", bot.guildName());
            ObjectNode body = BotMessages.render(announce.msg("message"), values);
            BotMessages.allowMentions(body, List.of(userId), List.of());
            send(announce.s("channel").isBlank() ? channel : announce.s("channel"), body);
        }
        Feat rewards = on("level.rewards");
        if (rewards != null) {
            List<ObjectNode> list = rewards.entries("rewards");
            list.sort((a, b) -> Integer.compare(a.path("level").asInt(), b.path("level").asInt()));
            String best = null;
            for (ObjectNode reward : list) {
                if (reward.path("level").asInt() <= newLevel) best = reward.path("role").asText();
            }
            for (ObjectNode reward : list) {
                String role = reward.path("role").asText();
                if (role.isBlank()) continue;
                boolean reached = reward.path("level").asInt() <= newLevel;
                String base = "/guilds/" + guild.get() + "/members/" + userId + "/roles/" + role;
                try {
                    if (reached && (rewards.b("stack") || role.equals(best))) c().put(base);
                    else if (reached && !rewards.b("stack")) c().delete(base);
                } catch (IOException e) {
                    LOG.debug("Discord: Level-Rolle nicht vergeben: {}", e.getMessage());
                }
            }
        }
    }

    /* ---------------------------------------------------------------- members */

    void onMemberAdd(JsonNode d) throws IOException {
        if (!ours(d)) return;
        JsonNode user = d.path("user");
        String userId = user.path("id").asText();
        remember(userId, d, user);
        long created = snowflakeTime(userId);
        if (user.path("bot").asBoolean(false)) {
            Feat botRole = on("members.botrole");
            if (botRole != null) c().put("/guilds/" + guild.get() + "/members/" + userId + "/roles/" + botRole.s("role"));
            return;
        }
        long ageDays = (System.currentTimeMillis() - created) / 86_400_000L;
        ObjectNode body = embed("Beigetreten", "<@" + userId + "> (" + name(user) + ")", 0x3BA55D);
        field(body, "Konto erstellt", "<t:" + created / 1000 + ":R>" + (ageDays < 7 ? " ⚠️ neues Konto" : ""), true);
        ((ObjectNode) body.path("embeds").get(0)).putObject("thumbnail").put("url", avatar(user));
        log("log.join", body);

        Feat age = on("members.accountage");
        if (age != null && ageDays < age.i("days")) {
            if (age.s("action").equals("kick")) {
                dm(userId, "Dein Discord-Konto ist zu neu für **" + bot.guildName() + "**. Versuch es in ein paar Tagen wieder.");
                c().delete("/guilds/" + guild.get() + "/members/" + userId);
                modLog("Gekickt (Konto zu neu)", userId, name(user), "Auto-Mod", ageDays + " Tage alt");
                return;
            } else if (!age.s("role").isBlank()) {
                c().put("/guilds/" + guild.get() + "/members/" + userId + "/roles/" + age.s("role"));
            }
        }
        Feat rejoin = on("members.rejoin");
        String saved = state("rejoin." + userId);
        if (rejoin != null && saved != null) {
            List<String> exclude = rejoin.list("exclude");
            for (String role : Json.read(saved, new TypeReference<List<String>>() { })) {
                if (exclude.contains(role) || role.equals(guild.get())) continue;
                try {
                    c().put("/guilds/" + guild.get() + "/members/" + userId + "/roles/" + role);
                } catch (IOException e) {
                    LOG.debug("Discord: Rolle beim Wiederkommen nicht vergeben: {}", e.getMessage());
                }
            }
            state("rejoin." + userId, null);
        }
    }

    void onMemberRemove(JsonNode d) {
        if (!ours(d)) return;
        JsonNode user = d.path("user");
        String userId = user.path("id").asText();
        MemberState known = members.remove(userId);
        if (on("members.rejoin") != null && known != null && !known.roles().isEmpty()) {
            state("rejoin." + userId, Json.write(known.roles()));
        }
        if (user.path("bot").asBoolean(false)) return;
        ObjectNode body = embed("Verlassen", "<@" + userId + "> (" + name(user) + ")", 0x747F8D);
        if (known != null && !known.roles().isEmpty()) {
            StringBuilder list = new StringBuilder();
            known.roles().forEach(r -> list.append("<@&").append(r).append("> "));
            field(body, "Rollen", list.toString().trim(), false);
        }
        log("log.leave", body);
    }

    void onMemberUpdate(JsonNode d) {
        if (!ours(d)) return;
        JsonNode user = d.path("user");
        String userId = user.path("id").asText();
        MemberState before = members.get(userId);
        remember(userId, d, user);
        MemberState after = members.get(userId);
        if (before == null || after == null) return;
        Set<String> added = new HashSet<>(after.roles());
        added.removeAll(before.roles());
        Set<String> removed = new HashSet<>(before.roles());
        removed.removeAll(after.roles());
        if (!added.isEmpty() || !removed.isEmpty()) {
            ObjectNode body = embed("Rollen geändert", "<@" + userId + "> (" + name(user) + ")", 0x5865F2);
            if (!added.isEmpty()) field(body, "Dazu", String.join(" ", added.stream().map(r -> "<@&" + r + ">").toList()), false);
            if (!removed.isEmpty()) field(body, "Weg", String.join(" ", removed.stream().map(r -> "<@&" + r + ">").toList()), false);
            log("log.roles", body);
        }
        if (!before.nick().equals(after.nick())) {
            ObjectNode body = embed("Spitzname geändert", "<@" + userId + ">", 0x5865F2);
            field(body, "Vorher", before.nick().isBlank() ? "(keiner)" : before.nick(), true);
            field(body, "Nachher", after.nick().isBlank() ? "(keiner)" : after.nick(), true);
            log("log.nicknames", body);
        }
        if (!before.timeoutUntil().equals(after.timeoutUntil())) {
            boolean active = !after.timeoutUntil().isBlank() && !after.timeoutUntil().equals("null")
                    && Instant.parse(after.timeoutUntil()).isAfter(Instant.now());
            ObjectNode body = embed(active ? "Timeout" : "Timeout beendet", "<@" + userId + "> (" + name(user) + ")", active ? 0xED4245 : 0x3BA55D);
            if (active) field(body, "Bis", "<t:" + Instant.parse(after.timeoutUntil()).getEpochSecond() + ":f>", true);
            log("log.timeouts", body);
        }
        boolean boosted = (before.premiumSince().isBlank() || before.premiumSince().equals("null"))
                && !after.premiumSince().isBlank() && !after.premiumSince().equals("null");
        Feat boost = on("members.boost");
        if (boosted && boost != null) {
            Map<String, String> values = new HashMap<>();
            values.put("user", "<@" + userId + ">");
            values.put("user.name", name(user));
            values.put("user.avatar", avatar(user));
            values.put("server", bot.guildName());
            ObjectNode body = BotMessages.render(boost.msg("message"), values);
            BotMessages.allowMentions(body, List.of(userId), List.of());
            send(boost.s("channel"), body);
        }
    }

    void onBan(JsonNode d, boolean banned) {
        if (!ours(d)) return;
        JsonNode user = d.path("user");
        log("log.bans", embed(banned ? "Gebannt" : "Entbannt", "<@" + user.path("id").asText() + "> (" + name(user) + ")", banned ? 0xED4245 : 0x3BA55D));
    }

    void onChannel(JsonNode d, boolean created) {
        if (!ours(d)) return;
        String id = d.path("id").asText();
        if (!created) removeTemp(id);
        if (temps().contains(id)) return;
        String kind = switch (d.path("type").asInt()) {
            case 2 -> "Sprachkanal";
            case 4 -> "Kategorie";
            case 5 -> "Ankündigungskanal";
            case 13 -> "Bühne";
            case 15 -> "Forum";
            default -> "Textkanal";
        };
        log("log.channels", embed(created ? kind + " angelegt" : kind + " gelöscht", (created ? "<#" + id + "> " : "") + "**" + d.path("name").asText() + "**",
                created ? 0x3BA55D : 0xED4245));
    }

    void dm(String userId, String text) {
        try {
            String channel = c().post("/users/@me/channels", Json.object().put("recipient_id", userId)).path("id").asText();
            c().post("/channels/" + channel + "/messages", noPings(Json.object().put("content", cut(text, 2000))));
        } catch (IOException e) {
            // DMs closed
        }
    }

    static long snowflakeTime(String id) {
        try {
            return (Long.parseLong(id) >> 22) + 1420070400000L;
        } catch (NumberFormatException e) {
            return System.currentTimeMillis();
        }
    }

    /* ---------------------------------------------------------------- voice */

    private Set<String> temps() {
        String raw = state("voice.temp");
        return raw == null ? new HashSet<>() : new HashSet<>(Json.read(raw, new TypeReference<List<String>>() { }));
    }

    private void saveTemps(Set<String> temps) {
        state("voice.temp", temps.isEmpty() ? null : Json.write(new ArrayList<>(temps)));
    }

    private void removeTemp(String channel) {
        Set<String> temps = temps();
        if (temps.remove(channel)) saveTemps(temps);
    }

    void onVoiceState(JsonNode d) throws IOException {
        if (!ours(d)) return;
        String userId = d.path("user_id").asText();
        String now = d.path("channel_id").asText("");
        if (now.equals("null")) now = "";
        String before = voice.getOrDefault(userId, "");
        if (now.isEmpty()) voice.remove(userId);
        else voice.put(userId, now);
        remember(userId, d.path("member"), d.path("member").path("user"));
        if (before.equals(now)) return; // mute, deafen, stream …

        JsonNode user = d.path("member").path("user");
        if (!user.path("bot").asBoolean(false)) {
            String who = "<@" + userId + ">";
            ObjectNode body = before.isEmpty() ? embed("Sprachkanal betreten", who + " → <#" + now + ">", 0x3BA55D)
                    : now.isEmpty() ? embed("Sprachkanal verlassen", who + " ← <#" + before + ">", 0x747F8D)
                    : embed("Sprachkanal gewechselt", who + ": <#" + before + "> → <#" + now + ">", 0x5865F2);
            log("log.voice", body);
        }

        Feat temp = on("voice.temp");
        if (temp != null && now.equals(temp.s("lobby")) && !user.path("bot").asBoolean(false)) {
            String display = user.isMissingNode() ? userId : name(user);
            String name = cut(temp.s("name").replace("{user.name}", display).replace("{user}", display), 100);
            ObjectNode channel = Json.object().put("name", name.isBlank() ? "Sprachkanal" : name).put("type", 2);
            String category = temp.s("category");
            if (category.isBlank()) {
                try {
                    category = c().get("/channels/" + temp.s("lobby")).path("parent_id").asText("");
                } catch (IOException ignored) {
                    category = "";
                }
            }
            if (!category.isBlank() && !category.equals("null")) channel.put("parent_id", category);
            if (temp.i("limit") > 0) channel.put("user_limit", temp.i("limit"));
            if (temp.b("ownerManage")) {
                channel.putArray("permission_overwrites").addObject().put("id", userId).put("type", 1)
                        .put("allow", String.valueOf(MANAGE_CHANNELS | MOVE | VIEW | CONNECT));
            }
            String created = c().post("/guilds/" + guild.get() + "/channels", channel).path("id").asText();
            Set<String> temps = temps();
            temps.add(created);
            saveTemps(temps);
            c().patch("/guilds/" + guild.get() + "/members/" + userId, Json.object().put("channel_id", created));
        }
        if (!before.isEmpty() && temps().contains(before) && !voice.containsValue(before)) {
            try {
                c().delete("/channels/" + before);
            } catch (DiscordClient.DiscordException e) {
                if (e.status() != 404) throw e;
            }
            removeTemp(before);
        }
    }

    /** Every minute: voice XP for everyone talking with others. */
    private void minute() throws IOException {
        Feat f = on("level.voice");
        if (f == null || on("level.xp") == null) return;
        Map<String, Integer> perChannel = new HashMap<>();
        voice.values().forEach(ch -> perChannel.merge(ch, 1, Integer::sum));
        for (Map.Entry<String, String> e : new ArrayList<>(voice.entrySet())) {
            if (perChannel.getOrDefault(e.getValue(), 0) < 2) continue;
            MemberState state = members.get(e.getKey());
            addXp(e.getKey(), state == null ? e.getKey() : state.name(), f.i("perMinute"), -1, 0, 1, "");
        }
    }

    /** Every ten minutes: counter channels and the bot's status (Discord allows two renames per 10 minutes). */
    private void tenMinutes() throws IOException {
        loadGuild(true);
        Map<String, String> values = new HashMap<>();
        values.put("players", String.valueOf(network.players()));
        values.put("services", String.valueOf(network.services()));
        Feat stats = on("voice.stats");
        if (stats != null) {
            JsonNode g = c().get("/guilds/" + guild.get() + "?with_counts=true");
            values.put("members", String.valueOf(g.path("approximate_member_count").asInt()));
            values.put("online", String.valueOf(g.path("approximate_presence_count").asInt()));
            for (ObjectNode counter : stats.entries("counters")) {
                String channel = counter.path("channel").asText();
                if (channel.isBlank()) continue;
                String name = cut(BotMessages.fill(counter.path("format").asText(), values), 100);
                try {
                    c().patch("/channels/" + channel, Json.object().put("name", name));
                } catch (IOException e) {
                    LOG.debug("Discord: Zähler-Kanal nicht umbenannt: {}", e.getMessage());
                }
            }
        }
        presence();
    }

    void presence() {
        Feat f = on("nexo.presence");
        DiscordClient c = client.get();
        if (f == null || c == null) return;
        Map<String, String> values = Map.of("players", String.valueOf(network.players()), "services", String.valueOf(network.services()));
        c.setPresence(cut(BotMessages.fill(f.s("format"), values), 128), Integer.parseInt(f.s("type").isBlank() ? "0" : f.s("type")));
    }

    Optional<JsonNode> channelInfo(String id) {
        try {
            return Optional.of(c().get("/channels/" + id));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    Map<String, String> roleNames() {
        return roleNames;
    }
}
