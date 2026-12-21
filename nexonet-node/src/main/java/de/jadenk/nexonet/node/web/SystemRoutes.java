package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.cluster.NodeManager;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.service.ServiceState;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.NotFoundResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Dashboard overview, audit log, network settings and background jobs. */
final class SystemRoutes {

    private final HeadServices s;

    SystemRoutes(HeadServices services) {
        this.s = services;
    }

    void register(Javalin app) {
        app.get("/api/overview", ctx -> {
            AccessContext access = Api.access(ctx);
            List<ServiceInfo> visible = s.services().list().stream()
                    .filter(i -> access.can(Permission.SERVICES_VIEW, i.task)).toList();
            ObjectNode overview = Json.object();
            overview.put("network", s.settings().get("network.name"));
            overview.put("version", Version.get());
            overview.put("uptimeMs", System.currentTimeMillis() - s.startedAt());
            overview.put("onlinePlayers", s.services().onlinePlayers());
            overview.put("maxPlayers", s.settings().integer("network.maxPlayers", 500));
            overview.put("proxyType", s.settings().proxyType().name());
            ObjectNode services = overview.putObject("services");
            services.put("total", visible.size());
            services.put("running", visible.stream().filter(i -> i.state == ServiceState.RUNNING).count());
            services.put("starting", visible.stream().filter(i -> i.state == ServiceState.PREPARING || i.state == ServiceState.STARTING).count());
            services.put("stopping", visible.stream().filter(i -> i.state == ServiceState.STOPPING).count());
            overview.put("tasks", s.tasks().list().size());
            List<NodeManager.NodeView> nodes = s.nodes().views();
            ObjectNode nodeInfo = overview.putObject("nodes");
            nodeInfo.put("total", nodes.size());
            nodeInfo.put("connected", nodes.stream().filter(NodeManager.NodeView::connected).count());
            nodeInfo.put("reservedMb", nodes.stream().mapToInt(n -> s.services().reservedOn(n.name())).sum());
            nodeInfo.put("maxMb", nodes.stream().filter(NodeManager.NodeView::connected).mapToInt(n -> n.stats().maxMemoryMb()).sum());
            overview.put("autoScalerPaused", s.autoScaler().paused());

            ArrayNode warnings = overview.putArray("warnings");
            // setup hints only for those who can act on them – not for friends with a few servers
            boolean operator = access.can(Permission.SETTINGS_MANAGE);
            if (operator && !s.settings().eulaAccepted()) {
                warnings.add(Json.object().put("id", "eula").put("text",
                        "Die Minecraft-EULA ist noch nicht akzeptiert – Server (außer Proxies) starten erst danach."));
            }
            if (access.permissions().isAdmin() && !access.user().totpEnabled()) {
                warnings.add(Json.object().put("id", "2fa").put("text",
                        "Dein Admin-Konto hat keine Zwei-Faktor-Anmeldung. Richte sie unter Konto ein."));
            }
            if (operator && nodes.size() > 1 && "127.0.0.1".equals(s.config().advertisedInternalHost())) {
                warnings.add(Json.object().put("id", "internal-host").put("text",
                        "Mehrere Nodes, aber diese Node meldet 127.0.0.1 als interne Adresse. Proxies auf anderen Nodes erreichen "
                                + "ihre Server dann nicht – setze network.internalHost auf die private IP."));
            }
            if (operator && LiveSocket.upgradeBlocked()) {
                warnings.add(Json.object().put("id", "websocket").put("text",
                        "Live-Updates kommen nicht durch: Der Reverse-Proxy leitet WebSockets nicht weiter. Im Nginx Proxy Manager "
                                + "beim Proxy-Host „Websockets Support“ einschalten (bei eigenem Nginx: proxy_set_header Upgrade/Connection, "
                                + "siehe docs/installation.md). Bis dahin aktualisiert das Panel alle paar Sekunden."));
            }
            if (operator && (s.config().services.runAsUser == null || s.config().services.runAsUser.isBlank())) {
                warnings.add(Json.object().put("id", "isolation").put("level", "info").put("text",
                        "Services laufen als derselbe Systembenutzer wie NexoNet. Für Netzwerke mit fremden Plugins: "
                                + "siehe docs/hardening.md (services.runAsUser)."));
            }
            ctx.json(overview);
        });

        app.get("/api/system/update", ctx -> {
            Api.access(ctx).require(Permission.SETTINGS_MANAGE);
            ctx.json(s.updater().view(!"false".equals(s.settings().get("updates.check"))));
        });

        app.post("/api/system/update/check", ctx -> {
            Api.access(ctx).require(Permission.SETTINGS_MANAGE);
            s.updater().check();
            ctx.json(s.updater().view(!"false".equals(s.settings().get("updates.check"))));
        });

        app.post("/api/system/update/install", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SETTINGS_MANAGE);
            de.jadenk.nexonet.node.update.Updater updater = s.updater();
            if (!updater.available()) {
                throw new BadRequestResponse("Es ist kein neueres Update verfügbar.");
            }
            try {
                updater.install(updater.latest());
            } catch (IllegalStateException e) {
                throw new BadRequestResponse(e.getMessage());
            }
            s.audit().log(access, "system.update", updater.latest().version(), "von " + de.jadenk.nexonet.node.Version.get());
            ctx.json(updater.view(!"false".equals(s.settings().get("updates.check"))));
        });

        app.post("/api/autoscaler", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SETTINGS_MANAGE);
            boolean paused = Api.body(ctx).path("paused").asBoolean();
            s.autoScaler().setPaused(paused);
            s.audit().log(access, paused ? "autoscaler.pause" : "autoscaler.resume", null);
            ctx.json(Map.of("paused", paused));
        });

        app.get("/api/audit", ctx -> {
            Api.access(ctx).require(Permission.AUDIT_VIEW);
            String before = ctx.queryParam("before");
            ctx.json(s.audit().list(Api.intQuery(ctx, "limit", 100), before == null ? null : Long.parseLong(before),
                    ctx.queryParam("user"), ctx.queryParam("action")));
        });

        app.get("/api/network/commands", ctx -> {
            Api.access(ctx).require(Permission.SETTINGS_MANAGE);
            ctx.json(java.util.Map.of("known", s.services().proxyCommands()));
        });

        app.get("/api/settings", ctx -> {
            Api.access(ctx).require(Permission.SETTINGS_MANAGE);
            Map<String, Object> result = new LinkedHashMap<>(s.settings().editable());
            result.put("mail.passwordSet", s.settings().raw("secret.smtpPassword").filter(v -> !v.isBlank()).isPresent());
            result.put("minecraft.eulaAccepted", s.settings().eulaAccepted());
            ObjectNode node = Json.object();
            node.set("values", Json.toTree(result));
            ObjectNode local = node.putObject("node");
            local.put("name", s.config().nodeName);
            local.put("webPort", s.config().web.port);
            local.put("clusterPort", s.config().cluster.port);
            local.put("internalHost", s.config().network.internalHost);
            local.put("publicHost", s.config().network.publicHost);
            local.put("runAsUser", s.config().services.runAsUser);
            local.put("dataDir", s.dataDir().toString());
            ctx.json(node);
        });

        app.put("/api/settings", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SETTINGS_MANAGE);
            JsonNode body = Api.body(ctx);
            Map<String, String> values = new LinkedHashMap<>();
            body.properties().forEach(e -> {
                if (!e.getKey().equals("minecraft.eulaAccepted") && !e.getKey().equals("mail.passwordSet")
                        && !e.getKey().equals("mail.password")) {
                    values.put(e.getKey(), e.getValue().asText());
                }
            });
            if (body.has("mail.password")) {
                String password = body.path("mail.password").asText("");
                if (password.length() > 300 || password.contains("\n") || password.contains("\r"))
                    throw new BadRequestResponse("Ungültiges SMTP-Passwort");
            }
            s.settings().update(values);
            if (body.has("mail.password")) s.settings().set("secret.smtpPassword", body.path("mail.password").asText(""));
            s.services().refreshProxies();
            s.audit().log(access, "settings.update", null, String.join(", ", values.keySet()));
            ctx.json(Api.ok());
        });

        app.get("/api/settings/mail/recipients", ctx -> {
            Api.access(ctx).require(Permission.SETTINGS_MANAGE);
            ctx.json(s.users().listUsers().stream().map(u -> Map.of("id", u.id(), "username", u.username(),
                    "email", u.email(), "disabled", u.disabled())).toList());
        });

        app.post("/api/settings/mail/test", ctx -> {
            Api.access(ctx).require(Permission.SETTINGS_MANAGE);
            try {
                s.mail().test(Api.required(Api.body(ctx), "email"));
            } catch (jakarta.mail.MessagingException e) {
                throw new BadRequestResponse("E-Mail-Versand fehlgeschlagen: " + e.getMessage());
            }
            ctx.json(Api.ok());
        });

        app.post("/api/settings/eula", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SETTINGS_MANAGE);
            boolean accepted = Api.body(ctx).path("accepted").asBoolean();
            s.settings().set("minecraft.eulaAccepted", String.valueOf(accepted));
            s.audit().log(access, accepted ? "eula.accept" : "eula.revoke", null);
            ctx.json(Map.of("accepted", accepted));
        });

        app.post("/api/settings/rotate-secrets", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SETTINGS_MANAGE);
            s.settings().rotateProxySecrets();
            s.audit().log(access, "settings.rotate-secrets", null, "Forwarding-Secret und Guard-Token erneuert");
            ctx.json(Map.of("ok", true, "hint", "Gilt für neu gestartete Services. Starte alle Services neu, damit Proxies und Server dasselbe Secret nutzen."));
        });

        app.get("/api/jobs", ctx -> {
            AccessContext access = Api.access(ctx);
            ctx.json(s.jobs().list().stream()
                    .filter(job -> access.permissions().isAdmin() || job.owner.equals(access.username()))
                    .toList());
        });

        app.get("/api/jobs/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            JobManager.Job job = s.jobs().find(ctx.pathParam("id")).orElseThrow(() -> new NotFoundResponse("Job nicht gefunden"));
            if (!access.permissions().isAdmin() && !job.owner.equals(access.username())) {
                throw new NotFoundResponse("Job nicht gefunden");
            }
            ctx.json(job);
        });
    }
}
