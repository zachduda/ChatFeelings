package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;
import com.zachduda.chatfeelings.util.YamlFiles;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public class YamlStorage implements PlayerStorage {
    static final String GLOBAL_FILE = "global.yml";
    static final int FILE_VERSION = 2;

    private final File folder;

    // lcase username -> UUID
    private final Map<String, UUID> nameIndex = new HashMap<>();

    private final Map<String, Long> nameIndexLastOn = new HashMap<>();

    // UUID -> lcaase username
    private final Map<UUID, String> indexedNameOf = new HashMap<>();

    private volatile boolean nameIndexBuilt = false;
    private List<Runnable> indexChangesDuringBuild;
    private final Object nameIndexBuildLock = new Object();

    private final PendingCounts pendingGlobalSent = new PendingCounts();
    private final Set<String> failing = ConcurrentHashMap.newKeySet();

    public YamlStorage(File dataFolder) {
        this.folder = new File(dataFolder, "Data");
    }

    @Override
    public String getName() {
        return "YAML";
    }

    File getFolder() {
        return folder;
    }

    private File playerFile(UUID uuid) {
        return new File(folder, uuid + ".yml");
    }

    private boolean ensureFolder() {
        return folder.exists() || folder.mkdirs();
    }

    private boolean save(FileConfiguration fc, File f) {
        if (!ensureFolder()) {
            Log.warn("Unable to create the Data folder at " + folder.getPath());
            return false;
        }
        try {
            YamlFiles.writeAtomically(fc, f);
            failing.remove(f.getName());
            return true;
        } catch (IOException err) {
            problem("Unable to save ", f, err);
            return false;
        }
    }

    private void problem(String action, File f, IOException err) {
        if (failing.add(f.getName())) {
            Log.warn(action + f.getName(), err);
        } else {
            Log.debug(action + f.getName() + " (again): " + err);
        }
    }

    private YamlConfiguration loadForWrite(File f, boolean freshIfMovedAside) {
        if (!f.exists()) {
            return new YamlConfiguration();
        }
        final YamlConfiguration yml = new YamlConfiguration();
        try {
            yml.load(f);
            return yml;
        } catch (InvalidConfigurationException invalid) {
            Log.warn(f.getName() + " isn't valid YAML: " + invalid.getMessage());
            return quarantine(f) && freshIfMovedAside ? new YamlConfiguration() : null;
        } catch (IOException unreadable) {
            problem("Unable to read ", f, unreadable);
            throw new StorageException("Couldn't read " + f.getName(), unreadable);
        }
    }

    private synchronized <T> T edit(UUID uuid, Function<FileConfiguration, T> change) {
        final File f = playerFile(uuid);
        final FileConfiguration fc = f.exists() ? loadForWrite(f, false) : null;
        if (fc == null) {
            return null;
        }
        final T result = change.apply(fc);
        if (!save(fc, f)) {
            throw new StorageException("Couldn't save " + f.getName(), null);
        }
        return result;
    }

    private boolean quarantine(File f) {
        final File invalidFolder = new File(folder, "invalid");
        if (!invalidFolder.exists() && !invalidFolder.mkdirs()) {
            Log.warn("Unable to create " + invalidFolder.getPath() + " for invalid player files.");
            return false;
        }
        File target = new File(invalidFolder, f.getName());
        if (target.exists()) {
            target = new File(invalidFolder, f.getName() + "." + System.currentTimeMillis());
        }
        if (f.renameTo(target)) {
            Log.warn("Moved unreadable player file " + f.getName() + " to Data/invalid/" + target.getName() + ".");
            return true;
        }
        Log.warn("Unable to move unreadable player file " + f.getName() + " to Data/invalid.");
        return false;
    }

    /** Parses a player file, or returns null if it's missing or lacks the required keys. */
    static PlayerData parse(FileConfiguration fc) {
        final String uuidStr = fc.getString("UUID");
        final String username = fc.getString("Username");
        if (uuidStr == null || username == null || !fc.contains("Last-On")) {
            return null;
        }

        final UUID uuid;
        try {
            uuid = UUID.fromString(uuidStr);
        } catch (IllegalArgumentException badUuid) {
            return null;
        }

        Map<String, Integer> stats = new HashMap<>();
        ConfigurationSection sent = fc.getConfigurationSection("Stats.Sent");
        if (sent != null) {
            for (String key : sent.getKeys(false)) {
                if (!key.equals("Total")) {
                    stats.put(key, sent.getInt(key));
                }
            }
        }

        return new PlayerData(uuid, username, fc.getString("IP"), fc.getLong("Last-On"),
                fc.getBoolean("Allow-Feelings", true), fc.getBoolean("Muted", false),
                new LinkedHashSet<>(fc.getStringList("Ignoring")), stats, fc.getInt("Stats.Sent.Total"));
    }

    private List<File> playerFiles() {
        List<File> out = new ArrayList<>();
        File[] files = folder.listFiles();
        if (files == null) {
            return out;
        }
        for (File f : files) {
            final String name = f.getName();
            // Skip global stats and hidden OS junk such as macOS' .DS_Store and ._ files.
            if (f.isFile() && !name.startsWith(".") && name.toLowerCase(Locale.ROOT).endsWith(".yml")
                    && !name.equalsIgnoreCase(GLOBAL_FILE)) {
                out.add(f);
            }
        }
        return out;
    }

    private void indexName(String username, UUID uuid, long lastOn) {
        final String key = username.toLowerCase(Locale.ROOT);
        final Long existing = nameIndexLastOn.get(key);
        if (existing == null || lastOn >= existing) {
            final UUID previous = nameIndex.put(key, uuid);
            if (previous != null && !previous.equals(uuid)) {
                indexedNameOf.remove(previous);
            }
            nameIndexLastOn.put(key, lastOn);
            indexedNameOf.put(uuid, key);
        }
    }

    private void ensureNameIndex() {
        if (nameIndexBuilt) {
            return;
        }
        synchronized (nameIndexBuildLock) {
            if (nameIndexBuilt) {
                return;
            }
            synchronized (this) {
                indexChangesDuringBuild = new ArrayList<>();
            }
            try {
                final List<PlayerData> scanned = scanPlayers();
                synchronized (this) {
                    scanned.forEach(d -> indexName(d.getUsername(), d.getUuid(), d.getLastOn()));
                    indexChangesDuringBuild.forEach(Runnable::run); // corrects files scanned before they changed
                    nameIndexBuilt = true;
                }
            } finally {
                synchronized (this) {
                    indexChangesDuringBuild = null;
                }
            }
        }
    }

    private void updateIndex(Runnable change) {
        if (nameIndexBuilt) {
            change.run();
        } else if (indexChangesDuringBuild != null) {
            indexChangesDuringBuild.add(change);
        }
    }

    private List<PlayerData> scanPlayers() {
        final List<PlayerData> out = new ArrayList<>();
        for (File f : playerFiles()) {
            final PlayerData data = readForScan(f);
            if (data != null) {
                out.add(data);
            }
        }
        return out;
    }

    PlayerData readForScan(File f) {
        synchronized (this) {
            if (!f.exists()) {
                return null;
            }
            try {
                return parse(read(f));
            } catch (IOException | InvalidConfigurationException err) {
                Log.debug("Skipping " + f.getName() + ": " + err.getMessage());
                return null;
            }
        }
    }

    private static YamlConfiguration read(File f) throws IOException, InvalidConfigurationException {
        final YamlConfiguration yml = new YamlConfiguration();
        yml.load(f);
        return yml;
    }

    private void unindexFile(File f) {
        final String name = f.getName();
        try {
            unindex(UUID.fromString(name.substring(0, name.length() - 4)));
        } catch (IllegalArgumentException notAPlayerFile) {
            // not named after a UUID, so it was never indexed
        }
    }

    private void unindex(UUID uuid) {
        final String key = indexedNameOf.remove(uuid);
        if (key != null && uuid.equals(nameIndex.get(key))) {
            nameIndex.remove(key);
            nameIndexLastOn.remove(key);
        }
    }

    @Override
    public synchronized PlayerData load(UUID uuid) {
        final File f = playerFile(uuid);
        if (!f.exists()) {
            return null;
        }
        try {
            return parse(read(f));
        } catch (InvalidConfigurationException invalid) {
            Log.debug(f.getName() + " isn't valid YAML: " + invalid.getMessage());
            return null;
        } catch (IOException unreadable) {
            throw new StorageException("Couldn't read " + f.getName(), unreadable);
        }
    }

    @Override
    public UUID findUUIDByName(String username) {
        ensureNameIndex();
        synchronized (this) {
            return nameIndex.get(username.toLowerCase(Locale.ROOT));
        }
    }

    @Override
    public synchronized boolean recordLogin(UUID uuid, String username, String ip, long lastOn) {
        File f = playerFile(uuid);
        final FileConfiguration fc;
        try {
            fc = loadForWrite(f, true);
        } catch (StorageException unreadable) {
            return false;
        }
        if (fc == null) {
            return false;
        }

        // Only set defaults for brand-new (or pre-mute-system) files, never reset an existing player's choices.
        if (!fc.contains("UUID")) {
            fc.set("UUID", uuid.toString());
        }
        if (!fc.contains("Allow-Feelings")) {
            fc.set("Allow-Feelings", true);
        }
        if (!fc.contains("Muted")) {
            fc.set("Muted", false);
        }
        fc.set("Version", FILE_VERSION);
        fc.set("IP", ip);
        fc.set("Username", username);
        fc.set("Last-On", lastOn);
        final boolean saved = save(fc, f);

        updateIndex(() -> {
            unindex(uuid);
            indexName(username, uuid, lastOn);
        });
        return saved;
    }

    @Override
    public boolean setMuted(UUID uuid, boolean muted) {
        return edit(uuid, fc -> {
            fc.set("Muted", muted);
            return true;
        }) != null;
    }

    @Override
    public Boolean toggleAllowFeelings(UUID uuid) {
        return edit(uuid, fc -> {
            final boolean allow = !fc.getBoolean("Allow-Feelings", true);
            fc.set("Allow-Feelings", allow);
            return allow;
        });
    }

    @Override
    public Boolean toggleIgnoring(UUID owner, UUID target) {
        return edit(owner, fc -> {
            final List<String> ignoring = new ArrayList<>(fc.getStringList("Ignoring"));
            final boolean nowIgnoring = !ignoring.remove(target.toString());
            if (nowIgnoring) {
                ignoring.add(target.toString());
            }
            fc.set("Ignoring", ignoring);
            return nowIgnoring;
        });
    }

    @Override
    public void incrementSent(UUID uuid, String capitalizedFeeling) {
        final String path = "Stats.Sent." + capitalizedFeeling;
        try {
            edit(uuid, fc -> {
                fc.set(path, fc.getInt(path) + 1);
                fc.set("Stats.Sent.Total", fc.getInt("Stats.Sent.Total") + 1);
                return true;
            });
        } catch (StorageException notSaved) {
            Log.debug("Didn't count a feeling sent by " + uuid + ": " + notSaved.getMessage());
        }
    }

    @Override
    public void incrementGlobalSent(String capitalizedFeeling) {
        pendingGlobalSent.add(capitalizedFeeling);
    }

    @Override
    public synchronized Map<String, Integer> getGlobalSent() {
        final Map<String, Integer> out = readGlobalSent(new File(folder, GLOBAL_FILE));
        pendingGlobalSent.addTo(out);
        return out;
    }

    @Override
    public synchronized void flush() {
        if (pendingGlobalSent.isEmpty()) {
            return;
        }
        final Map<String, Integer> batch = pendingGlobalSent.drain();
        if (!addGlobalSent(batch)) {
            pendingGlobalSent.restore(batch);
        }
    }

    private boolean addGlobalSent(Map<String, Integer> batch) {
        final File f = new File(folder, GLOBAL_FILE);
        final FileConfiguration fc;
        try {
            fc = loadForWrite(f, true);
        } catch (StorageException unreadable) {
            return false;
        }
        if (fc == null) {
            return false;
        }
        for (Map.Entry<String, Integer> e : batch.entrySet()) {
            final String path = "Feelings.Sent." + e.getKey();
            fc.set(path, fc.getInt(path) + e.getValue());
        }
        return save(fc, f);
    }

    @Override
    public void close() {
        flush();
    }

    static Map<String, Integer> readGlobalSent(File f) {
        Map<String, Integer> out = new HashMap<>();
        if (!f.exists()) {
            return out;
        }
        ConfigurationSection sent = YamlConfiguration.loadConfiguration(f).getConfigurationSection("Feelings.Sent");
        if (sent != null) {
            for (String key : sent.getKeys(false)) {
                out.put(key, sent.getInt(key));
            }
        }
        return out;
    }

    @Override
    public List<PlayerData> loadAll() {
        return scanPlayers();
    }

    @Override
    public synchronized void delete(UUID uuid) {
        File f = playerFile(uuid);
        if (f.exists() && !f.delete()) {
            Log.debug("Unable to delete player file: " + f.getName());
        }
        updateIndex(() -> unindex(uuid));
    }

    @Override
    public synchronized boolean deleteIfUnchanged(UUID uuid, long expectedLastOn) {
        final PlayerData current;
        try {
            current = load(uuid);
        } catch (StorageException unreadable) {
            return false;
        }
        if (current == null || current.getLastOn() != expectedLastOn) {
            return false;
        }
        delete(uuid);
        return true;
    }

    @Override
    public int cleanupInvalid() {
        int moved = 0;
        for (File f : playerFiles()) {
            synchronized (this) {
                if (!f.exists()) {
                    continue;
                }
                boolean invalid;
                try {
                    invalid = parse(read(f)) == null;
                } catch (InvalidConfigurationException err) {
                    invalid = true;
                } catch (IOException unreadable) {
                    Log.debug("Couldn't read " + f.getName() + ", leaving it in place: " + unreadable.getMessage());
                    continue;
                }
                if (invalid && quarantine(f)) {
                    moved++;
                    updateIndex(() -> unindexFile(f));
                }
            }
        }
        if (moved > 0) {
            Log.info("Moved " + moved + " unreadable player file(s) to Data/invalid.");
        }
        return moved;
    }
}
