package com.zachduda.chatfeelings.storage;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface PlayerStorage {

    // YAML or MySQL
    String getName();

    PlayerData load(UUID uuid);
    UUID findUUIDByName(String username);

    boolean recordLogin(UUID uuid, String username, String ip, long lastOn);
    boolean setMuted(UUID uuid, boolean muted);

   // "Allow-Feelings"
    Boolean toggleAllowFeelings(UUID uuid);
    Boolean toggleIgnoring(UUID owner, UUID target);

    void incrementSent(UUID uuid, String capitalizedFeeling);
    void incrementGlobalSent(String capitalizedFeeling);

    Map<String, Integer> getGlobalSent();

    // sllloowwwwww sometimes
    List<PlayerData> loadAll();

    default List<PlayerData> listAll() {
        return loadAll();
    }

    void delete(UUID uuid);

    default boolean deleteIfUnchanged(UUID uuid, long expectedLastOn) {
        final PlayerData current = load(uuid);
        if (current == null || current.getLastOn() != expectedLastOn) {
            return false;
        }
        delete(uuid);
        return true;
    }

    default int cleanupInvalid() {
        return 0;
    }

    default void flush() {
    }

    default void close() {
    }
}
