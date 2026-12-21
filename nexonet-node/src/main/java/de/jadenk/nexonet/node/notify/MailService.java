package de.jadenk.nexonet.node.notify;

import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.util.Json;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** SMTP delivery is disabled until explicitly configured; all SMTP connections require TLS. */
public final class MailService {
    private static final Logger LOG = LoggerFactory.getLogger(MailService.class);
    private final SettingsService settings;
    private final UserService users;
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(100), r -> {
                Thread thread = new Thread(r, "nexonet-mail");
                thread.setDaemon(true);
                return thread;
            }, (r, executor) -> LOG.warn("E-Mail-Warteschlange voll; Nachricht verworfen"));

    public MailService(SettingsService settings, UserService users) {
        this.settings = settings;
        this.users = users;
    }

    public boolean enabled() {
        return settings.bool("mail.enabled");
    }

    public boolean resetAvailable() {
        return enabled() && !settings.get("mail.host").isBlank()
                && !settings.get("mail.from").isBlank() && !settings.get("mail.publicUrl").isBlank();
    }

    public void event(Notifier.Kind kind, String title, String text) {
        if (!enabled() || !settings.bool("mail.on." + kind.key)) return;
        for (long id : recipientIds()) {
            enqueue(() -> {
                if (!settings.bool("mail.on." + kind.key) || !recipientIds().contains(id)) return;
                var user = users.findUser(id);
                if (user.isPresent() && !user.get().disabled() && !user.get().email().isBlank()) {
                    send(user.get().email(), title, text, null);
                }
            });
        }
    }

    private List<Long> recipientIds() {
        List<Long> ids = new ArrayList<>();
        Json.tree(settings.get("mail.recipients")).forEach(id -> ids.add(id.asLong()));
        return ids.stream().distinct().toList();
    }

    public void passwordReset(UserService.User user, String token) {
        String base = settings.get("mail.publicUrl").replaceAll("/+$", "");
        enqueue(() -> send(user.email(), "Passwort zurücksetzen",
                "Für dein Konto " + user.username() + " wurde ein neues Passwort angefordert. "
                        + "Der Link ist 30 Minuten gültig und kann nur einmal verwendet werden. "
                        + "Falls du das nicht warst, ignoriere diese Nachricht.",
                base + "/reset-password#reset=" + token));
    }

    public void invitation(UserService.User user, String token) throws MessagingException {
        if (!resetAvailable()) throw new IllegalArgumentException("E-Mail-Dienst und öffentliche HTTPS-Panel-Adresse müssen eingerichtet sein");
        String base = settings.get("mail.publicUrl").replaceAll("/+$", "");
        send(user.email(), "Einladung zu NexoNet",
                "Für dich gibt es das Konto " + user.username() + ". "
                        + "Lege über den Link dein eigenes Passwort fest. Der Link ist 24 Stunden gültig und kann nur einmal verwendet werden. "
                        + "Falls du keine Einladung erwartest, ignoriere diese Nachricht.",
                base + "/reset-password#reset=" + token, "Passwort festlegen");
    }

    @FunctionalInterface
    private interface Delivery {
        void send() throws MessagingException;
    }

    private void enqueue(Delivery delivery) {
        sender.execute(() -> {
            if (!enabled()) return;
            try {
                delivery.send();
            } catch (MessagingException | IllegalArgumentException e) {
                LOG.warn("E-Mail-Versand fehlgeschlagen: {}", e.getMessage());
            }
        });
    }

    public void test(String recipient) throws MessagingException {
        if (!enabled()) throw new IllegalArgumentException("Der E-Mail-Dienst ist ausgeschaltet");
        send(UserService.validateEmail(recipient, true), "NexoNet ist verbunden",
                "Der E-Mail-Versand ist eingerichtet.", null);
    }

    private void send(String recipient, String subject, String text, String link) throws MessagingException {
        send(recipient, subject, text, link, "Passwort zurücksetzen");
    }

    private void send(String recipient, String subject, String text, String link, String linkLabel) throws MessagingException {
        String host = settings.get("mail.host");
        String from = settings.get("mail.from");
        if (host.isBlank() || from.isBlank()) throw new IllegalArgumentException("SMTP-Server und Absender fehlen");
        Properties props = new Properties();
        props.setProperty("mail.smtp.host", host);
        props.setProperty("mail.smtp.port", settings.get("mail.port"));
        props.setProperty("mail.smtp.connectiontimeout", "10000");
        props.setProperty("mail.smtp.timeout", "10000");
        props.setProperty("mail.smtp.writetimeout", "10000");
        props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        if (!settings.get("mail.username").isBlank()) props.setProperty("mail.smtp.auth", "true");
        if ("TLS".equals(settings.get("mail.security"))) props.setProperty("mail.smtp.ssl.enable", "true");
        else {
            props.setProperty("mail.smtp.starttls.enable", "true");
            props.setProperty("mail.smtp.starttls.required", "true");
        }
        Session session = Session.getInstance(props);
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(from));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient));
        message.setSubject(subject, StandardCharsets.UTF_8.name());
        message.setContent(html(settings.get("network.name"), subject, text, link, linkLabel), "text/html; charset=UTF-8");
        String username = settings.get("mail.username");
        try (Transport transport = session.getTransport("smtp")) {
            if (username.isBlank()) transport.connect();
            else transport.connect(host, username, settings.raw("secret.smtpPassword").orElse(""));
            transport.sendMessage(message, message.getAllRecipients());
        }
    }

    static String html(String network, String title, String text, String link) {
        return html(network, title, text, link, "Passwort zurücksetzen");
    }

    static String html(String network, String title, String text, String link, String linkLabel) {
        return "<!doctype html><html lang=\"de\"><body style=\"margin:0;background:#111b18;color:#e9eee9;font-family:Arial,sans-serif\">"
                + "<div style=\"max-width:560px;margin:32px auto;padding:32px;background:#1c2a24;border-top:4px solid #e3b23c;border-radius:8px\">"
                + "<p style=\"color:#e3b23c;font-weight:bold\">NEXONET · " + escape(network) + "</p>"
                + "<h1 style=\"font-size:24px\">" + escape(title) + "</h1><p style=\"line-height:1.6\">"
                + escape(text).replace("\n", "<br>") + "</p>"
                + (link == null ? "" : "<p><a style=\"display:inline-block;background:#e3b23c;color:#17221c;padding:12px 20px;"
                        + "border-radius:4px;text-decoration:none;font-weight:bold\" href=\"" + escape(link) + "\">"
                        + escape(linkLabel) + "</a></p>")
                + "<p style=\"color:#aab8ad;font-size:12px\">Automatische Nachricht von NexoNet</p></div></body></html>";
    }

    private static String escape(String text) {
        return (text == null ? "" : text).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    public void shutdown() {
        sender.shutdownNow();
    }
}
