package de.jadenk.nexonet.node.web;

import io.javalin.http.BadRequestResponse;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FileRoutesTest {

    @Test
    void folderUploadPathsKeepTheirStructure() {
        assertEquals("LuckPerms/config.yml", FileRoutes.cleanRelative("LuckPerms/config.yml"));
        assertEquals("LuckPerms/lang/de.yml", FileRoutes.cleanRelative("LuckPerms\\lang\\de.yml"));
        assertEquals("a/b.txt", FileRoutes.cleanRelative("/a//b.txt"));
    }

    @Test
    void folderUploadPathsCannotLeaveTheTarget() {
        assertThrows(BadRequestResponse.class, () -> FileRoutes.cleanRelative("../config.json"));
        assertThrows(BadRequestResponse.class, () -> FileRoutes.cleanRelative("LuckPerms/../../x"));
        assertThrows(BadRequestResponse.class, () -> FileRoutes.cleanRelative("C:/Windows/x"));
        assertThrows(BadRequestResponse.class, () -> FileRoutes.cleanRelative("///"));
    }
}
