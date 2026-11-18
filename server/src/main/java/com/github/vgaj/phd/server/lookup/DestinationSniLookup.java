/*
MIT License

Copyright (c) 2026 Viru Gajanayake

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
 */

package com.github.vgaj.phd.server.lookup;

import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import lombok.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * The last known TLS Server Name Indication (SNI) seen for each source/destination address pair.
 * This is populated from observed TLS ClientHello messages and is used for display purposes only.
 * <p>
 * To keep memory bounded, entries that have not been seen for a while are periodically removed and the
 * number of entries is capped (the least recently seen are evicted first). Age is only used to manage the
 * size of the lookup: an entry is returned until it has been removed. An SNI that has already been applied
 * to an address with {@link #updateAddress} is kept on that address, so removal only affects pairs that
 * have not been displayed or saved recently.
 */
@Component
public class DestinationSniLookup {

    private record Entry(String sni, long lastSeenMillis) {
    }

    private final ConcurrentMap<SourceAndDestinationAddress, Entry> data = new ConcurrentHashMap<>();

    @Value("${phd.sni.lookup.max.entries:10000}")
    private int maxEntries = 10000;

    @Value("${phd.sni.lookup.max.age.minutes:1440}")
    private long maxAgeMinutes = 1440;

    private LongSupplier clock = System::currentTimeMillis;

    public void addData(@NonNull SourceAndDestinationAddress address, @NonNull String sni) {
        data.put(address, new Entry(sni, clock.getAsLong()));
        if (data.size() > maxEntries) {
            evictToCapacity();
        }
    }

    public String getSniForAddress(SourceAndDestinationAddress address) {
        Entry entry = data.get(address);
        return (entry != null) ? entry.sni() : null;
    }

    /**
     * If a newer SNI has been observed for the address then record it on the address so
     * that it is kept along with the resolved hostname (and saved with the results).
     */
    public void updateAddress(SourceAndDestinationAddress address) {
        String sni = getSniForAddress(address);
        if (sni != null) {
            address.setDestinationSni(sni);
        }
    }

    public int size() {
        return data.size();
    }

    /**
     * Periodically remove expired entries so that they don't hold memory until the size cap is reached
     */
    @Scheduled(cron = "20 */10 * * * *")
    public void removeExpired() {
        long now = clock.getAsLong();
        data.values().removeIf(entry -> isExpired(entry, now));
    }

    private boolean isExpired(Entry entry, long now) {
        return now - entry.lastSeenMillis() > TimeUnit.MINUTES.toMillis(maxAgeMinutes);
    }

    /**
     * Removes expired entries and then, if still over the cap, the least recently seen entries.
     * Evicts down to 90% of the cap so that this isn't done on every subsequent add.
     */
    private synchronized void evictToCapacity() {
        if (data.size() <= maxEntries) {
            // Another thread has already evicted
            return;
        }
        removeExpired();
        int target = (int) (maxEntries * 0.9);
        int toRemove = data.size() - target;
        if (toRemove > 0 && data.size() > maxEntries) {
            data.entrySet().stream()
                    .sorted(Comparator.comparingLong(e -> e.getValue().lastSeenMillis()))
                    .limit(toRemove)
                    .toList()
                    // Only removed if unchanged, so an entry that has just been refreshed is kept
                    .forEach(e -> data.remove(e.getKey(), e.getValue()));
        }
    }
}
