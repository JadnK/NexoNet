package de.jadenk.nexonet.node;

import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.auth.SessionService;
import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.cluster.ClusterServer;
import de.jadenk.nexonet.node.cluster.NodeManager;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.marketplace.MarketplaceService;
import de.jadenk.nexonet.node.scheduler.AutoScaler;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.software.JavaRuntimes;
import de.jadenk.nexonet.node.software.SoftwareRepository;
import de.jadenk.nexonet.node.task.TaskService;
import de.jadenk.nexonet.node.template.TemplateService;

import java.nio.file.Path;

/** Everything the head node's web panel works with, wired up once in {@link NexoNet}. */
public record HeadServices(
        Path dataDir,
        NodeConfig config,
        Path configFile,
        Database db,
        EventBus events,
        SettingsService settings,
        UserService users,
        SessionService sessions,
        AuditLog audit,
        TaskService tasks,
        TemplateService templates,
        SoftwareRepository software,
        JavaRuntimes java,
        JobManager jobs,
        NodeManager nodes,
        ServiceManager services,
        MarketplaceService marketplace,
        ClusterServer cluster,
        AutoScaler autoScaler,
        de.jadenk.nexonet.node.update.Updater updater,
        de.jadenk.nexonet.node.ranks.RankService ranks,
        de.jadenk.nexonet.node.ranks.PlayerHistory playerHistory,
        de.jadenk.nexonet.node.notify.Notifier notifier,
        de.jadenk.nexonet.node.notify.MailService mail,
        de.jadenk.nexonet.node.moderation.PunishmentService punishments,
        de.jadenk.nexonet.node.netdb.NetworkDatabase netdb,
        SetupState setup,
        long startedAt) {

    /** One-time token that protects the first-run setup page until an admin account exists. */
    public static final class SetupState {
        private volatile String token;

        public SetupState(String token) {
            this.token = token;
        }

        public String token() {
            return token;
        }

        public void set(String token) {
            this.token = token;
        }

        public void clear() {
            token = null;
        }
    }
}
