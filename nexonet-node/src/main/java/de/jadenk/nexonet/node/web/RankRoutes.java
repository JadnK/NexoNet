package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.ranks.RankService;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.template.TemplateService;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.NotFoundResponse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/** In-game ranks (LuckPerms) – see {@link RankService}. */
final class RankRoutes {

    /** LuckPerms on Modrinth. */
    private static final String LUCKPERMS_PROJECT = "Vebnzrzj";

    private final HeadServices s;

    RankRoutes(HeadServices s) {
        this.s = s;
    }

    void register(Javalin app) {
        app.get("/api/ranks", ctx -> {
            Api.access(ctx).require(Permission.RANKS_VIEW);
            RankService ranks = s.ranks();
            ObjectNode out = Json.object();
            out.set("groups", Json.toTree(ranks.groups()));
            out.set("users", Json.toTree(ranks.members()));
            out.set("pending", Json.toTree(ranks.pending()));
            out.put("autoAccept", ranks.autoAccept());
            Map<String, String> luckperms = ranks.luckPermsStatus();
            ArrayNode servers = out.putArray("servers");
            for (ServiceInfo info : s.services().list()) {
                if (!info.bridgeConnected) {
                    continue;
                }
                ObjectNode entry = servers.addObject();
                entry.put("name", info.name);
                entry.put("task", info.task);
                entry.put("proxy", info.proxy());
                entry.put("luckperms", luckperms.get(info.name.toLowerCase(Locale.ROOT)));
            }
            ArrayNode tasks = out.putArray("tasks");
            for (ServiceTask task : s.tasks().list()) {
                tasks.addObject().put("name", task.name).put("proxy", task.environment.proxy());
            }
            ctx.json(out);
        });

        app.put("/api/ranks/groups/{name}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.RANKS_MANAGE);
            List<RankService.RankNode> nodes = RankService.readNodes(Api.body(ctx).path("nodes"));
            boolean existed = s.ranks().group(ctx.pathParam("name")).isPresent();
            RankService.Group group = valid(() -> s.ranks().saveGroup(ctx.pathParam("name"), nodes));
            s.audit().log(access, existed ? "ranks.group.update" : "ranks.group.create", group.name(),
                    group.nodes().size() + " Einträge");
            ctx.json(group);
        });

