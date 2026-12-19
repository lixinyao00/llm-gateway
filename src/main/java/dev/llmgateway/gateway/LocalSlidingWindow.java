package dev.llmgateway.gateway;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

final class LocalSlidingWindow {
    private static final long MINUTE = 60_000_000_000L;
    private final Map<Long, ArrayDeque<Entry>> windows = new LinkedHashMap<>(16, 0.75f, true);
    private final int maxKeys;
    private final int maxEntries;
    private final LongSupplier clock;
    private int size;

    LocalSlidingWindow(int maxKeys, int maxEntries, LongSupplier clock) {
        this.maxKeys = maxKeys;
        this.maxEntries = maxEntries;
        this.clock = clock;
    }

    synchronized boolean allow(long key, int limit, String requestId) {
        long now = clock.getAsLong();
        var window = windows.get(key);
        if (window != null) {
            prune(window, now);
            if (window.size() >= limit) {
                return false;
            }
        }
        if (size >= maxEntries || (window == null && windows.size() >= maxKeys)) {
            var oldest = windows.values().iterator();
            while (oldest.hasNext()) {
                var entry = oldest.next();
                prune(entry, now);
                if (entry.isEmpty() && entry != window) {
                    oldest.remove();
                }
            }
        }
        if (size >= maxEntries || (window == null && windows.size() >= maxKeys)) {
            return false;
        }
        if (window == null) {
            window = new ArrayDeque<>();
            windows.put(key, window);
        }
        window.addLast(new Entry(requestId, now));
        size++;
        return true;
    }

    synchronized void release(long key, String requestId) {
        var window = windows.get(key);
        if (window != null && window.removeIf(entry -> entry.requestId().equals(requestId))) {
            size--;
        }
        if (window != null && window.isEmpty()) {
            windows.remove(key);
        }
    }

    private void prune(ArrayDeque<Entry> window, long now) {
        while (!window.isEmpty() && now - window.getFirst().acceptedAt() >= MINUTE) {
            window.removeFirst();
            size--;
        }
    }

    private record Entry(String requestId, long acceptedAt) {}
}
