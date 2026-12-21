package de.jadenk.nexonet.node.notify;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.util.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Sends short messages about the network to a Discord channel (webhook). Never blocks the caller. */
public final class Notifier {

    /** What happened – each kind can be switched on or off in the settings. */
    public enum Kind {
        CRASH("crash", 0xE06A56),
        CRASHLOOP("crashloop", 0xC0392B),
        NODE("node", 0xE3B23C),
        UPDATE("update", 0x7FA7C9),
        PENDING("pending", 0xE3B23C),
        MAINTENANCE("maintenance", 0xC49BD6),
        PUNISH("punish", 0x95A29C);

        public final String key;
        final int color;

        Kind(String key, int color) {
            this.key = key;
            this.color = color;
        }
    }

    public static final String WEBHOOK = "notify.discordWebhook";
    public static final String WEBHOOK_PATTERN =
            "https://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/api/webhooks/\\d{5,25}/[A-Za-z0-9_\\-]{20,100}";

    private static final Logger LOG = LoggerFactory.getLogger(Notifier.class);

    private final SettingsService settings;
    private final MailService mail;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-notify");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, Long> lastSent = new ConcurrentHashMap<>();
    private final Deque<Long> recent = new ArrayDeque<>();

    public Notifier(SettingsService settings) {
        this(settings, null);
    }

    public Notifier(SettingsService settings, MailService mail) {
        this.settings = settings;
        this.mail = mail;
    }

    public boolean enabled(Kind kind) {
        return !settings.get(WEBHOOK).isBlank() && !"false".equals(settings.get("notify.on." + kind.key));
    }

    /**
     * Sends a message if a webhook is set and this kind is switched on. The same title is sent at most once
     * a minute, and at most 20 messages a minute overall – a crash loop does not flood the channel.
     */
    public void send(Kind kind, String title, String text) {
        if (!enabled(kind) && (mail == null || !mail.enabled() || !settings.bool("mail.on." + kind.key))) {
            return;
        }
        long now = System.currentTimeMillis();
        Long previous = lastSent.put(kind.key + "|" + title, now);
        if (previous != null && now - previous < 60_000) {
            return;
        }
        synchronized (recent) {
            while (!recent.isEmpty() && now - recent.peekFirst() > 60_000) {
                recent.removeFirst();
            }
            if (recent.size() >= 20) {
                return;
            }
            recent.addLast(now);
        }
        if (mail != null) mail.event(kind, title, text);
        if (enabled(kind)) {
            String webhook = settings.get(WEBHOOK);
            sender.execute(() -> {
                String error = post(webhook, kind.color, title, text);
                if (error != null) LOG.warn("Discord-Benachrichtigung fehlgeschlagen: {}", error);
            });
        }
    }

    /** Sends a test message right away; returns null on success, otherwise what went wrong. */
    public String test() {
        String webhook = settings.get(WEBHOOK);
        if (webhook.isBlank()) {
            return "Es ist noch kein Webhook eingetragen";
        }
        return post(webhook, 0x6CC483, "NexoNet ist verbunden", "Ab jetzt landen Meldungen aus dem Netzwerk in diesem Kanal.");
    }

    private String post(String webhook, int color, String title, String text) {
        if (!webhook.matches(WEBHOOK_PATTERN)) {
            return "Ungültige Webhook-Adresse";
        }
        ObjectNode body = Json.object();
        body.put("username", "NexoNet");
        body.putObject("allowed_mentions").putArray("parse"); // never ping @everyone or roles
        ArrayNode embeds = body.putArray("embeds");
        ObjectNode embed = embeds.addObject();
        embed.put("title", limit(title, 250));
        if (text != null && !text.isBlank()) {
            embed.put("description", limit(text, 1800));
        }
        embed.put("color", color);
        embed.put("timestamp", Instant.now().toString());
        String network = settings.get("network.name");
        if (!network.isBlank()) {
            embed.putObject("footer").put("text", limit(network, 100));
        }
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(webhook))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .header("User-Agent", "NexoNet")
                            .POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                return "Discord antwortet mit HTTP " + response.statusCode()
                        + (response.statusCode() == 404 ? " – der Webhook wurde gelöscht" : "");
            }
            return null;
        } catch (java.io.IOException e) {
            return "Discord nicht erreichbar: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "unterbrochen";
        }
    }

    private static String limit(String text, int max) {
        String clean = text == null ? "" : text.replaceAll("[\\p{Cntrl}&&[^\\n]]", "");
        return clean.length() > max ? clean.substring(0, max - 1) + "…" : clean;
    }
}
