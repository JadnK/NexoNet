package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.SessionService;
import de.jadenk.nexonet.node.auth.Totp;
import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.software.SoftwareProvider;
import de.jadenk.nexonet.node.software.SoftwareType;
import de.jadenk.nexonet.node.task.Environment;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Login, logout, first-run setup and the user's own account (password, 2FA, tokens, sessions). */
final class AuthRoutes {

    private static final Logger LOG = LoggerFactory.getLogger(AuthRoutes.class);

    private final HeadServices s;
    private final WebServer web;

    AuthRoutes(HeadServices services, WebServer web) {
        this.s = services;
        this.web = web;
    }

    void register(Javalin app) {
        app.get("/api/auth/status", this::status);
        app.post("/api/auth/login", this::login);
        app.post("/api/auth/logout", this::logout);
        app.post("/api/auth/forgot-password", this::forgotPassword);
        app.post("/api/auth/reset-password", this::resetPassword);
        app.get("/api/auth/me", ctx -> ctx.json(WebServer.me(s, Api.access(ctx), s.settings().bool("security.require2fa"))));
        app.post("/api/setup", this::setup);

        app.post("/api/account/password", this::changePassword);
        app.get("/api/account/sessions", this::sessions);
        app.delete("/api/account/sessions/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            s.sessions().revokeByHash(access.userId(), ctx.pathParam("id"));
            ctx.json(Api.ok());
        });
        app.post("/api/account/totp/setup", ctx -> {
            AccessContext access = Api.access(ctx);
            String secret = Totp.newSecret();
            ctx.json(Map.of("secret", secret, "uri", Totp.uri("NexoNet " + s.settings().get("network.name"),
                    access.username(), secret)));
        });
        app.get("/api/account/trusted-devices", ctx ->
                ctx.json(Map.of("count", s.sessions().trustedDeviceCount(Api.access(ctx).userId()))));
        app.delete("/api/account/trusted-devices", ctx -> {
            AccessContext access = Api.access(ctx);
            s.sessions().forgetDevices(access.userId());
            s.audit().log(access, "account.trusted.forget", null);
            ctx.res().addHeader("Set-Cookie", SessionService.TRUST_COOKIE + "=; Path=/api/auth/login; HttpOnly; SameSite=Strict; Max-Age=0");
            ctx.json(Api.ok());
        });
        app.post("/api/account/totp/enable", this::enableTotp);
        app.post("/api/account/totp/disable", this::disableTotp);
        app.get("/api/account/tokens", ctx -> ctx.json(s.sessions().tokensOf(Api.access(ctx).userId())));
        app.post("/api/account/tokens", this::createToken);
        app.delete("/api/account/tokens/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            if (!s.sessions().deleteApiToken(access.userId(), Long.parseLong(ctx.pathParam("id")))) {
                throw new BadRequestResponse("Token nicht gefunden");
            }
            s.audit().log(access, "account.token.delete", ctx.pathParam("id"));
            ctx.json(Api.ok());
        });
    }

    private void status(Context ctx) {
        ObjectNode status = Json.object();
        boolean setupRequired = s.users().countUsers() == 0;
        status.put("setupRequired", setupRequired);
        status.put("version", Version.get());
        status.put("networkName", s.settings().get("network.name"));
        status.put("passwordResetAvailable", s.mail().resetAvailable());
        Optional<AccessContext> access = setupRequired ? Optional.empty() : web.resolve(ctx);
        status.put("authenticated", access.isPresent());
        access.ifPresent(a -> status.set("user", Json.toTree(WebServer.me(s, a, s.settings().bool("security.require2fa")))));
        ctx.json(status);
    }

    private void login(Context ctx) {
        JsonNode body = Api.body(ctx);
        String username = body.path("username").asText("").trim();
        String password = body.path("password").asText("");
        String code = body.path("code").asText("").trim();
        String ip = Api.ip(ctx, s.config());
        String ipKey = "ip:" + ip;
        String userKey = "user:" + username.toLowerCase(Locale.ROOT);
        long wait = Math.max(s.sessions().lockedFor(ipKey), s.sessions().lockedFor(userKey));
        if (wait > 0) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).json(Map.of(
                    "error", "Zu viele Fehlversuche. Bitte " + wait + " Sekunden warten.", "retryAfter", wait));
            return;
        }
        Optional<String> credential = username.isEmpty() ? Optional.empty() : s.sessions().credentialSnapshot(username);
        Optional<UserService.User> user = credential.isEmpty() ? Optional.empty() : s.users().verifyPassword(username, password);
        if (user.isEmpty()) {
            s.sessions().recordFailure(ipKey);
            s.sessions().recordFailure(userKey);
            s.audit().anonymous(username, ip, "auth.failed", "Falsches Passwort");
            ctx.status(401).json(Map.of("error", "Benutzername oder Passwort ist falsch"));
            return;
        }
        if (user.get().disabled()) {
            s.audit().anonymous(username, ip, "auth.failed", "Konto deaktiviert");
            ctx.status(403).json(Map.of("error", "Dieses Konto ist deaktiviert"));
            return;
        }
        String verifiedSecret = null;
        boolean trustedDevice = false;
        if (user.get().totpEnabled()) {
            String secret = s.users().totpSecret(user.get().id()).orElse(null);
            if (code.isEmpty() && s.sessions().isTrusted(ctx.cookie(SessionService.TRUST_COOKIE), user.get().id(), secret)) {
                trustedDevice = true;
                verifiedSecret = secret;
            }
        }
        if (user.get().totpEnabled() && !trustedDevice) {
            if (code.isEmpty()) {
                ctx.status(401).json(Map.of("error", "Bitte den Code aus deiner Authenticator-App eingeben", "totpRequired", true));
                return;
            }
            String secret = s.users().totpSecret(user.get().id()).orElse(null);
            if (!Totp.verify(user.get().id(), secret, code)) {
                s.sessions().recordFailure(ipKey);
                s.sessions().recordFailure(userKey);
                s.audit().anonymous(username, ip, "auth.failed", "Falscher 2FA-Code");
                ctx.status(401).json(Map.of("error", "Der Code ist falsch oder abgelaufen", "totpRequired", true));
                return;
            }
            verifiedSecret = secret;
        }
        s.sessions().resetFailures(ipKey);
        s.sessions().resetFailures(userKey);
        String token = s.sessions().createAfterLogin(user.get().id(), ip, ctx.userAgent(),
                user.get().totpEnabled(), verifiedSecret, credential.orElseThrow()).orElseThrow(
                () -> new ForbiddenResponse("Kontoeinstellungen wurden geändert. Bitte erneut anmelden."));
        web.setSessionCookie(ctx, token);
        if (user.get().totpEnabled() && !trustedDevice && body.path("remember").asBoolean(false)) {
            web.setTrustCookie(ctx, s.sessions().trustDevice(user.get().id(), verifiedSecret, ip, ctx.userAgent()));
        }
        s.users().touchLogin(user.get().id());
        AccessContext access = new AccessContext(user.get(), s.users().permissions(user.get()), ip, false, token);
        s.audit().log(access, "auth.login", null, trustedDevice ? "gemerktes Gerät, ohne 2FA-Code" : null);
        ctx.json(WebServer.me(s, access, s.settings().bool("security.require2fa")));
    }

    private void logout(Context ctx) {
        String token = ctx.cookie(SessionService.COOKIE);
        s.sessions().revoke(token);
        web.clearSessionCookie(ctx);
        ctx.json(Api.ok());
    }

    private void forgotPassword(Context ctx) {
        String email = Api.body(ctx).path("email").asText("").trim();
        String ipKey = "reset-ip:" + Api.ip(ctx, s.config());
        String emailKey = "reset-email:" + Ids.sha256Hex(email.toLowerCase(Locale.ROOT));
        if (s.sessions().lockedFor(ipKey) > 0 || s.sessions().lockedFor(emailKey) > 0) {
            throw new io.javalin.http.TooManyRequestsResponse("Zu viele Anfragen. Bitte später erneut versuchen.");
        }
        s.sessions().recordFailure(ipKey);
        s.sessions().recordFailure(emailKey);
        if (s.mail().resetAvailable() && email.length() <= 254) {
            s.users().findByEmail(email).filter(user -> !user.disabled()).ifPresent(user -> {
                String token = Ids.token(32);
                s.users().createPasswordReset(user.id(), token, System.currentTimeMillis() + 30 * 60_000L);
                s.mail().passwordReset(user, token);
            });
        }
        ctx.json(Api.ok());
    }

    private void resetPassword(Context ctx) {
        String ipKey = "reset-confirm-ip:" + Api.ip(ctx, s.config());
        if (s.sessions().lockedFor(ipKey) > 0) {
            throw new io.javalin.http.TooManyRequestsResponse("Zu viele Anfragen. Bitte später erneut versuchen.");
        }
        s.sessions().recordFailure(ipKey);
        JsonNode body = Api.body(ctx);
        if (!s.mail().resetAvailable() || !s.users().resetPassword(body.path("token").asText(""),
                body.path("password").asText(""))) {
            throw new BadRequestResponse("Der Link ist ungültig oder abgelaufen");
        }
        s.sessions().resetFailures(ipKey);
        s.audit().anonymous("", Api.ip(ctx, s.config()), "account.password.reset", "Passwort per E-Mail zurückgesetzt");
        ctx.json(Api.ok());
    }

    private void setup(Context ctx) {
        if (s.users().countUsers() > 0) {
            throw new ConflictResponse("Die Einrichtung wurde bereits abgeschlossen");
        }
        JsonNode body = Api.body(ctx);
        String expected = s.setup().token();
        String given = body.path("token").asText("").toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (expected == null || !Ids.constantTimeEquals(expected.replace("-", ""), given)) {
            s.audit().anonymous(body.path("username").asText(""), Api.ip(ctx, s.config()), "setup.failed", "Falscher Setup-Code");
            throw new ForbiddenResponse("Der Setup-Code stimmt nicht. Er steht in der Konsole der Node und in setup-token.txt.");
        }
        String username = Api.required(body, "username");
        String password = Api.required(body, "password");
        UserService.validateUsername(username);
        UserService.validatePassword(password);
        long adminRole = s.users().findRole(UserService.ADMIN_ROLE).orElseThrow().id();
        String email = UserService.validateEmail(body.path("email").asText(""), true);
        UserService.User user = s.users().createUser(username, password, email, List.of(adminRole), List.of());

        String networkName = body.path("networkName").asText("").trim();
        if (!networkName.isEmpty()) {
            s.settings().update(Map.of("network.name", networkName));
        }
        String proxy = body.path("proxy").asText("VELOCITY").toUpperCase(Locale.ROOT);
        s.settings().update(Map.of("network.proxy", proxy.equals("BUNGEECORD") ? "BUNGEECORD" : "VELOCITY"));
        s.settings().set("minecraft.eulaAccepted", String.valueOf(body.path("eula").asBoolean(false)));
        s.setup().clear();
        try {
            Files.deleteIfExists(s.dataDir().resolve("setup-token.txt"));
        } catch (java.io.IOException ignored) {
            // not important
        }

        String ip = Api.ip(ctx, s.config());
        String token = s.sessions().create(user.id(), ip, ctx.userAgent());
        web.setSessionCookie(ctx, token);
        AccessContext access = new AccessContext(user, s.users().permissions(user), ip, false, token);
        s.audit().log(access, "setup.complete", username);

        if (body.path("starter").asBoolean(false)) {
            createStarterNetwork(access, proxy.equals("BUNGEECORD") ? Environment.BUNGEECORD : Environment.VELOCITY);
        }
        ctx.json(WebServer.me(s, access, false));
    }

    private void createStarterNetwork(AccessContext access, Environment proxyEnvironment) {
        try {
            ServiceTask proxy = ServiceTask.defaults("Proxy", proxyEnvironment);
            proxy.version = proxyEnvironment == Environment.VELOCITY ? newestStable(SoftwareType.VELOCITY, "3.4.0") : "latest";
            ServiceTask lobby = ServiceTask.defaults("Lobby", Environment.PAPER);
            lobby.version = newestStable(SoftwareType.PAPER, "1.21.4");
            lobby.fallback = true;
            lobby.fallbackPriority = 10;
            lobby.minOnline = 1;
            lobby.maxOnline = 4;
            lobby.autoScale.enabled = true;
            for (ServiceTask task : List.of(proxy, lobby)) {
                s.templates().createIfMissing(task.name);
                s.tasks().create(task);
            }
            s.audit().log(access, "setup.starter", "Proxy, Lobby");
        } catch (Exception e) {
            LOG.warn("Start-Netzwerk konnte nicht angelegt werden: {}", e.getMessage());
        }
    }

    private String newestStable(SoftwareType type, String fallback) {
        try {
            for (SoftwareProvider.VersionInfo version : s.software().versions(type)) {
                if (version.stable()) {
                    return version.id();
                }
            }
        } catch (Exception e) {
            LOG.debug("Versionsliste für {} nicht erreichbar: {}", type, e.getMessage());
        }
        return fallback;
    }

    private void changePassword(Context ctx) {
        AccessContext access = Api.access(ctx);
        JsonNode body = Api.body(ctx);
        if (!s.users().checkPassword(access.userId(), body.path("current").asText(""))) {
            throw new ForbiddenResponse("Das aktuelle Passwort ist falsch");
        }
        s.users().setPassword(access.userId(), Api.required(body, "password"));
        if (access.sessionToken() != null) {
            s.sessions().revokeOthers(access.userId(), access.sessionToken());
        }
        s.audit().log(access, "account.password", access.username());
        ctx.json(Api.ok());
    }

    private void sessions(Context ctx) {
        AccessContext access = Api.access(ctx);
        String current = access.sessionToken() == null ? null : Ids.sha256Hex(access.sessionToken());
        ctx.json(s.sessions().sessionsOf(access.userId()).stream().map(session -> {
            ObjectNode node = Json.object();
            node.put("id", session.idHash());
            node.put("createdAt", session.createdAt());
            node.put("lastSeenAt", session.lastSeenAt());
            node.put("ip", session.ip());
            node.put("userAgent", session.userAgent());
            node.put("current", session.idHash().equals(current));
            return node;
        }).toList());
    }

    private void enableTotp(Context ctx) {
        AccessContext access = Api.access(ctx);
        JsonNode body = Api.body(ctx);
        String secret = Api.required(body, "secret");
        if (!secret.matches("[A-Z2-7]{16,64}")) {
            throw new BadRequestResponse("Ungültiges Secret");
        }
        if (!Totp.verifySetup(secret, body.path("code").asText(""))) {
            throw new BadRequestResponse("Der Code passt nicht. Uhrzeit von Handy und Server prüfen.");
        }
        if (!s.users().enableTotp(access.userId(), secret, access.sessionToken())) {
            throw new BadRequestResponse("Zwei-Faktor-Anmeldung ist bereits aktiv oder das Konto ist deaktiviert");
        }
        s.audit().log(access, "account.2fa.enable", access.username());
        ctx.json(Api.ok());
    }

    private void disableTotp(Context ctx) {
        AccessContext access = Api.access(ctx);
        JsonNode body = Api.body(ctx);
        if (!s.users().checkPassword(access.userId(), body.path("password").asText(""))) {
            throw new ForbiddenResponse("Das Passwort ist falsch");
        }
        if (s.settings().bool("security.require2fa")) {
            throw new ForbiddenResponse("Zwei-Faktor-Anmeldung ist in diesem Netzwerk Pflicht");
        }
        s.users().setTotp(access.userId(), null, false);
        s.sessions().forgetDevices(access.userId());
        s.audit().log(access, "account.2fa.disable", access.username());
        ctx.json(Api.ok());
    }

    private void createToken(Context ctx) {
        AccessContext access = Api.access(ctx);
        if (access.viaApiToken()) {
            throw new ForbiddenResponse("API-Tokens können keine weiteren Tokens erstellen");
        }
        JsonNode body = Api.body(ctx);
        Integer days = body.hasNonNull("days") ? body.path("days").asInt() : null;
        SessionService.CreatedToken created = s.sessions().createApiToken(access.userId(), Api.required(body, "name"), days);
        s.audit().log(access, "account.token.create", created.token().name());
        ctx.status(201).json(Map.of("token", created.token(), "secret", created.plaintext()));
    }
}
