package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.software.SoftwareRepository;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Where a node gets server jars, templates and the bridge plugin from. */
public interface ServiceResources {

    SoftwareRepository.Resolved software(ServiceSpec spec, JobManager.Reporter reporter) throws IOException;

    /**
     * Copies a template into a service directory. With {@code keepExisting} (static servers after
     * their first start) files the server already has stay untouched – except plugin jars directly in plugins/.
     */
    void copyTemplate(String template, Path target, boolean keepExisting) throws IOException;

    /** The bridge plugin jar shipped inside the NexoNet jar. */
    default Path bridgeJar(Path cacheDir) throws IOException {
        Path target = cacheDir.resolve("nexonet-bridge.jar");
        try (InputStream in = ServiceResources.class.getResourceAsStream("/bridge/nexonet-bridge.jar")) {
            if (in == null) {
                throw new IOException("Bridge-Plugin fehlt im NexoNet-Jar (Build ohne :nexonet-bridge?)");
            }
            Files.createDirectories(cacheDir);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }
}
