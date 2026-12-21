package com.zachduda.chatfeelings.storage;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * YAML storage used while MySQL is configured but unreachable. Every change is also written to an
 * {@link OutageJournal}, which is copied into MySQL on the next startup that reaches it.
 */
final class JournalingStorage implements PlayerStorage {
    private final YamlStorage yaml;
    private final OutageJournal journal;

    JournalingStorage(YamlStorage yaml, OutageJournal journal) {
        this.yaml = yaml;
        this.journal = journal;
    }

    YamlStorage delegate() {
        return yaml;
    }

    @Override
    public String getName() {
        return yaml.getName();
    }

    @Override
    public PlayerData load(UUID uuid) {
        return yaml.load(uuid);
    }

    @Override
    public UUID findUUIDByName(String username) {
        return yaml.findUUIDByName(username);
    }

    @Override
    public void recordLogin(UUID uuid, String username, String ip, long lastOn) {
        yaml.recordLogin(uuid, username, ip, lastOn);
        journal.append(OutageJournal.LOGIN, uuid.toString(), username, ip, Long.toString(lastOn));
    }

    @Override
    public boolean setMuted(UUID uuid, boolean muted) {
        final boolean saved = yaml.setMuted(uuid, muted);
        if (saved) {
            journal.append(OutageJournal.MUTE, uuid.toString(), Boolean.toString(muted));
        }
        return saved;
    }

    @Override
    public Boolean toggleAllowFeelings(UUID uuid) {
        final Boolean allow = yaml.toggleAllowFeelings(uuid);
        if (allow != null) {
            journal.append(OutageJournal.ALLOW, uuid.toString(), allow.toString());
        }
        return allow;
    }

    @Override
    public Boolean toggleIgnoring(UUID owner, UUID target) {
        final Boolean ignoring = yaml.toggleIgnoring(owner, target);
        if (ignoring != null) {
            journal.append(OutageJournal.IGNORE, owner.toString(), target.toString(), ignoring.toString());
        }
        return ignoring;
    }

    @Override
    public void incrementSent(UUID uuid, String capitalizedFeeling) {
        yaml.incrementSent(uuid, capitalizedFeeling);
        journal.append(OutageJournal.SENT, uuid.toString(), capitalizedFeeling);
    }

    @Override
    public void incrementGlobalSent(String capitalizedFeeling) {
        yaml.incrementGlobalSent(capitalizedFeeling);
        journal.append(OutageJournal.GLOBAL, capitalizedFeeling);
    }

    @Override
    public Map<String, Integer> getGlobalSent() {
        return yaml.getGlobalSent();
    }

    @Override
    public List<PlayerData> loadAll() {
        return yaml.loadAll();
    }

    @Override
    public List<PlayerData> listAll() {
        return yaml.listAll();
    }

    @Override
    public void delete(UUID uuid) {
        yaml.delete(uuid);
    }

    @Override
    public boolean deleteIfUnchanged(UUID uuid, long expectedLastOn) {
        return yaml.deleteIfUnchanged(uuid, expectedLastOn);
    }

    @Override
    public int cleanupInvalid() {
        return yaml.cleanupInvalid();
    }

    @Override
    public void flush() {
        yaml.flush();
    }

    @Override
    public void close() {
        yaml.close();
    }
}
