package com.zachduda.chatfeelings.storage;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Server-wide feeling counts held in memory until a backend writes them out in one batch. */
final class PendingCounts {
    private final Map<String, Integer> counts = new ConcurrentHashMap<>();

    void add(String feeling) {
        counts.merge(feeling, 1, Integer::sum);
    }

    boolean isEmpty() {
        return counts.isEmpty();
    }

    /** Removes and returns everything counted so far. A feeling counted meanwhile starts a new count. */
    Map<String, Integer> drain() {
        final Map<String, Integer> batch = new HashMap<>();
        for (String feeling : counts.keySet()) {
            final Integer sent = counts.remove(feeling);
            if (sent != null) {
                batch.put(feeling, sent);
            }
        }
        return batch;
    }

    /** Puts back a drained batch that couldn't be written, for the next try. */
    void restore(Map<String, Integer> batch) {
        batch.forEach((feeling, sent) -> counts.merge(feeling, sent, Integer::sum));
    }

    /** Adds the pending counts onto {@code stored}. */
    void addTo(Map<String, Integer> stored) {
        counts.forEach((feeling, sent) -> stored.merge(feeling, sent, Integer::sum));
    }
}
