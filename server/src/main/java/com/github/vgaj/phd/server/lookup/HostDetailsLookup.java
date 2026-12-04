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

import com.github.vgaj.phd.common.util.HotSpotModeChecker;
import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;
import lombok.NonNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * The details of each source/destination address pair that are used for display purposes:
 * the destination hostname and extra details about the source address.
 * <p>
 * These are time-consuming to look up so they are looked up in background threads, and only once for each
 * address within the time to live. After that they are looked up again the next time they are needed, as they
 * can change (e.g. in hotspot mode a source IP address can be given to a different device). Expired entries are
 * removed periodically so that addresses that are no longer seen are not kept forever.
 * <p>
 * Both the lookups and their results are keyed by the value of the address, so it does not matter which
 * instance of an address is used. The results are applied to an address with {@link #updateAddress}
 * so that they are kept on that address (and saved with the results).
 */
@Component
public class HostDetailsLookup {

    /**
     * @param hostnameComplete      false if the lookup of the destination hostname failed
     * @param sourceDetailsComplete false if any part of the lookup of the source details failed
     */
    public record HostDetails(String destinationHostname, String sourceAddressExtraDetails,
                              boolean hostnameComplete, boolean sourceDetailsComplete) {
        public HostDetails(String destinationHostname, String sourceAddressExtraDetails) {
            this(destinationHostname, sourceAddressExtraDetails, true, true);
        }

        /**
         * @return false if any part of the lookup failed, in which case it is retried
         * once the failed time to live has passed
         */
        public boolean complete() {
            return hostnameComplete && sourceDetailsComplete;
        }
    }

    private record TimestampedDetails(HostDetails details, long lookedUpAtMillis) {
    }

    private final MessageInterface messages = Messages.getLogger(this.getClass());

    /**
     * How long details are used for before they are looked up again
     */
    @Value("${phd.host.details.ttl.minutes:60}")
    private long ttlMinutes;

    /**
     * How long to wait before retrying a failed lookup, this is shorter than the time to live
     */
    @Value("${phd.host.details.failed.ttl.minutes:5}")
    private long failedTtlMinutes;

    private final ConcurrentMap<SourceAndDestinationAddress, TimestampedDetails> data = new ConcurrentHashMap<>();

    /**
     * When a lookup can next be queued for each address. A lookup is not queued again until the time to live has
     * passed, or the shorter failed time to live if the lookup fails.
     */
    private final ConcurrentMap<SourceAndDestinationAddress, Long> queueAgainAtMillis = new ConcurrentHashMap<>();

    @Autowired
    private SourceIpToDnsNameLookup sourceIpToDnsNameLookup;

    @Autowired
    private SourceIpToMacAddressLookup sourceIpToMacAddressLookup;

    /**
     * Runs the lookups
     */
    private Executor executor = new ThreadPoolExecutor(
            10,
            10,
            0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1000),
            new ThreadPoolExecutor.AbortPolicy());

    /**
     * Does the lookup for an address, this may block
     */
    private Function<SourceAndDestinationAddress, HostDetails> resolver = this::lookup;

    /**
     * The current time in milliseconds
     */
    private LongSupplier clock = System::currentTimeMillis;

    private long ttlMillis() {
        return TimeUnit.MINUTES.toMillis(ttlMinutes);
    }

    private long failedTtlMillis() {
        return TimeUnit.MINUTES.toMillis(Math.min(failedTtlMinutes, ttlMinutes));
    }

    private boolean isExpired(long timestampMillis, long nowMillis) {
        return nowMillis - timestampMillis >= ttlMillis();
    }

    /**
     * Look up the details of the address in a background thread,
     * if this has not already been queued within the time to live
     */
    public void queueLookup(@NonNull SourceAndDestinationAddress address) {
        long now = clock.getAsLong();
        boolean[] shouldQueue = {false};
        queueAgainAtMillis.compute(address, (a, queueAgainAt) -> {
            if (queueAgainAt == null || now >= queueAgainAt) {
                shouldQueue[0] = true;
                return now + ttlMillis();
            }
            return queueAgainAt;
        });
        if (!shouldQueue[0]) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    HostDetails details = resolver.apply(address);
                    long lookedUpAt = clock.getAsLong();
                    data.put(address, new TimestampedDetails(details, lookedUpAt));
                    if (!details.complete()) {
                        // Keep what was found, but retry once the failed time to live has passed
                        queueAgainAtMillis.put(address, lookedUpAt + failedTtlMillis());
                    }
                    messages.addDebug("Looked up details for " + address.getSourceAndDestinationAddressString());
                } catch (Exception e) {
                    // It will be retried once the failed time to live has passed
                    queueAgainAtMillis.put(address, clock.getAsLong() + failedTtlMillis());
                    messages.addError("Failed to lookup details for " + address.getSourceAndDestinationAddressString(), e);
                }
            });
        } catch (RejectedExecutionException e) {
            // Allow it to be queued again straight away
            queueAgainAtMillis.remove(address, now + ttlMillis());
            messages.addError("Unable to queue details lookup for " + address.getSourceAndDestinationAddressString());
        }
    }

    public HostDetails getDetailsForAddress(SourceAndDestinationAddress address) {
        TimestampedDetails entry = data.get(address);
        return entry != null ? entry.details() : null;
    }

    /**
     * If the details have been looked up then record them on the address so that
     * they are kept along with the address (and saved with the results).
     */
    public void updateAddress(SourceAndDestinationAddress address) {
        HostDetails details = getDetailsForAddress(address);
        // Only what was found is applied, so details that were loaded with the address are not lost
        if (details != null && details.destinationHostname() != null) {
            address.setDestinationHostname(details.destinationHostname());
        }
        // Partial source details from a failed lookup do not replace complete ones that are already on the address
        if (details != null && details.sourceAddressExtraDetails() != null
                && (details.sourceDetailsComplete() || address.getSourceAddressExtraDetails() == null)) {
            address.setSourceAddressExtraDetails(details.sourceAddressExtraDetails());
        }
    }

    /**
     * Remove the entries that have passed their time to live. Details that have already been applied to an
     * address are kept on that address, so it keeps displaying them until they are looked up again.
     */
    @Scheduled(cron = "0 15 * * * *")
    public void removeExpired() {
        long now = clock.getAsLong();
        int before = data.size();
        data.entrySet().removeIf(entry -> isExpired(entry.getValue().lookedUpAtMillis(), now));
        queueAgainAtMillis.entrySet().removeIf(entry -> now >= entry.getValue());
        messages.addDebug("Removed " + (before - data.size()) + " expired host details");
    }

    public int size() {
        return data.size();
    }

    /**
     * Look up the details of an address. This blocks while the lookups are done.
     * The hostname is the IP address if it can't be resolved.
     * The source details use nmap and dnsmasq and are only looked up in hotspot mode.
     */
    public HostDetails lookup(SourceAndDestinationAddress address) {
        boolean hostnameComplete = true;
        String destinationHostname;
        try {
            // An IP address literal is not resolved here, the reverse lookup is done by getHostName.
            // If there is no name then the IP address is returned, this is not treated as a failure
            // as many addresses never have a name and it can't be distinguished from a timeout.
            destinationHostname = InetAddress.getByName(address.getDesinationAddressString()).getHostName();
        } catch (Exception e) {
            destinationHostname = null;
            hostnameComplete = false;
        }
        boolean sourceDetailsComplete = true;
        String sourceAddressExtraDetails = null;
        if (!address.isSourceAddressClear() && HotSpotModeChecker.isHotSpot()) {
            String detailsFromDns = sourceIpToDnsNameLookup.lookup(address.getSourceAddressString());
            String detailsFromNmap = sourceIpToMacAddressLookup.lookup(address.getSourceAddressString());
            if (detailsFromDns == null || detailsFromNmap == null) {
                sourceDetailsComplete = false;
            }
            sourceAddressExtraDetails = detailsFromDns + " - " + detailsFromNmap;
        }
        return new HostDetails(destinationHostname, sourceAddressExtraDetails, hostnameComplete, sourceDetailsComplete);
    }
}
