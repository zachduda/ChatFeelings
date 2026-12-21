package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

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

    synchronized List<String[]> read() throws IOException {
        final List<String[]> out = new ArrayList<>();
        for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                out.add(line.split("\t", -1));
            }
        }
        return out;
    }

    /** Renames the journal once it's been applied, keeping it for reference. */
    synchronized void archive() {
        final File done = new File(file.getParentFile(), FILE + ".applied-" + System.currentTimeMillis());
        if (!file.renameTo(done) && !file.delete()) {
            Log.warn("Couldn't move Data/" + FILE + " aside. Delete it by hand so it isn't applied again.");
        }
    }
}