        app.delete("/api/ranks/groups/{name}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.RANKS_MANAGE);
            valid(() -> {
                s.ranks().deleteGroup(ctx.pathParam("name"));
                return null;
            });
            s.audit().log(access, "ranks.group.delete", ctx.pathParam("name"));
            ctx.json(Api.ok());
        });

        app.put("/api/ranks/users/{uuid}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.RANKS_MANAGE);
            JsonNode body = Api.body(ctx);
            List<RankService.RankNode> nodes = RankService.readNodes(body.path("nodes"));
            RankService.Member member = valid(() ->
                    s.ranks().saveMember(ctx.pathParam("uuid"), body.path("name").asText(null), nodes));
            s.audit().log(access, "ranks.user.update", member.name() == null ? member.uuid() : member.name(),
                    member.nodes().stream().filter(n -> n.key().startsWith("group.")).map(n -> n.key().substring(6))
                            .reduce((a, b) -> a + ", " + b).orElse("ohne Rang"));
            ctx.json(member);
        });

        app.delete("/api/ranks/users/{uuid}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.RANKS_MANAGE);
            String label = s.ranks().member(ctx.pathParam("uuid")).map(m -> m.name() == null ? m.uuid() : m.name())
                    .orElse(ctx.pathParam("uuid"));
            valid(() -> {
                s.ranks().deleteMember(ctx.pathParam("uuid"));
                return null;
            });
            s.audit().log(access, "ranks.user.reset", label);
            ctx.json(Api.ok());
        });

        app.get("/api/ranks/permissions", ctx -> {
            Api.access(ctx).require(Permission.RANKS_VIEW);
            java.util.List<String> rules = new java.util.ArrayList<>();
            try {
                for (var rule : de.jadenk.nexonet.node.util.Json.tree(s.settings().get("network.commandRules"))) {
                    rules.add(rule.path("command").asText());
                }
            } catch (RuntimeException ignored) {
                // no rules
            }
            ctx.json(s.ranks().knownPermissions(rules));
        });

        app.get("/api/ranks/lookup", ctx -> {
            Api.access(ctx).require(Permission.RANKS_VIEW);
            String name = Api.query(ctx, "name");
            Map<String, String> player = valid(() -> {
                try {
                    return s.ranks().lookup(name, s.services().list()).orElse(null);
                } catch (IOException e) {
                    throw new IllegalArgumentException("Mojang ist gerade nicht erreichbar: " + e.getMessage());
                }
            });
            if (player == null) {
                throw new NotFoundResponse("Keinen Minecraft-Account mit dem Namen „" + name + "“ gefunden");
            }
            ctx.json(player);
        });

        app.post("/api/ranks/pending/{id}/{action}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.RANKS_MANAGE);
            long id;
            try {
                id = Long.parseLong(ctx.pathParam("id"));
            } catch (NumberFormatException e) {
                throw new BadRequestResponse("Ungültige ID");
            }
            String action = ctx.pathParam("action");
            RankService.Pending pending = valid(() -> switch (action) {
                case "accept" -> s.ranks().accept(id);
                case "reject" -> s.ranks().reject(id);
                default -> throw new IllegalArgumentException("Aktion muss accept oder reject sein");
            });
            s.audit().log(access, "ranks.game." + action, pending.label(), "von " + pending.service());
            ctx.json(Api.ok());
        });

        app.post("/api/ranks/settings", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.RANKS_MANAGE);
            boolean auto = Api.body(ctx).path("autoAccept").asBoolean(false);
            s.settings().set("ranks.acceptGameChanges", String.valueOf(auto));
            s.audit().log(access, "ranks.settings", null, "Änderungen aus dem Spiel " + (auto ? "automatisch" : "mit Freigabe"));
            ctx.json(Map.of("autoAccept", auto));
        });

        app.post("/api/ranks/luckperms/install", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.RANKS_MANAGE);
            access.require(Permission.TEMPLATES_PLUGINS, TemplateService.GLOBAL_SERVER);
            access.require(Permission.TEMPLATES_PLUGINS, TemplateService.GLOBAL_PROXY);
            String proxyPlatform = "BUNGEECORD".equals(s.settings().get("network.proxy")) ? "bungeecord" : "velocity";
            List<ObjectNode> result = new ArrayList<>();
            for (String[] target : new String[][] {
                    {TemplateService.GLOBAL_SERVER, "paper"}, {TemplateService.GLOBAL_PROXY, proxyPlatform}}) {
                String template = target[0];
                String platform = target[1];
                s.templates().createIfMissing(template);
                ObjectNode entry = Json.object().put("template", template).put("platform", platform);
                if (hasLuckPerms(s.templates().fs(template))) {
                    entry.put("skipped", "LuckPerms liegt schon im Template");
                } else {
                    JobManager.Job job = s.jobs().submit("LuckPerms → " + template, access.username(), reporter -> {
                        String file = s.marketplace().install("modrinth", LUCKPERMS_PROJECT, null, platform,
                                (name, data) -> s.templates().fs(template).write("plugins/" + name, data), reporter);
                        s.audit().log(access, "ranks.luckperms.install", template, file);
                    });
                    entry.set("job", Json.toTree(job));
                }
                result.add(entry);
            }
            ctx.status(202).json(result);
        });
    }

    private static boolean hasLuckPerms(SafeFs fs) {
        List<SafeFs.FileEntry> plugins;
        try {
            plugins = fs.list("plugins");
        } catch (IOException e) {
            return false; // no plugins folder yet
        }
        for (SafeFs.FileEntry entry : plugins) {
            String name = entry.name().toLowerCase(Locale.ROOT);
            if (!entry.directory() && name.startsWith("luckperms") && name.endsWith(".jar")) {
                return true;
            }
        }
        return false;
    }

    private static <T> T valid(Supplier<T> action) {
        try {
            return action.get();
        } catch (IllegalArgumentException e) {
            throw new BadRequestResponse(e.getMessage());
        }
    }
}
