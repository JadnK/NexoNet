package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.auth.SessionService;
import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.db.Database;
import io.javalin.Javalin;
import io.javalin.config.SizeUnit;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HandlerType;
import io.javalin.http.HttpResponseException;
import io.javalin.http.UnauthorizedResponse;
import io.javalin.http.staticfiles.Location;
import io.javalin.json.JavalinJackson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The web panel: static single-page app plus the JSON API under {@code /api}. */
public final class WebServer {

    private static final Logger LOG = LoggerFactory.getLogger(WebServer.class);
    private static final Set<String> PUBLIC = Set.of("/api/auth/status", "/api/auth/login", "/api/setup", "/api/setup/import",
            "/api/auth/forgot-password", "/api/auth/reset-password");
    private static final Set<String> TWO_FACTOR_SETUP = Set.of("/api/auth/me", "/api/auth/logout",
            "/api/account/totp/setup", "/api/account/totp/enable", "/api/account/password");

    private final HeadServices s;
    private Javalin app;
    private BackupRoutes backupRoutes;
    private DiscordRoutes discordRoutes;

    public WebServer(HeadServices services) {
        this.s = services;
    }

    public void start() {
        byte[] indexHtml = readIndex();
        boolean hasPanel = indexHtml != null;
        app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            config.jsonMapper(new JavalinJackson(de.jadenk.nexonet.node.util.Json.mapper(), false));
            config.http.maxRequestSize = 80L * 1024 * 1024;
            config.jetty.multipartConfig.maxFileSize(512, SizeUnit.MB);
            config.jetty.multipartConfig.maxInMemoryFileSize(8, SizeUnit.MB);
            config.jetty.multipartConfig.maxTotalRequestSize(1024, SizeUnit.MB);
            config.jetty.modifyWebSocketServletFactory(factory -> {
                factory.setIdleTimeout(Duration.ofMinutes(2));
                factory.setMaxTextMessageSize(64 * 1024);
            });
            if (hasPanel) {
                // build output with hashed names: cached for good, a missing one is a real 404
                config.staticFiles.add(staticFiles -> {
                    staticFiles.hostedPath = "/assets";
                    staticFiles.directory = "/web/assets";
                    staticFiles.location = Location.CLASSPATH;
                    staticFiles.headers = Map.of("Cache-Control", "public, max-age=31536000, immutable");
                });
                // favicon, boot.js …; index.html is served below
                config.staticFiles.add(staticFiles -> {
                    staticFiles.hostedPath = "/";
                    staticFiles.directory = "/web";
                    staticFiles.location = Location.CLASSPATH;
                    staticFiles.headers = Map.of("Cache-Control", "no-cache");
                    staticFiles.skipFileFunction = request -> {
                        String path = request.getRequestURI();
                        return path.equals("/") || path.endsWith("/index.html") || path.startsWith("/assets/");
                    };
                });
                // every page of the panel. Never stored: all files in the jar carry the same date, so after an
                // update the browser was told "unchanged" and kept an old page whose scripts no longer exist –
                // a black screen until Ctrl+Shift+F5.
                config.spaRoot.addHandler("/", ctx -> {
                    if (ctx.path().startsWith("/assets/") || ctx.path().startsWith("/api/")) {
                        ctx.status(404).result("Not found");
                        return;
                    }
                    ctx.header("Cache-Control", "no-store");
                    ctx.contentType("text/html; charset=utf-8");
                    ctx.result(indexHtml);
                });
            }
        });

        app.before(ctx -> {
            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.header("X-Frame-Options", "DENY");
            ctx.header("Referrer-Policy", "same-origin");
            ctx.header("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
            ctx.header("Content-Security-Policy", "default-src 'self'; img-src 'self' data: https:; "
                    + "style-src 'self' 'unsafe-inline'; script-src 'self'; connect-src 'self' ws: wss:; font-src 'self' data:; "
                    + "frame-ancestors 'none'; base-uri 'self'; form-action 'self'");
        });
        app.before("/api/*", this::authenticate);

        app.exception(HttpResponseException.class, (e, ctx) ->
                ctx.status(e.getStatus()).json(Map.of("error", e.getMessage() == null ? "Fehler" : e.getMessage())));
        app.exception(IllegalArgumentException.class, (e, ctx) ->
                ctx.status(400).json(Map.of("error", e.getMessage() == null ? "Ungültige Eingabe" : e.getMessage())));
        app.exception(NoSuchFileException.class, (e, ctx) ->
                ctx.status(404).json(Map.of("error", "Nicht gefunden: " + e.getMessage())));
        app.exception(java.nio.file.AccessDeniedException.class, (e, ctx) -> {
            String message = de.jadenk.nexonet.node.util.FileAccess.explain(java.nio.file.Path.of(e.getFile()), s.dataDir());
            LOG.warn(message);
            ctx.status(403).json(Map.of("error", message));
        });
        app.exception(IOException.class, (e, ctx) ->
                ctx.status(409).json(Map.of("error", e.getMessage() == null ? "Fehler" : e.getMessage())));
        app.exception(Database.DatabaseException.class, (e, ctx) -> {
            LOG.error("Datenbankfehler bei {} {}", ctx.method(), ctx.path(), e);
            ctx.status(500).json(Map.of("error", "Datenbankfehler"));
        });
        app.exception(Exception.class, (e, ctx) -> {
            LOG.error("Fehler bei {} {}", ctx.method(), ctx.path(), e);
            ctx.status(500).json(Map.of("error", "Interner Fehler – Details stehen im Log der Node"));
        });

        new AuthRoutes(s, this).register(app);
        ServiceRoutes serviceRoutes = new ServiceRoutes(s);
        serviceRoutes.register(app);
        backupRoutes = new BackupRoutes(s);
        backupRoutes.register(app);
        new TaskRoutes(s).register(app);
        TemplateRoutes templateRoutes = new TemplateRoutes(s);
        templateRoutes.register(app);
        new FileCopyRoutes(s, java.util.Map.of("template", templateRoutes.files(), "service", serviceRoutes.files())).register(app);
        new SoftwareRoutes(s).register(app);
        new MarketplaceRoutes(s).register(app);
        new NodeRoutes(s).register(app);
        new UserRoutes(s).register(app);
        new SystemRoutes(s).register(app);
        new RankRoutes(s).register(app);
        new PunishmentRoutes(s).register(app);
        new DatabaseRoutes(s).register(app);
        discordRoutes = new DiscordRoutes(s);
        discordRoutes.register(app);
        new LiveSocket(s, this).register(app);

        app.start(s.config().web.host, s.config().web.port);
        backupRoutes.start();
        discordRoutes.start();
        LOG.info("Web-Panel läuft auf http://{}:{}{}", s.config().web.host.equals("0.0.0.0") ? "<server-ip>" : s.config().web.host,
                s.config().web.port, hasPanel ? "" : " (ohne Oberfläche – Build ohne :nexonet-web)");
    }

    public void stop() {
        if (backupRoutes != null) backupRoutes.stop();
        if (discordRoutes != null) discordRoutes.stop();
        if (app != null) {
            app.stop();
        }
    }

    /* ---------------------------------------------------------------- authentication */

    private void authenticate(Context ctx) {
        String path = ctx.path();
        if (ctx.method() == HandlerType.OPTIONS) {
            return;
        }
        boolean bearer = Optional.ofNullable(ctx.header("Authorization")).map(h -> h.startsWith("Bearer ")).orElse(false);
        // Simple CSRF protection: browsers cannot add custom headers to cross-site requests without CORS.
        if (!bearer && ctx.method() != HandlerType.GET && ctx.method() != HandlerType.HEAD
                && !"nexonet".equals(ctx.header("X-Requested-With"))) {
            throw new ForbiddenResponse("Anfrage ohne X-Requested-With-Header abgelehnt");
        }
        if (PUBLIC.contains(path) || path.equals("/api/ws")) {
            return;
        }
        // a complete export is one consistent state: no changes until it is written (logging in and out still works)
        if (s.services().everythingLocked() && ctx.method() != HandlerType.GET && ctx.method() != HandlerType.HEAD
                && !path.startsWith("/api/auth/")) {
            throw new HttpResponseException(423, "Ein vollständiger Export läuft – Änderungen sind gleich wieder möglich");
        }
        AccessContext access = resolve(ctx).orElseThrow(() -> new UnauthorizedResponse("Nicht angemeldet"));
        ctx.attribute(Api.ACCESS, access);
        if (s.settings().bool("security.require2fa") && !access.user().totpEnabled() && !access.viaApiToken()
                && !TWO_FACTOR_SETUP.contains(path)) {
            throw new ForbiddenResponse("Zwei-Faktor-Anmeldung ist Pflicht. Bitte zuerst unter Konto einrichten.");
        }
    }

    Optional<AccessContext> resolve(Context ctx) {
        String ip = Api.ip(ctx, s.config());
        String header = ctx.header("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return s.sessions().validateApiToken(header.substring(7).trim())
                    .flatMap(token -> s.users().findUser(token.userId()))
                    .filter(user -> !user.disabled())
                    .map(user -> new AccessContext(user, s.users().permissions(user), ip, true, null));
        }
        return resolveSession(ctx.cookie(SessionService.COOKIE), ip);
    }

    Optional<AccessContext> resolveSession(String token, String ip) {
        if (token == null) {
            return Optional.empty();
        }
        return s.sessions().validate(token)
                .flatMap(session -> s.users().findUser(session.userId()))
                .filter(user -> !user.disabled())
                .map(user -> new AccessContext(user, s.users().permissions(user), ip, false, token));
    }

    void setSessionCookie(Context ctx, String token) {
        long maxAge = s.settings().sessionTtl().toSeconds();
        String cookie = SessionService.COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + maxAge
                + (s.config().web.secureCookies ? "; Secure" : "");
        ctx.res().addHeader("Set-Cookie", cookie);
    }

    /** Only sent to the login – nothing else needs it. */
    void setTrustCookie(Context ctx, String token) {
        ctx.res().addHeader("Set-Cookie", SessionService.TRUST_COOKIE + "=" + token + "; Path=/api/auth/login; HttpOnly; "
                + "SameSite=Strict; Max-Age=" + SessionService.TRUST_TTL.toSeconds() + (s.config().web.secureCookies ? "; Secure" : ""));
    }

    void clearSessionCookie(Context ctx) {
        ctx.res().addHeader("Set-Cookie", SessionService.COOKIE + "=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0"
                + (s.config().web.secureCookies ? "; Secure" : ""));
    }

    /** Capabilities of the user for the panel's navigation: "all", "some" or "none" per permission. */
    static Map<String, String> capabilities(AccessContext access) {
        Map<String, String> result = new java.util.LinkedHashMap<>();
        for (Permission permission : Permission.values()) {
            result.put(permission.key(), access.can(permission) ? "all" : access.canAny(permission) ? "some" : "none");
        }
        return result;
    }

    static Map<String, Object> me(HeadServices s, AccessContext access, boolean require2fa) {
        UserService.User user = access.user();
        Map<String, Object> me = new java.util.LinkedHashMap<>();
        me.put("id", user.id());
        me.put("username", user.username());
        me.put("totpEnabled", user.totpEnabled());
        me.put("roles", user.roles().stream().map(r -> Map.of("id", r.id(), "name", r.name(), "color", r.color())).toList());
        me.put("grants", access.permissions().grants());
        me.put("admin", access.permissions().isAdmin());
        me.put("capabilities", capabilities(access));
        me.put("access", access.permissions().limit());
        // Task and template permissions per name, worked out here so the panel needs no copy of the matching rules.
        Map<String, List<String>> tasks = new java.util.LinkedHashMap<>();
        for (de.jadenk.nexonet.node.task.ServiceTask task : s.tasks().list()) {
            List<String> keys = scoped(access, Permission.Scope.TASK, task.name);
            if (!keys.isEmpty()) { // names outside the user's reach are not even listed
                tasks.put(task.name, keys);
            }
        }
        Map<String, List<String>> templates = new java.util.LinkedHashMap<>();
        try {
            for (String template : s.templates().names()) {
                List<String> keys = scoped(access, Permission.Scope.TEMPLATE, template);
            if (!keys.isEmpty()) { // names outside the user's reach are not even listed
                templates.put(template, keys);
            }
            }
        } catch (java.io.IOException ignored) {
            // the panel then falls back to its own matching
        }
        me.put("taskAccess", tasks);
        me.put("templateAccess", templates);
        me.put("require2fa", require2fa && !user.totpEnabled());
        return me;
    }

    private static List<String> scoped(AccessContext access, Permission.Scope kind, String name) {
        List<String> keys = new java.util.ArrayList<>();
        for (Permission permission : Permission.values()) {
            if (permission.scope() == kind && access.can(permission, name)) {
                keys.add(permission.key());
            }
        }
        return keys;
    }

    private static byte[] readIndex() {
        try (java.io.InputStream in = WebServer.class.getResourceAsStream("/web/index.html")) {
            return in == null ? null : in.readAllBytes();
        } catch (java.io.IOException e) {
            return null;
        }
    }
}
