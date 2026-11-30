package com.unichem.inventory.service;

import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Thresholds;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Small, short-lived cache for the unfiltered calculated inventory list.
 *
 * <p>The dashboard, register, counts and exports all start from the same 48k-row calculation.
 * The cache holds unfiltered rows; user scope is applied after retrieval. Reusing it removes
 * repeated database reads and Java calculations while a user changes filters. Inventory writes
 * change the row count/max updated_at fingerprint, and threshold changes are part of the key,
 * so stale data is not served after an import or a settings save. Master-data edits are picked
 * up when the entry expires.</p>
 */
public final class CalculationCache {
    public static final CalculationCache INSTANCE = new CalculationCache();
    private static final int MAX_ENTRIES = 8;
    // Inventory writes are detected by the fingerprint in the key, so a longer TTL is safe and
    // keeps filter changes fast. Master-data writes call clearGlobal() explicitly.
    private static final long TTL_MS = 300_000L;

    private final Map<Key, Entry> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_ENTRIES, 0.75f, true));

    public List<CalcItem> get(Key key, Supplier<List<CalcItem>> loader) {
        // One compute per key: parallel dashboard/register requests must not recalculate 48k rows.
        synchronized (cache) {
            Entry hit = cache.get(key);
            if (hit != null && System.currentTimeMillis() - hit.createdAt < TTL_MS) {
                return hit.value;
            }
            List<CalcItem> value = loader.get();
            cache.put(key, new Entry(System.currentTimeMillis(), value));
            while (cache.size() > MAX_ENTRIES) {
                Iterator<Key> it = cache.keySet().iterator();
                it.next();
                it.remove();
            }
            return value;
        }
    }

    public void clear() {
        synchronized (cache) {
            cache.clear();
        }
    }

    public static void clearGlobal() {
        INSTANCE.clear();
    }

    public record Key(LocalDate asOf, Thresholds thresholds, long rowCount, OffsetDateTime maxUpdatedAt) {}

    private static final class Entry {
        private final long createdAt;
        private final List<CalcItem> value;

        private Entry(long createdAt, List<CalcItem> value) {
            this.createdAt = createdAt;
            this.value = value;
        }
    }
}
