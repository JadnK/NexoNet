package de.jadenk.nexonet.node.cli;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.service.LocalService;
import de.jadenk.nexonet.node.service.LocalServiceHost;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.util.Ids;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/**
 * A handful of emergency commands on the node's console. Everything else happens in the web
 * panel – this is only for when you are locked out or want a quick status.
 */
public final class ConsoleCommands {

    private final HeadServices head;
    private final LocalServiceHost host;

    public ConsoleCommands(HeadServices head, LocalServiceHost host) {
        this.head = head;
        this.host = host;
    }

    public void start() {
        Thread thread = new Thread(this::loop, "nexonet-console");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    try {
                        handle(trimmed.split("\\s+"));
                    } catch (RuntimeException e) {
                        System.out.println("Fehler: " + e.getMessage());
                    }
                }
            }
        } catch (IOException ignored) {
            // no console (e.g. systemd)
        }
    }

    private void handle(String[] args) {
        switch (args[0].toLowerCase()) {
            case "help", "?" -> System.out.println("""
                    Befehle:
                      status                       Übersicht
                      stop | shutdown              Node beenden (stoppt alle Services)
                      reset-password <benutzer>    Neues Zufallspasswort setzen (nur Head)
                      reset-2fa <benutzer>         Zwei-Faktor-Anmeldung entfernen (nur Head)
                      enable-user <benutzer>       Deaktiviertes Konto wieder aktivieren (nur Head)
                      setup-code                   Setup-Code erneut anzeigen (nur vor der Einrichtung)
                      version                      Version anzeigen""");
            case "stop", "shutdown", "end", "exit" -> {
                System.out.println("Fahre herunter …");
                System.exit(0);
            }
            case "version" -> System.out.println("NexoNet " + Version.get());
            case "status" -> status();
            case "reset-password" -> {
                UserService.User user = user(args);
                String password = Ids.token(12);
                head.users().setPassword(user.id(), password);
                head.sessions().revokeAll(user.id());
                head.audit().system("console.reset-password", user.username(), null);
                System.out.println("Neues Passwort für " + user.username() + ": " + password);
            }
            case "reset-2fa" -> {
                UserService.User user = user(args);
                head.users().setTotp(user.id(), null, false);
                head.audit().system("console.reset-2fa", user.username(), null);
                System.out.println("2FA für " + user.username() + " entfernt.");
            }
            case "enable-user" -> {
                UserService.User user = user(args);
                head.users().setDisabled(user.id(), false);
                head.audit().system("console.enable-user", user.username(), null);
                System.out.println(user.username() + " ist wieder aktiv.");
            }
            case "setup-code" -> {
                requireHead();
                String token = head.setup().token();
                System.out.println(token == null ? "Die Einrichtung ist bereits abgeschlossen." : "Setup-Code: " + token);
            }
            default -> System.out.println("Unbekannter Befehl. 'help' zeigt alle Befehle – alles andere im Web-Panel.");
        }
    }

    private void requireHead() {
        if (head == null) {
            throw new IllegalStateException("Nur auf der Head-Node verfügbar");
        }
    }

    private UserService.User user(String[] args) {
        requireHead();
        if (args.length < 2) {
            throw new IllegalArgumentException("Benutzername fehlt");
        }
        Optional<UserService.User> user = head.users().findUser(args[1]);
        return user.orElseThrow(() -> new IllegalArgumentException("Benutzer nicht gefunden: " + args[1]));
    }

    private void status() {
        if (head != null) {
            List<ServiceInfo> services = head.services().list();
            System.out.printf("Netzwerk '%s' – %d Services, %d Spieler online%n", head.settings().get("network.name"),
                    services.size(), head.services().onlinePlayers());
            for (ServiceInfo info : services) {
                System.out.printf("  %-24s %-10s %-10s %s:%d  %d Spieler%n", info.name, info.state, info.node,
                        info.host, info.port, info.onlinePlayers);
            }
        } else if (host != null) {
            System.out.printf("Worker – %d Services, %d MB reserviert%n", host.all().size(), host.reservedMemoryMb());
            for (LocalService service : host.all()) {
                System.out.printf("  %-24s %-10s Port %d%n", service.name(), service.state(), service.port());
            }
        }
    }
}
