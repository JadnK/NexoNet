package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.task.Environment;

import java.util.Locale;
import java.util.Set;

/**
 * Tells a server that was shut down on purpose (/stop in the game or the console) from one that crashed, by its
 * console: a clean shutdown always prints the software's stop line before the process ends.
 */
final class ShutdownWatch {

    enum Signal { NONE, STOPPING, CRASH }

    private static final Set<String> GAME_STOP = Set.of("stop", "restart");
    private static final Set<String> VELOCITY_STOP = Set.of("shutdown", "end", "stop");
    private static final Set<String> BUNGEE_STOP = Set.of("end");

    private ShutdownWatch() {
    }

    /** Is {@code command} (typed into the panel console) one that shuts this server down? */
    static boolean isStopCommand(Environment environment, String command) {
        String word = command.trim().toLowerCase(Locale.ROOT);
        int space = word.indexOf(' ');
        if (space >= 0) {
            word = word.substring(0, space);
        }
        if (word.startsWith("/")) {
            word = word.substring(1);
        }
        int colon = word.indexOf(':');
        if (colon >= 0) {
            word = word.substring(colon + 1); // minecraft:stop, velocity:shutdown, bungeecord:end
        }
        return switch (environment) {
            case VELOCITY -> VELOCITY_STOP.contains(word);
            case BUNGEECORD -> BUNGEE_STOP.contains(word);
            default -> GAME_STOP.contains(word);
        };
    }

    /** What a console line says about how the server is going down. */
    static Signal line(Environment environment, String line) {
        if (line.contains("The server has stopped responding") || line.contains("java.lang.OutOfMemoryError")
                || line.contains("Encountered an unexpected exception") || line.contains("A crash report has been saved")
                || line.contains("Failed to start the minecraft server")) {
            return Signal.CRASH;
        }
        boolean stopping = switch (environment) {
            case VELOCITY -> line.contains("Shutting down the proxy");
            case BUNGEECORD -> line.contains("Closing listener") || line.contains("Thank you and goodbye");
            default -> line.contains("Stopping server") || line.contains("Stopping the server");
        };
        return stopping ? Signal.STOPPING : Signal.NONE;
    }
}
