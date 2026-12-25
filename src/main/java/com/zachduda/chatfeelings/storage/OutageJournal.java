package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Changes made while MySQL was configured but unreachable, so they can be copied into MySQL once it's back.
 * One tab-separated entry per line in Data/mysql-outage.log.
 */
final class OutageJournal {
    static final String FILE = "mysql-outage.log";

    static final String LOGIN = "login";
    static final String MUTE = "mute";
    static final String ALLOW = "allow";
    static final String IGNORE = "ignore";
    static final String SENT = "sent";
    static final String GLOBAL = "global";

    private final File file;

    OutageJournal(File dataFolder) {
        this.file = new File(new File(dataFolder, "Data"), FILE);
    }

    File file() {
        return file;
    }

    boolean exists() {
        return file.isFile();
    }

    synchronized void append(String... fields) {
        for (String field : fields) {
            if (field != null && (field.indexOf('\t') >= 0 || field.indexOf('\n') >= 0)) {
                Log.debug("Not journaling an entry with a tab or newline in it: " + String.join(",", fields));
                return;
            }
        }
        final StringBuilder line = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) {
                line.append('\t');
            }
            line.append(fields[i] == null ? "" : fields[i]);
        }
        line.append('\n');
        try {
            final File parent = file.getParentFile();
            if (!parent.exists() && !parent.mkdirs()) {
                throw new IOException("couldn't create " + parent.getPath());
            }
            Files.writeString(file.toPath(), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException err) {
            Log.warn("Couldn't record a change in Data/" + FILE + ", so it won't be copied to MySQL later: " + err.getMessage());
        }
    }

    /**
     * What the journal adds up to: each player's last login and settings, and how many feelings were sent. Sorted, so
     * servers that copy into the same database at once rarely get in each other's way.
     */
    static final class Changes {
        record Login(String username, String ip, long lastOn) {
        }

        final Map<String, Login> logins = new TreeMap<>();
        final Map<String, Boolean> muted = new TreeMap<>();
        final Map<String, Boolean> allowing = new TreeMap<>();
        final Map<String, Map<String, Boolean>> ignoring = new TreeMap<>();
        final Map<String, Map<String, Integer>> sent = new TreeMap<>();
        final Map<String, Integer> global = new TreeMap<>();
        private int entries = 0;

        int entries() {
            return entries;
        }

        private void add(String[] e) {
            switch (e[0]) {
                case LOGIN -> logins.merge(uuid(e[1]),
                        new Login(text(e[2]), e[3].isEmpty() ? null : text(e[3]), Long.parseLong(e[4])),
                        (before, now) -> now.lastOn() >= before.lastOn() ? now : before);
                case MUTE -> muted.put(uuid(e[1]), Boolean.parseBoolean(e[2]));
                case ALLOW -> allowing.put(uuid(e[1]), Boolean.parseBoolean(e[2]));
                case IGNORE -> ignoring.computeIfAbsent(uuid(e[1]), k -> new TreeMap<>())
                        .put(uuid(e[2]), Boolean.parseBoolean(e[3]));
                case SENT -> sent.computeIfAbsent(uuid(e[1]), k -> new TreeMap<>()).merge(text(e[2]), 1, Integer::sum);
                case GLOBAL -> global.merge(text(e[1]), 1, Integer::sum);
                default -> throw new IllegalArgumentException("unknown entry");
            }
            entries++;
        }

        private static String uuid(String s) {
            return UUID.fromString(s).toString();
        }

        /** Longer than any MySQL column, so it can't be right. */
        private static String text(String s) {
            if (s.length() > 64) {
                throw new IllegalArgumentException("too long");
            }
            return s;
        }
    }

    /** Entries that make no sense (ie: from a hand edit) are skipped. */
    synchronized Changes read() throws IOException {
        final Changes changes = new Changes();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    changes.add(line.split("\t", -1));
                } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException malformed) {
                    Log.debug("Skipping malformed journal entry: " + line);
                }
            }
        }
        return changes;
    }

    /** Renames the journal once it's been applied, keeping it for reference. */
    synchronized void archive() {
        final File done = new File(file.getParentFile(), FILE + ".applied-" + System.currentTimeMillis());
        if (!file.renameTo(done) && !file.delete()) {
            Log.warn("Couldn't move Data/" + FILE + " aside. Delete it by hand so it isn't applied again.");
        }
    }
}
