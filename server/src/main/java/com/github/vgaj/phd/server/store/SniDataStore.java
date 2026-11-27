/*
MIT License

Copyright (c) 2022-2026 Viru Gajanayake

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

package com.github.vgaj.phd.server.store;

import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import lombok.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * Store of the minutes at which TLS connections (ClientHello messages) with each
 * Server Name Indication (SNI) were seen for each source/destination address pair.
 * This is the raw data used to identify SNI interval patterns.
 * <p>
 * To keep memory bounded the number of addresses, SNIs per address and minutes per SNI are capped,
 * with the least recently seen being removed first.
 */
@Component
public class SniDataStore {

    /**
     * address -> SNI -> epoch minutes at which the SNI was seen
     */
    private final ConcurrentMap<SourceAndDestinationAddress, ConcurrentMap<String, ConcurrentSkipListSet<Long>>> dataStore = new ConcurrentHashMap<>();

    @Value("${phd.sni.store.max.addresses:10000}")
    private int maxAddresses = 10000;

    @Value("${phd.sni.store.max.snis.per.address:100}")
    private int maxSnisPerAddress = 100;

    @Value("${phd.sni.store.max.minutes.per.sni:10080}")
    private int maxMinutesPerSni = 10080;

    public void addData(@NonNull SourceAndDestinationAddress address, @NonNull String sni, long epochMinute) {
        ConcurrentMap<String, ConcurrentSkipListSet<Long>> snisForAddress = dataStore.computeIfAbsent(address, a -> new ConcurrentHashMap<>());
        ConcurrentSkipListSet<Long> minutes = snisForAddress.computeIfAbsent(sni, s -> new ConcurrentSkipListSet<>());
        minutes.add(epochMinute);
        while (minutes.size() > maxMinutesPerSni) {
            minutes.pollFirst();
        }
        if (snisForAddress.size() > maxSnisPerAddress) {
            evictLeastRecentlySeenSni(snisForAddress);
        }
        if (dataStore.size() > maxAddresses) {
            evictToCapacity();
        }
    }

    /**
     * Get a copy of the data for an address
     *
     * @return Map of SNI -> sorted list of epoch minutes that it was seen at
     */
    public Map<String, List<Long>> getCopyOfData(SourceAndDestinationAddress address) {
        Map<String, List<Long>> copy = new HashMap<>();
        ConcurrentMap<String, ConcurrentSkipListSet<Long>> snisForAddress = dataStore.get(address);
        if (snisForAddress != null) {
            snisForAddress.forEach((sni, minutes) -> {
                List<Long> minutesCopy = new ArrayList<>(minutes);
                if (!minutesCopy.isEmpty()) {
                    copy.put(sni, minutesCopy);
                }
            });
        }
        return copy;
    }

    public List<SourceAndDestinationAddress> getAddressesWithDataSince(long epochMinute) {
        List<SourceAndDestinationAddress> addresses = new ArrayList<>();
        dataStore.forEach((address, snisForAddress) -> {
            if (getLatestEpochMinute(snisForAddress) >= epochMinute) {
                addresses.add(address);
            }
        });
        return addresses;
    }

    public long getLatestEpochMinute(SourceAndDestinationAddress address) {
        ConcurrentMap<String, ConcurrentSkipListSet<Long>> snisForAddress = dataStore.get(address);
        return snisForAddress != null ? getLatestEpochMinute(snisForAddress) : 0L;
    }

    public int size() {
        return dataStore.size();
    }

    private static long getLatestEpochMinute(ConcurrentMap<String, ConcurrentSkipListSet<Long>> snisForAddress) {
        return snisForAddress.values().stream().mapToLong(SniDataStore::getLatestEpochMinute).max().orElse(0L);
    }

    private static long getLatestEpochMinute(ConcurrentSkipListSet<Long> minutes) {
        try {
            return minutes.last();
        } catch (NoSuchElementException e) {
            return 0L;
        }
    }

    private static void evictLeastRecentlySeenSni(ConcurrentMap<String, ConcurrentSkipListSet<Long>> snisForAddress) {
        snisForAddress.entrySet().stream()
                .min(Comparator.comparingLong(e -> getLatestEpochMinute(e.getValue())))
                .ifPresent(e -> snisForAddress.remove(e.getKey(), e.getValue()));
    }

    /**
     * Removes the least recently seen addresses.
     * Evicts down to 90% of the cap so that this isn't done on every subsequent add.
     */
    private synchronized void evictToCapacity() {
        int toRemove = dataStore.size() - (int) (maxAddresses * 0.9);
        if (toRemove > 0 && dataStore.size() > maxAddresses) {
            dataStore.entrySet().stream()
                    .sorted(Comparator.comparingLong(e -> getLatestEpochMinute(e.getValue())))
                    .limit(toRemove)
                    .toList()
                    .forEach(e -> dataStore.remove(e.getKey(), e.getValue()));
        }
    }
}
