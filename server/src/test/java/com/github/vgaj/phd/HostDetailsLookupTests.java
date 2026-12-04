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

package com.github.vgaj.phd;

import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.lookup.HostDetailsLookup;
import com.github.vgaj.phd.server.lookup.HostDetailsLookup.HostDetails;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;

public class HostDetailsLookupTests {

    private static final long TTL_MINUTES = 60;
    private static final long TTL_MILLIS = TimeUnit.MINUTES.toMillis(TTL_MINUTES);
    private static final long FAILED_TTL_MINUTES = 5;
    private static final long FAILED_TTL_MILLIS = TimeUnit.MINUTES.toMillis(FAILED_TTL_MINUTES);

    /**
     * The addresses that have been resolved, in order
     */
    private final List<SourceAndDestinationAddress> resolved = new ArrayList<>();

    private final AtomicLong nowMillis = new AtomicLong(1_000_000);

    /**
     * What the resolver returns, tests can change this
     */
    private Function<SourceAndDestinationAddress, HostDetails> resolveWith =
            address -> new HostDetails("host.example.com", "extra");

    /**
     * How tasks are executed, tests can change this. By default they run in the calling thread.
     */
    private Executor executeWith = Runnable::run;

    /**
     * A lookup that doesn't use the network, with a clock that is controlled by the test
     */
    private HostDetailsLookup makeLookup() {
        HostDetailsLookup lookup = new HostDetailsLookup();
        ReflectionTestUtils.setField(lookup, "ttlMinutes", TTL_MINUTES);
        ReflectionTestUtils.setField(lookup, "failedTtlMinutes", FAILED_TTL_MINUTES);
        ReflectionTestUtils.setField(lookup, "clock", (LongSupplier) nowMillis::get);
        ReflectionTestUtils.setField(lookup, "executor", (Executor) task -> executeWith.execute(task));
        ReflectionTestUtils.setField(lookup, "resolver", (Function<SourceAndDestinationAddress, HostDetails>) address -> {
            resolved.add(address);
            return resolveWith.apply(address);
        });
        return lookup;
    }

    private static SourceAndDestinationAddress makeAddress() {
        return new SourceAndDestinationAddress((byte) 10, (byte) 0, (byte) 0, (byte) 1);
    }

    @Test
    void detailsAreAppliedToAddress() {
        HostDetailsLookup lookup = makeLookup();
        SourceAndDestinationAddress address = makeAddress();

        lookup.queueLookup(address);
        lookup.updateAddress(address);

        assertEquals("host.example.com", address.getDesinationHostString());
        assertEquals("com.example.host", address.getReverseDestinationHostname());
        assertEquals("extra", address.getSourceAddressExtraDetails());
    }

    @Test
    void detailsAreAppliedToAnyInstanceOfAddress() {
        HostDetailsLookup lookup = makeLookup();
        lookup.queueLookup(makeAddress());

        SourceAndDestinationAddress otherInstance = makeAddress();
        lookup.updateAddress(otherInstance);

        assertEquals("host.example.com", otherInstance.getDesinationHostString());
    }

    @Test
    void lookupIsOnlyDoneOnceForEqualAddresses() {
        HostDetailsLookup lookup = makeLookup();

        lookup.queueLookup(makeAddress());
        lookup.queueLookup(makeAddress());

        assertEquals(1, resolved.size());
        assertEquals(1, lookup.size());
    }

    @Test
    void lookupCanBeQueuedAgainIfRejected() {
        HostDetailsLookup lookup = makeLookup();
        AtomicBoolean reject = new AtomicBoolean(true);
        executeWith = task -> {
            if (reject.get()) {
                throw new RejectedExecutionException();
            }
            task.run();
        };

        lookup.queueLookup(makeAddress());
        assertNull(lookup.getDetailsForAddress(makeAddress()));

        reject.set(false);
        lookup.queueLookup(makeAddress());
        assertNotNull(lookup.getDetailsForAddress(makeAddress()));
    }

    @Test
    void addressIsUnchangedIfNotLookedUp() {
        HostDetailsLookup lookup = makeLookup();
        SourceAndDestinationAddress address = makeAddress();
        // e.g. as loaded from the saved results
        address.setDestinationHostname("saved.example.com");

        lookup.updateAddress(address);

        assertEquals("saved.example.com", address.getDesinationHostString());
        assertTrue(resolved.isEmpty());
    }

    @Test
    void detailsNotFoundDoNotReplaceExisting() {
        HostDetailsLookup lookup = makeLookup();
        resolveWith = a -> new HostDetails(null, null);
        SourceAndDestinationAddress address = makeAddress();
        address.setDestinationHostname("saved.example.com");
        address.setSourceAddressExtraDetails("saved extra");

        lookup.queueLookup(address);
        lookup.updateAddress(address);

        assertEquals("saved.example.com", address.getDesinationHostString());
        assertEquals("saved extra", address.getSourceAddressExtraDetails());
    }

