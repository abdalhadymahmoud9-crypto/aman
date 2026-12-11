package com.aman.filter;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The last few blocked names, kept in memory only.
 *
 * A filter the user cannot see working is a filter they cannot trust, but a
 * history of what someone looked for is exactly the data this app promises not
 * to keep. So this is a fixed-size ring of the newest names, it lives in the
 * process, it is never written to disk, and it is cleared when the filter stops.
 */
public final class RecentBlocks {
    public static final int CAPACITY = 20;

    public static final class Entry {
        public final String host;
        public final long atMs;

        public Entry(String host, long atMs) {
            this.host = host;
            this.atMs = atMs;
        }
    }

    private static final ArrayDeque<Entry> ENTRIES = new ArrayDeque<>(CAPACITY);

    private RecentBlocks() {}

    /** Records a blocked name; newest first, duplicates move to the front. */
    public static synchronized void add(String host, long nowMs) {
        if (host == null || host.isEmpty()) return;
        ENTRIES.removeIf(e -> e.host.equals(host));
        ENTRIES.addFirst(new Entry(host, nowMs));
        while (ENTRIES.size() > CAPACITY) ENTRIES.removeLast();
    }

    /** Newest first. */
    public static synchronized List<Entry> snapshot() {
        return new ArrayList<>(ENTRIES);
    }

    public static synchronized int size() {
        return ENTRIES.size();
    }

    public static synchronized void clear() {
        ENTRIES.clear();
    }
}
