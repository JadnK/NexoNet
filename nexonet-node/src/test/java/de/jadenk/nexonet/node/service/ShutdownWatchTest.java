package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.task.Environment;
import org.junit.jupiter.api.Test;

import static de.jadenk.nexonet.node.service.ShutdownWatch.Signal.CRASH;
import static de.jadenk.nexonet.node.service.ShutdownWatch.Signal.NONE;
import static de.jadenk.nexonet.node.service.ShutdownWatch.Signal.STOPPING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShutdownWatchTest {

    @Test
    void recognisesStopCommands() {
        assertTrue(ShutdownWatch.isStopCommand(Environment.PAPER, "stop"));
        assertTrue(ShutdownWatch.isStopCommand(Environment.PAPER, "/STOP"));
        assertTrue(ShutdownWatch.isStopCommand(Environment.PAPER, "minecraft:stop"));
        assertTrue(ShutdownWatch.isStopCommand(Environment.PAPER, "restart"));
        assertFalse(ShutdownWatch.isStopCommand(Environment.PAPER, "stopsound @a"));
        assertFalse(ShutdownWatch.isStopCommand(Environment.PAPER, "say stop"));
        assertTrue(ShutdownWatch.isStopCommand(Environment.VELOCITY, "shutdown"));
        assertTrue(ShutdownWatch.isStopCommand(Environment.VELOCITY, "velocity:end"));
        assertTrue(ShutdownWatch.isStopCommand(Environment.BUNGEECORD, "end"));
        assertFalse(ShutdownWatch.isStopCommand(Environment.BUNGEECORD, "stop"));
    }

    @Test
    void readsShutdownAndCrashLines() {
        assertEquals(STOPPING, ShutdownWatch.line(Environment.PAPER, "[17:14:03 INFO]: Stopping server"));
        assertEquals(STOPPING, ShutdownWatch.line(Environment.PURPUR,
                "[17:14:03 INFO]: Startup script './start.sh' does not exist! Stopping server."));
        assertEquals(STOPPING, ShutdownWatch.line(Environment.VELOCITY, "[17:14:03 INFO]: Shutting down the proxy..."));
        assertEquals(STOPPING, ShutdownWatch.line(Environment.BUNGEECORD, "17:14:03 [INFO] Closing listener [id: 0x1]"));
        assertEquals(CRASH, ShutdownWatch.line(Environment.PAPER,
                "[17:14:03 ERROR]: The server has stopped responding! This is (probably) not a Paper bug."));
        assertEquals(CRASH, ShutdownWatch.line(Environment.PAPER, "java.lang.OutOfMemoryError: Java heap space"));
        assertEquals(NONE, ShutdownWatch.line(Environment.PAPER, "[17:14:03 INFO]: Jaden: stopping server soon"));
        assertEquals(NONE, ShutdownWatch.line(Environment.VELOCITY, "[17:14:03 INFO]: Stopping server"));
    }
}
