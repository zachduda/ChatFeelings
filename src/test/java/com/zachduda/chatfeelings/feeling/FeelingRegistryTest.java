package com.zachduda.chatfeelings.feeling;

import org.bukkit.Sound;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeelingRegistryTest {
    private static final Sound SOUND = (Sound) Proxy.newProxyInstance(FeelingRegistryTest.class.getClassLoader(),
            new Class<?>[]{Sound.class}, (proxy, method, args) -> null);

    @TempDir
    File dir;

    /** Knows every sound that doesn't have "nope" in its name. */
    private final SoundResolver sounds = new SoundResolver() {
        @Override
        public Sound resolve(String name) {
            return SoundResolver.isSilent(name) || name.contains("nope") ? null : SOUND;
        }
    };

    private FeelingRegistry registry() {
        return new FeelingRegistry(dir, sounds);
    }

    private File file(String feeling) {
        return new File(dir, "Feelings/" + feeling + ".yml");
    }

    private YamlConfiguration read(String feeling) {
        return YamlConfiguration.loadConfiguration(file(feeling));
    }

    private void write(String feeling, String yaml) throws Exception {
        file(feeling).getParentFile().mkdirs();
        Files.writeString(file(feeling).toPath(), yaml, StandardCharsets.UTF_8);
    }

    private static final String TICKLE = """
            Enable: true
            Msgs:
              Sender: "&7You tickle %player%"
              Target: "&7%player% tickles you"
              Global: "&7%sender% tickles %target%"
            Sounds:
              Sound1:
                Name: None
              Sound2:
                Name: None
            """;

    @Test
    void newFilesGetTheCurrentDefaults() {
        assertEquals(List.of(), registry().reload());
        for (String name : BuiltinFeelings.NAMES) {
            final BuiltinFeelings.Defaults d = BuiltinFeelings.get(name);
            final YamlConfiguration file = read(name);
            assertEquals(FeelingUpgrades.VERSION, file.getInt("Version"), name);
            assertEquals(d.sound1(), file.getString("Sounds.Sound1.Name"), name);
            assertEquals(d.sound2(), file.getString("Sounds.Sound2.Name"), name);
            assertEquals(d.particle(), file.getString("Particle"), name);
        }
    }

    @Test
    void untouchedOldFilesGetTheNewSoundsAndParticles() throws Exception {
        write("kiss", """
                Enable: false
                Msgs:
                  Sender: mine %player%
                Sounds:
                  Sound1:
                    Name: ENTITY.ARROW.HIT_PLAYER
                    Volume: 2.0
                    Pitch: 1.0
                  Sound2:
                    Name: None
                    Volume: 0.0
                    Pitch: 0.0
                Particle: hug
                Violent: false
                """);
        write("bite", "Msgs:\n  Global: \"&#FF8C6B&l%sender% &r&7sank their teeth into &4&l%target%&r&7's skin\"\n");
        registry().reload();
        final YamlConfiguration kiss = read("kiss");
        assertEquals("BLOCK.BUBBLE_COLUMN.BUBBLE_POP", kiss.getString("Sounds.Sound1.Name"));
        assertEquals(1.5, kiss.getDouble("Sounds.Sound2.Pitch"));
        assertEquals("kiss", kiss.getString("Particle"));
        assertEquals("mine %player%", kiss.getString("Msgs.Sender"));
        assertFalse(kiss.getBoolean("Enable"));
        assertTrue(read("bite").getString("Msgs.Global").endsWith("skin."));
    }

    @Test
    void customizedOldFilesKeepTheirs() throws Exception {
        write("slap", """
                Sounds:
                  Sound1:
                    Name: ENTITY_BLAZE_HURT
                    Volume: 2.0
                    Pitch: 1.9
                  Sound2:
                    Name: None
                Particle: cry
                """);
        write("stab", """
                Sounds:
                  Sound1:
                    Name: ENTITY.GENERIC.HURT
                    Volume: 2.0
                    Pitch: 0.7
                  Sound2:
                    Name: ENTITY.PIG.DEATH
                    Volume: 1.0
                    Pitch: 1.0
                Particle: murder
                """);
        registry().reload();
        assertEquals("ENTITY_BLAZE_HURT", read("slap").getString("Sounds.Sound1.Name"));
        assertEquals("None", read("slap").getString("Sounds.Sound2.Name"));
        assertEquals("cry", read("slap").getString("Particle"));
        assertEquals("ENTITY.GENERIC.HURT", read("stab").getString("Sounds.Sound1.Name"));
        assertEquals("ENTITY.PIG.DEATH", read("stab").getString("Sounds.Sound2.Name"));
        assertEquals("stab", read("stab").getString("Particle"));
    }

    @Test
    void switchingBackToAnOldDefaultSticks() throws Exception {
        registry().reload();
        final YamlConfiguration kiss = read("kiss");
        kiss.set("Particle", "hug");
        kiss.save(file("kiss"));
        final FeelingRegistry registry = registry();
        registry.reload();
        assertEquals("hug", registry.get("kiss").particle());
    }

    @Test
    void brokenFilesKeepTheLastWorkingVersion() throws Exception {
        write("tickle", TICKLE);
        write("hug", "Msgs:\n  Sender: \"my hug %player%\"\n");
        final FeelingRegistry registry = registry();
        assertEquals(List.of(), registry.reload());

        write("tickle", TICKLE + "Particle: glitter\n");
        write("hug", "Msgs:\n  Sender: \"my hug %player%\n");
        final List<String> problems = registry.reload();
        assertEquals(2, problems.size(), problems.toString());
        assertTrue(problems.get(0).startsWith("Feelings/hug.yml has a formatting error"), problems.get(0));
        assertTrue(problems.get(1).startsWith("Feelings/tickle.yml: 'Particle' must be"), problems.get(1));
        assertEquals("my hug %player%", registry.get("hug").senderMessage());
        assertNotNull(registry.get("tickle"));

        write("tickle", TICKLE.replace("You tickle", "You really tickle"));
        write("hug", "Msgs:\n  Sender: \"new hug %player%\"\n");
        assertEquals(List.of(), registry.reload());
        assertEquals("new hug %player%", registry.get("hug").senderMessage());
        assertEquals("&7You really tickle %player%", registry.get("tickle").senderMessage());
    }

    @Test
    void brokenFilesOnStartup() throws Exception {
        write("tickle", TICKLE.replace("Enable: true", "Enable: maybe"));
        final String broken = "Msgs:\n  Sender: \"my hug %player%\n";
        write("hug", broken);
        final FeelingRegistry registry = registry();
        assertEquals(2, registry.reload().size());
        assertNull(registry.get("tickle"));
        assertEquals(BuiltinFeelings.get("hug").sender(), registry.get("hug").senderMessage());
        assertEquals(broken, Files.readString(file("hug").toPath(), StandardCharsets.UTF_8), "the file isn't touched");
    }

    @Test
    void unknownSoundsAreReportedButTheFeelingStillWorks() throws Exception {
        write("hug", "Sounds:\n  Sound1:\n    Name: nope\n");
        final FeelingRegistry registry = registry();
        assertEquals(List.of("Feelings/hug.yml: 'Sounds.Sound1.Name' (nope) isn't a sound on this server, so it won't play."),
                registry.reload());
        assertFalse(registry.get("hug").sound1().isPlayable());
    }

    @Test
    void removedCustomFeelingsAreGoneAfterAReload() throws Exception {
        write("tickle", TICKLE);
        final FeelingRegistry registry = registry();
        registry.reload();
        assertEquals(1, registry.custom().size());
        assertTrue(file("tickle").delete());
        registry.reload();
        assertNull(registry.get("tickle"));
    }

    @Test
    void hiddenFilesAreIgnored() throws Exception {
        write("._tickle", "\u0000\u0005\u0016\u0007");
        write(".draft", TICKLE);
        final FeelingRegistry registry = registry();
        assertEquals(List.of(), registry.reload());
        assertTrue(registry.custom().isEmpty());
    }

    @Test
    void customFeelingsAreAlphabeticalIgnoringCase() throws Exception {
        write("Zap", TICKLE);
        write("apple", TICKLE);
        final FeelingRegistry registry = registry();
        registry.reload();
        assertEquals(List.of("apple", "zap"), registry.custom().stream().map(Feeling::name).toList());
    }

    @Test
    void quotedBooleansInBuiltinFilesAreReported() throws Exception {
        write("hug", "Enable: \"false\"\n");
        final List<String> problems = registry().reload();
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.getFirst().contains("'Enable'"), problems.getFirst());
    }
}
