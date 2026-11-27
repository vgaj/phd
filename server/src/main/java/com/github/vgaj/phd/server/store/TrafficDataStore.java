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
import com.github.vgaj.phd.server.data.DataForAddress;
import com.github.vgaj.phd.server.data.TransferTimestamp;
import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;
import com.github.vgaj.phd.server.result.TransferSizeBytes;
import lombok.NonNull;
import org.springframework.stereotype.Component;

import java.net.UnknownHostException;
import java.util.*;
import java.util.concurrent.*;

/**
 * Store of traffic data for each host
 */
@Component
public class TrafficDataStore implements TrafficDataRecorder {
    // Stats for each host
    private final ConcurrentMap<SourceAndDestinationAddress, DataForAddress> dataStore = new ConcurrentHashMap<>();
    private final MessageInterface messages = Messages.getLogger(this.getClass());

    ExecutorService backgroundHostDetailsExecutor;

    public TrafficDataStore() {
        backgroundHostDetailsExecutor = new ThreadPoolExecutor(
                10,
                10,
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1000),
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    /**
     * Look up the details of the address that are used for display purposes in a background thread.
     * This is only done once for each instance of an address.
     */
    public void queueHostDetailsLookup(SourceAndDestinationAddress host) {
        if (!host.markDetailsLookupQueued()) {
            // Already queued (or done) for this instance
            return;
        }
        try {
            // The details that this looks up are only used for display purposes and these
            // are time-consuming to execute so we do that in background threads.
            backgroundHostDetailsExecutor.submit(() -> {
                        try {
                            host.lookupDestinationHost();
                            host.lookupSourceAddressExtraDetails();
                            messages.addDebug("Adding " + host.getSourceAndDestinationAddressString());
                        } catch (UnknownHostException e) {
                            messages.addError("Failed to lookup address for " + host.getSourceAndDestinationAddressString(), e);
                        }
                    }
            );
        } catch (RejectedExecutionException ex) {
            // Allow it to be queued again later
            host.clearDetailsLookupQueued();
            messages.addError("Unable to queue host details lookup for " + host.getSourceAndDestinationAddressString());
        }
    }

    public void addData(@NonNull SourceAndDestinationAddress host, int length, long epochMinute) {
        if (!dataStore.containsKey(host)) {
            queueHostDetailsLookup(host);
            dataStore.put(host, new DataForAddress());
        }
        //messages.addMessage("Received " + length + " bytes for " + host.getSourceAndDestinationAddressString());
        dataStore.get(host).addBytes(length, epochMinute);
    }

    public ArrayList<Map.Entry<TransferTimestamp, TransferSizeBytes>> getCopyOfPerMinuteData(SourceAndDestinationAddress address) {
        ArrayList<Map.Entry<TransferTimestamp, TransferSizeBytes>> entries = new ArrayList<>();
        dataStore.get(address).getPerMinuteData().forEach(e -> entries.add(
                Map.entry(new TransferTimestamp(e.getKey()), new TransferSizeBytes(e.getValue()))));
        return entries;
    }

    public DataForAddress getDataForAddress(SourceAndDestinationAddress address) {
        return dataStore.get(address);
    }

    public List<SourceAndDestinationAddress> getAddresses() {
        List<SourceAndDestinationAddress> addresses = new LinkedList<>();
        dataStore.keySet().forEach(a -> addresses.add(a));
        return addresses;
    }

    public List<SourceAndDestinationAddress> getAddressesWithDataSince(long epochMinute) {
        List<SourceAndDestinationAddress> addresses = new LinkedList<>();
        dataStore.keySet().forEach(address ->
        {
            DataForAddress addressData = dataStore.get(address);
            if (addressData != null && addressData.getLatestEpochMinute() >= epochMinute) {
                addresses.add(address);
            }
        });
        return addresses;
    }

    public void cleanupIgnoredAddresses(Set<SourceAndDestinationAddress> addressesToExclude) {
        addressesToExclude.forEach(address -> dataStore.remove(address));
        messages.addDebug("Size of Monitor Data is now " + dataStore.size());
    }
}