    @Test
    void incompleteLookupIsRetriedAfterFailedTtl() {
        HostDetailsLookup lookup = makeLookup();
        resolveWith = a -> new HostDetails("host.example.com", "name - null", true, false);

        lookup.queueLookup(makeAddress());
        // What was found is still available
        assertEquals("name - null", lookup.getDetailsForAddress(makeAddress()).sourceAddressExtraDetails());

        resolveWith = a -> new HostDetails("host.example.com", "name - mac");
        nowMillis.addAndGet(FAILED_TTL_MILLIS - 1);
        lookup.queueLookup(makeAddress());
        assertEquals(1, resolved.size());

        nowMillis.addAndGet(1);
        lookup.queueLookup(makeAddress());
        assertEquals(2, resolved.size());
        assertEquals("name - mac", lookup.getDetailsForAddress(makeAddress()).sourceAddressExtraDetails());

        // Once complete it is not looked up again until the full time to live has passed
        nowMillis.addAndGet(TTL_MILLIS - 1);
        lookup.queueLookup(makeAddress());
        assertEquals(2, resolved.size());
    }

    @Test
    void incompleteDetailsDoNotReplaceExisting() {
        HostDetailsLookup lookup = makeLookup();
        resolveWith = a -> new HostDetails("host.example.com", "name - null", true, false);
        SourceAndDestinationAddress address = makeAddress();
        address.setSourceAddressExtraDetails("name - mac");

        lookup.queueLookup(address);
        lookup.updateAddress(address);

        assertEquals("name - mac", address.getSourceAddressExtraDetails());
        assertEquals("host.example.com", address.getDesinationHostString());
    }

    @Test
    void failedHostnameLookupDoesNotStopSourceDetailsReplacingExisting() {
        HostDetailsLookup lookup = makeLookup();
        // e.g. the source IP address is now used by a different device, but the hostname lookup failed
        resolveWith = a -> new HostDetails(null, "other device", false, true);
        SourceAndDestinationAddress address = makeAddress();
        address.setDestinationHostname("saved.example.com");
        address.setSourceAddressExtraDetails("previous device");

        lookup.queueLookup(address);
        lookup.updateAddress(address);

        assertEquals("other device", address.getSourceAddressExtraDetails());
        assertEquals("saved.example.com", address.getDesinationHostString());

        // It is still retried as the hostname lookup failed
        nowMillis.addAndGet(FAILED_TTL_MILLIS);
        lookup.queueLookup(address);
        assertEquals(2, resolved.size());
    }

    @Test
    void incompleteDetailsAreUsedWhenThereAreNoExisting() {
        HostDetailsLookup lookup = makeLookup();
        resolveWith = a -> new HostDetails("host.example.com", "name - null", true, false);
        SourceAndDestinationAddress address = makeAddress();

        lookup.queueLookup(address);
        lookup.updateAddress(address);

        assertEquals("name - null", address.getSourceAddressExtraDetails());
    }

    @Test
    void lookupIsRepeatedAfterTtl() {
        HostDetailsLookup lookup = makeLookup();

        lookup.queueLookup(makeAddress());
        nowMillis.addAndGet(TTL_MILLIS - 1);
        lookup.queueLookup(makeAddress());
        assertEquals(1, resolved.size());

        nowMillis.addAndGet(1);
        lookup.queueLookup(makeAddress());
        assertEquals(2, resolved.size());
    }

    @Test
    void refreshedDetailsReplacePreviousDetails() {
        HostDetailsLookup lookup = makeLookup();
        SourceAndDestinationAddress address = makeAddress();
        lookup.queueLookup(address);
        lookup.updateAddress(address);

        // e.g. the source IP address is now used by a different device
        resolveWith = a -> new HostDetails("host.example.com", "other device");
        nowMillis.addAndGet(TTL_MILLIS);
        lookup.queueLookup(address);
        lookup.updateAddress(address);

        assertEquals("other device", address.getSourceAddressExtraDetails());
    }

    @Test
    void failedLookupIsRetriedAfterTtl() {
        HostDetailsLookup lookup = makeLookup();
        AtomicBoolean fail = new AtomicBoolean(true);
        resolveWith = a -> {
            if (fail.get()) {
                throw new RuntimeException("lookup failed");
            }
            return new HostDetails("host.example.com", null);
        };

        lookup.queueLookup(makeAddress());
        assertNull(lookup.getDetailsForAddress(makeAddress()));

        fail.set(false);
        nowMillis.addAndGet(FAILED_TTL_MILLIS - 1);
        lookup.queueLookup(makeAddress());
        assertEquals(1, resolved.size());

        nowMillis.addAndGet(1);
        lookup.queueLookup(makeAddress());
        assertEquals(2, resolved.size());
        assertNotNull(lookup.getDetailsForAddress(makeAddress()));
    }

    @Test
    void expiredEntriesAreRemoved() {
        HostDetailsLookup lookup = makeLookup();
        SourceAndDestinationAddress address = makeAddress();
        lookup.queueLookup(address);
        lookup.updateAddress(address);

        lookup.removeExpired();
        assertEquals(1, lookup.size());

        nowMillis.addAndGet(TTL_MILLIS);
        lookup.removeExpired();
        assertEquals(0, lookup.size());
        // Already applied details are kept on the address
        assertEquals("host.example.com", address.getDesinationHostString());

        // Removing the queued entry allows it to be looked up again
        lookup.queueLookup(makeAddress());
        assertEquals(2, resolved.size());
    }
}
