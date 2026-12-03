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

    public record HostDetails(String destinationHostname, String sourceAddressExtraDetails) {
    }

    private record TimestampedDetails(HostDetails details, long lookedUpAtMillis) {
    }

    private final MessageInterface messages = Messages.getLogger(this.getClass());

    /**
     * How long details are used for before they are looked up again
     */
    private final long ttlMillis;

    private final ConcurrentMap<SourceAndDestinationAddress, TimestampedDetails> data = new ConcurrentHashMap<>();

    /**
     * When the lookup for each address was last queued. A lookup is not queued again until the time to live has
     * passed, this includes when a lookup fails so that it is retried later.
     */
    private final ConcurrentMap<SourceAndDestinationAddress, Long> queuedAtMillis = new ConcurrentHashMap<>();

    private final Executor executor;

    private final Function<SourceAndDestinationAddress, HostDetails> resolver;

    private final SourceIpToDnsNameLookup sourceIpToDnsNameLookup;

    private final SourceIpToMacAddressLookup sourceIpToMacAddressLookup;

    private final LongSupplier clock;

    @Autowired
    public HostDetailsLookup(@Value("${phd.host.details.ttl.minutes:60}") long ttlMinutes,
                             @NonNull SourceIpToDnsNameLookup sourceIpToDnsNameLookup,
                             @NonNull SourceIpToMacAddressLookup sourceIpToMacAddressLookup) {
        this.executor = new ThreadPoolExecutor(
                10,
                10,
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1000),
                new ThreadPoolExecutor.AbortPolicy());
        this.resolver = this::lookup;
        this.clock = System::currentTimeMillis;
        this.ttlMillis = TimeUnit.MINUTES.toMillis(ttlMinutes);
        this.sourceIpToDnsNameLookup = sourceIpToDnsNameLookup;
        this.sourceIpToMacAddressLookup = sourceIpToMacAddressLookup;
    }

    /**
     * @param executor   runs the lookups
     * @param resolver   does the lookup for an address, this may block
     * @param clock      the current time in milliseconds
     * @param ttlMinutes how long details are used for before they are looked up again
     */
    public HostDetailsLookup(@NonNull Executor executor,
                             @NonNull Function<SourceAndDestinationAddress, HostDetails> resolver,
                             @NonNull LongSupplier clock,
                             long ttlMinutes) {
        this.executor = executor;
        this.resolver = resolver;
        this.clock = clock;
        this.ttlMillis = TimeUnit.MINUTES.toMillis(ttlMinutes);
        this.sourceIpToDnsNameLookup = new SourceIpToDnsNameLookup();
        this.sourceIpToMacAddressLookup = new SourceIpToMacAddressLookup();
    }

    private boolean isExpired(long timestampMillis, long nowMillis) {
        return nowMillis - timestampMillis >= ttlMillis;
    }

    /**
     * Look up the details of the address in a background thread,
     * if this has not already been queued within the time to live
     */
    public void queueLookup(@NonNull SourceAndDestinationAddress address) {
        long now = clock.getAsLong();
        boolean[] shouldQueue = {false};
        queuedAtMillis.compute(address, (a, queuedAt) -> {
            if (queuedAt == null || isExpired(queuedAt, now)) {
                shouldQueue[0] = true;
                return now;
            }
            return queuedAt;
        });
        if (!shouldQueue[0]) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    HostDetails details = resolver.apply(address);
                    data.put(address, new TimestampedDetails(details, clock.getAsLong()));
                    messages.addDebug("Looked up details for " + address.getSourceAndDestinationAddressString());
                } catch (Exception e) {
                    // It will be retried once the time to live has passed
                    messages.addError("Failed to lookup details for " + address.getSourceAndDestinationAddressString(), e);
                }
            });
        } catch (RejectedExecutionException e) {
            // Allow it to be queued again straight away
            queuedAtMillis.remove(address, now);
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
        if (details != null && details.sourceAddressExtraDetails() != null) {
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
        queuedAtMillis.entrySet().removeIf(entry -> isExpired(entry.getValue(), now));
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
        String destinationHostname;
        try {
            // An IP address literal is not resolved here, the reverse lookup is done by getHostName
            destinationHostname = InetAddress.getByName(address.getDesinationAddressString()).getHostName();
        } catch (Exception e) {
            destinationHostname = null;
        }
        String sourceAddressExtraDetails = null;
        if (!address.isSourceAddressClear() && HotSpotModeChecker.isHotSpot()) {
            String detailsFromDns = sourceIpToDnsNameLookup.lookup(address.getSourceAddressString());
            String detailsFromNmap = sourceIpToMacAddressLookup.lookup(address.getSourceAddressString());
            sourceAddressExtraDetails = detailsFromDns + " - " + detailsFromNmap;
        }
        return new HostDetails(destinationHostname, sourceAddressExtraDetails);
    }
}
