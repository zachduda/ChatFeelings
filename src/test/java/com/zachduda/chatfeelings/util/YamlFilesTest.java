package com.zachduda.chatfeelings.util;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class YamlFilesTest {
    @TempDir
    File dir;

    @Test
    void savesReplaceTheFileAndLeaveNothingBehind() throws Exception {
        final File file = new File(dir, "Data/player.yml");
        final YamlConfiguration yml = new YamlConfiguration();
        yml.set("Username", "Älice");
        assertTrue(YamlFiles.save(yml, file), "creates the missing folder too");
        yml.set("Username", "Bob");
        assertTrue(YamlFiles.save(yml, file));

        assertEquals("Bob", YamlFiles.load(file).config().getString("Username"));
        assertArrayEquals(new String[]{"player.yml"}, file.getParentFile().list(), "no temporary file is left");
    }

    @Test
    void aWriteThatFailsKeepsThePreviousFile() throws Exception {
        final File file = new File(dir, "player.yml");
        Files.writeString(file.toPath(), "Username: Alice\n", StandardCharsets.UTF_8);
        // A folder where the new data would be written makes the write fail, like a full disk would. Bukkit's
        // save() would have emptied player.yml by this point.
        assertTrue(new File(dir, "player.yml.tmp").mkdir());
        final YamlConfiguration yml = new YamlConfiguration();
        yml.set("Username", "Bob");

        assertThrows(IOException.class, () -> YamlFiles.writeAtomically(yml, file));
        assertEquals("Username: Alice\n", Files.readString(file.toPath(), StandardCharsets.UTF_8));
    }

    @Test
    void aBrokenFileSaysWhichLineToLookAt() throws Exception {
        final File file = new File(dir, "messages.yml");
        Files.writeString(file.toPath(), "Version: 14\nPrefix: \"[CF]\"\nReload: \"&a\"done\"\n", StandardCharsets.UTF_8);
        final YamlFiles.Loaded loaded = YamlFiles.load(file);
        assertFalse(loaded.ok());
        assertEquals("has a formatting error near line 3", loaded.problem());

        Files.writeString(file.toPath(), "Version: 14\nPrefix: \"[CF]\nReload: done\nList: 3\n", StandardCharsets.UTF_8);
        assertEquals("has a formatting error near line 2", YamlFiles.load(file).problem(), "where the quote was opened");
    }

    @Test
    void savingTheSameContentLeavesTheFileAlone() throws Exception {
        final File file = new File(dir, "config.yml");
        final YamlConfiguration yml = new YamlConfiguration();
        yml.set("Debug", true);
        assertTrue(YamlFiles.saveIfChanged(yml, file));
        assertTrue(file.setLastModified(1_000_000L));
        assertTrue(YamlFiles.saveIfChanged(yml, file));
        assertEquals(1_000_000L, file.lastModified());

        yml.set("Debug", false);
        assertTrue(YamlFiles.saveIfChanged(yml, file));
        assertFalse(YamlFiles.load(file).config().getBoolean("Debug", true));
    }

    @Test
    void aSymlinkedFileIsWrittenThroughTheLink() throws Exception {
        final File shared = new File(dir, "shared-config.yml");
        Files.writeString(shared.toPath(), "Debug: false\n", StandardCharsets.UTF_8);
        final File link = new File(dir, "config.yml");
        Files.createSymbolicLink(link.toPath(), shared.toPath());
        final YamlConfiguration yml = new YamlConfiguration();
        yml.set("Debug", true);

        assertTrue(YamlFiles.save(yml, link));
        assertTrue(Files.isSymbolicLink(link.toPath()), "the link is kept");
        assertTrue(YamlFiles.load(shared).config().getBoolean("Debug"), "the shared file got the change");
    }

    @Test
    void savesKeepTheFilesPermissions() throws Exception {
        final File file = new File(dir, "config.yml");
        Files.writeString(file.toPath(), "Password: old\n", StandardCharsets.UTF_8);
        assumeTrue(file.toPath().getFileSystem().supportedFileAttributeViews().contains("posix"));
        final Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString("rw-------");
        Files.setPosixFilePermissions(file.toPath(), ownerOnly);
        final YamlConfiguration yml = new YamlConfiguration();
        yml.set("Password", "new");
        assertTrue(YamlFiles.save(yml, file));
        assertEquals(ownerOnly, Files.getPosixFilePermissions(file.toPath()));
    }
}
