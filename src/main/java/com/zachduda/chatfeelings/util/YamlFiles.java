package com.zachduda.chatfeelings.util;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class YamlFiles {
    private static final Pattern LINE = Pattern.compile("\\bline (\\d+), column");

    private YamlFiles() {
    }

    public record Loaded(YamlConfiguration config, String problem, boolean existed) {
        public boolean ok() {
            return problem == null;
        }
    }

    public static Loaded load(File file) {
        if (!file.exists()) {
            return new Loaded(new YamlConfiguration(), null, false);
        }
        YamlConfiguration yml = new YamlConfiguration();
        try {
            yml.loadFromString(decode(file, Files.readAllBytes(file.toPath())));
            return new Loaded(yml, null, true);
        } catch (InvalidConfigurationException err) {
            Log.warn("Couldn't read " + file.getName() + ": " + err.getMessage());
            return new Loaded(new YamlConfiguration(), "has a formatting error" + nearLine(err.getMessage()), true);
        } catch (IOException err) {
            Log.warn("Couldn't read " + file.getName() + ": " + err);
            return new Loaded(new YamlConfiguration(), "can't be opened", true);
        }
    }

    private static String nearLine(String parserMessage) {
        final String message = parserMessage == null ? "" : parserMessage;
        final boolean ranOut = message.contains("end of stream") || message.contains("stream end");
        final Matcher matcher = LINE.matcher(message);
        String line = null;
        while (matcher.find() && (line == null || !ranOut)) {
            line = matcher.group(1);
        }
        return line == null ? "" : " near line " + line;
    }

    private static String decode(File file, byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException notUtf8) {
            final File copy = new File(file.getParentFile(), file.getName() + ".not-utf8.bak");
            try {
                Files.copy(file.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException err) {
                Log.debug("Couldn't back up " + file.getName() + ": " + err);
            }
            Log.warn(file.getName() + " isn't saved as UTF-8, so some characters (like accents) were replaced with '?'. "
                    + "Re-save it as UTF-8 to fix them. A copy of the original is at " + copy.getName());
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    // Sets a file header, falling back to the pre-1.18.1 API on older servers.
    @SuppressWarnings("deprecation")
    public static void setHeader(FileConfiguration config, List<String> lines) {
        try {
            config.options().setHeader(lines);
        } catch (NoSuchMethodError oldServer) {
            config.options().header(String.join("\n", lines));
        }
    }

    public static boolean save(FileConfiguration yml, File file) {
        final File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            Log.warn("Unable to create the folder " + parent.getPath());
            return false;
        }
        try {
            writeAtomically(yml, file);
            return true;
        } catch (IOException err) {
            Log.warn("Failed to save " + file.getName(), err);
            return false;
        }
    }

    public static boolean saveIfChanged(FileConfiguration yml, File file) {
        try {
            if (file.exists() && Files.readString(file.toPath(), StandardCharsets.UTF_8).equals(yml.saveToString())) {
                return true;
            }
        } catch (IOException unreadable) {
            Log.debug("Couldn't compare " + file.getName() + " before saving it: " + unreadable);
        }
        return save(yml, file);
    }

    private static void keepPermissions(Path from, Path to) {
        if (!Files.exists(from)) {
            return;
        }
        try {
            Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from));
        } catch (UnsupportedOperationException | IOException err) {
            Log.debug("Couldn't copy the permissions of " + from.getFileName() + ": " + err);
        }
    }

    // Writes to tmp spot first to prevent problems if there's a crash or the process gets cutoff for some reason.
    public static void writeAtomically(FileConfiguration yml, File file) throws IOException {
        final Path target = Files.isSymbolicLink(file.toPath()) ? file.toPath().toRealPath() : file.toPath();
        final Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Files.writeString(temp, yml.saveToString(), StandardCharsets.UTF_8);
            keepPermissions(target, temp);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notSupported) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
