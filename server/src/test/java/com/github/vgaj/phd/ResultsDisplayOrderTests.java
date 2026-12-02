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

package com.github.vgaj.phd;

import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.query.ResultsQueryProcessor;
import com.github.vgaj.phd.server.result.ResultsSaveXmlMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

public class ResultsDisplayOrderTests {

    private static SourceAndDestinationAddress makeAddress(int i, String reverseHostname) {
        SourceAndDestinationAddress address = new SourceAndDestinationAddress((byte) 10, (byte) 0, (byte) (i / 256), (byte) (i % 256));
        ReflectionTestUtils.setField(address, "reverseDestinationHostname", reverseHostname);
        return address;
    }

    @Test
    void addressesWithoutHostnameCanBeSorted() {
        // A mix of addresses that have and have not been looked up yet. Previously addresses that had not been
        // looked up compared as equal to everything, which caused sorting to fail with
        // "Comparison method violates its general contract!" when there were enough results.
        Random random = new Random(42);
        for (int run = 0; run < 50; run++) {
            List<SourceAndDestinationAddress> addresses = new ArrayList<>();
            for (int i = 0; i < 500; i++) {
                addresses.add(makeAddress(i, random.nextInt(3) == 0 ? null : "com.example.host" + random.nextInt(1000)));
            }
            Collections.shuffle(addresses, random);

            List<SourceAndDestinationAddress> sorted = assertDoesNotThrow(() -> ResultsQueryProcessor.sortForDisplay(addresses));
            addresses.clear();
            addresses.addAll(sorted);

            // Those with a hostname are first and in order, then those without
            int firstWithoutHostname = (int) addresses.stream().filter(a -> a.getReverseDestinationHostname() != null).count();
            for (int i = 0; i < addresses.size(); i++) {
                assertEquals(i >= firstWithoutHostname, addresses.get(i).getReverseDestinationHostname() == null);
                if (i > 0 && i < firstWithoutHostname) {
                    assertTrue(addresses.get(i - 1).getReverseDestinationHostname().compareTo(addresses.get(i).getReverseDestinationHostname()) <= 0);
                }
            }
        }
    }

    /**
     * Simulates the hostname being set by a background lookup thread part way through sorting
     */
    private static class HostnameSetDuringSort extends SourceAndDestinationAddress {
        private int calls = 0;

        HostnameSetDuringSort(int i) {
            super((byte) 10, (byte) 1, (byte) (i / 256), (byte) (i % 256));
        }

        @Override
        public String getReverseDestinationHostname() {
            // Not looked up when first read, then looked up (and sorting before every other hostname)
            return (calls++ == 0) ? null : "a.late.lookup";
        }
    }

    @Test
    void hostnameSetDuringSortDoesNotBreakOrdering() {
        Random random = new Random(7);
        for (int run = 0; run < 50; run++) {
            List<SourceAndDestinationAddress> addresses = new ArrayList<>();
            for (int i = 0; i < 500; i++) {
                addresses.add(random.nextInt(3) == 0
                        ? new HostnameSetDuringSort(i)
                        : makeAddress(i, "com.example.host" + random.nextInt(1000)));
            }
            Collections.shuffle(addresses, random);

            List<SourceAndDestinationAddress> sorted = assertDoesNotThrow(() -> ResultsQueryProcessor.sortForDisplay(addresses));

            // Ordered by the hostname at the start of the sort, so those that were not looked up yet are last
            assertEquals(addresses.size(), sorted.size());
            long withHostname = addresses.stream().filter(a -> !(a instanceof HostnameSetDuringSort)).count();
            for (int i = 0; i < sorted.size(); i++) {
                assertEquals(i >= withHostname, sorted.get(i) instanceof HostnameSetDuringSort);
            }
        }
    }

    @Test
    void detailsLookupIsOnlyQueuedOnce() {
        SourceAndDestinationAddress address = makeAddress(1, null);
        assertTrue(address.markDetailsLookupQueued());
        assertFalse(address.markDetailsLookupQueued());
        address.clearDetailsLookupQueued();
        assertTrue(address.markDetailsLookupQueued());
    }

    @Test
    void detailsLookupQueuedIsNotSaved() {
        SourceAndDestinationAddress address = makeAddress(1, "com.example");
        address.markDetailsLookupQueued();

        String xml = ResultsSaveXmlMapper.getXmlMapper().writeValueAsString(address);
        SourceAndDestinationAddress fromXml = ResultsSaveXmlMapper.getXmlMapper().readValue(xml, SourceAndDestinationAddress.class);

        assertFalse(xml.contains("detailsLookupQueued"));
        assertEquals(address, fromXml);
        assertTrue(fromXml.markDetailsLookupQueued());
    }
}
