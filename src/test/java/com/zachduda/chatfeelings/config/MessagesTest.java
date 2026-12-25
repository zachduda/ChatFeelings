package com.zachduda.chatfeelings.config;

import com.zachduda.chatfeelings.feeling.BuiltinFeelings;
import com.zachduda.chatfeelings.util.Text;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagesTest {
    @TempDir
    File dir;

    @Test
    void createsFileWithEveryDefault() {
        final Messages messages = Messages.load(dir);
        final YamlConfiguration saved = YamlConfiguration.loadConfiguration(new File(dir, "messages.yml"));
        assertEquals(Messages.VERSION, saved.getInt("Version"));
        for (String key : DefaultMessages.VALUES.keySet()) {
            assertTrue(saved.contains(key), "missing " + key);
            assertEquals(DefaultMessages.VALUES.get(key), messages.get(key));
        }
    }

    @Test
    void keepsCustomizedValuesAndFillsBlanks() throws Exception {
        Files.writeString(new File(dir, "messages.yml").toPath(),
                "Version: 13\nNo-Permission: \"Nope!\"\nIs-Muted:\n", StandardCharsets.UTF_8);
        final Messages messages = Messages.load(dir);
        assertEquals("Nope!", messages.get("No-Permission"));
        assertEquals(DefaultMessages.VALUES.get("Is-Muted"), messages.get("Is-Muted"));
    }

    @Test
    void migratesMisspelledKeysFromOldVersions() throws Exception {
        Files.writeString(new File(dir, "messages.yml").toPath(),
                "Version: 9\nPrefix: \"[CF]\"\nIngoring-On-Player: \"custom on %player%\"\nCommand_Descriptions:\n  Wb: \"old wb\"\n",
                StandardCharsets.UTF_8);
        final Messages messages = Messages.load(dir);
        assertEquals("custom on %player%", messages.get("Ignoring-On-Player"));
        assertEquals("old wb", messages.get("Command_Descriptions.Welcomeback"));
        assertEquals("[CF] &f", messages.get("Prefix"));
        assertNull(messages.getIfSet("Ingoring-On-Player"));
        assertNull(messages.getIfSet("Command_Descriptions.Wb"));
    }

    @Test
    void brokenFileIsNotOverwritten() throws Exception {
        final File file = new File(dir, "messages.yml");
        final String broken = "Version: 13\nPrefix: \"unclosed\n  - [nope\n";
        Files.writeString(file.toPath(), broken, StandardCharsets.UTF_8);
        final Messages messages = Messages.load(dir);
        assertEquals(broken, Files.readString(file.toPath(), StandardCharsets.UTF_8));
        assertEquals(DefaultMessages.VALUES.get("Prefix"), messages.get("Prefix"));
    }

    @Test
    void brokenFileKeepsTheMessagesLoadedBefore() throws Exception {
        final File file = new File(dir, "messages.yml");
        Files.writeString(file.toPath(), "Version: 14\nPrefix: \"[CF]\"\n", StandardCharsets.UTF_8);
        final List<String> problems = new ArrayList<>();
        final Messages before = Messages.load(dir, Messages.defaults(), problems);
        assertEquals(List.of(), problems);

        Files.writeString(file.toPath(), "Version: 14\nPrefix: \"[CF]\" oops\n", StandardCharsets.UTF_8);
        assertEquals("[CF]", Messages.load(dir, before, problems).get("Prefix"));
        assertEquals(List.of("messages.yml has a formatting error near line 2."), problems);
    }

    @Test
    void fillsInPlaceholders() {
        final Messages messages = Messages.defaults();
        assertEquals("&7Muted &fSteve", messages.get("Ignoring-On-Player", "%player%", "Steve")
                .replaceFirst(".*from: ", "&7Muted "));
        assertEquals("", messages.get("Does-Not-Exist", "%player%", "Steve"));
    }

    @Test
    void messagesTurnedOffStayOff() throws Exception {
        Files.writeString(new File(dir, "messages.yml").toPath(), "Version: 14\nIs-Muted: \"\"\n", StandardCharsets.UTF_8);
        assertEquals("", Messages.load(dir).get("Is-Muted"));
    }

    @Test
    void rewordedDefaultsOnlyReplaceUneditedOnes() throws Exception {
        Files.writeString(new File(dir, "messages.yml").toPath(), """
                Version: 13
                Already-Mute-Unmute-Suggestion: "&7&oCould you have meant &#f4fcab&o/cf unmute"
                Command-Help:
                  Descriptions:
                    Ignore: "my own text"
                """, StandardCharsets.UTF_8);
        final Messages messages = Messages.load(dir);
        assertTrue(messages.get("Already-Mute-Unmute-Suggestion").endsWith("?"));
        assertEquals("my own text", messages.get("Command-Help.Descriptions.Ignore"));
    }

    @Test
    void fileSavedInAnotherEncodingStillLoads() throws Exception {
        final File file = new File(dir, "messages.yml");
        final byte[] windows1252 = "Version: 13\nConsole-Name: \"Le Serveur\"\nNo-Permission: \"&cDésolé\"\n"
                .getBytes(java.nio.charset.Charset.forName("windows-1252"));
        Files.write(file.toPath(), windows1252);
        final Messages messages = Messages.load(dir);
        assertEquals("Le Serveur", messages.get("Console-Name"), "the rest of the file isn't thrown away");
        assertEquals("&cD\uFFFDsol\uFFFD", messages.get("No-Permission"));
        assertTrue(java.util.Arrays.equals(windows1252,
                Files.readAllBytes(new File(dir, "messages.yml.not-utf8.bak").toPath())), "the original is kept");
    }

    @Test
    void unknownKeysAreEmptyNotNull() {
        final Messages messages = Messages.defaults();
        assertEquals("", messages.get("Does-Not-Exist"));
        assertFalse(messages.get("Prefix").isEmpty());
    }

    @Test
    void migrationsOnlyRunOnce() throws Exception {
        Files.writeString(new File(dir, "messages.yml").toPath(), "Version: 9\nPrefix: \"[CF]\"\n", StandardCharsets.UTF_8);
        Messages.load(dir);
        assertEquals("[CF] &f", Messages.load(dir).get("Prefix"), "a restart doesn't add to the prefix again");
    }

    /** /feelings looks up Command_Descriptions.<Name>, so each built-in should ship with one. */
    @Test
    void everyBuiltinFeelingHasADescription() {
        for (String name : BuiltinFeelings.NAMES) {
            final String key = "Command_Descriptions." + Text.capitalize(name);
            assertNotNull(DefaultMessages.VALUES.get(key), key);
        }
    }
}
