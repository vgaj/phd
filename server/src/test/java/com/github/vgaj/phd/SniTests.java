package com.github.vgaj.phd;

import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.lookup.DestinationSniLookup;
import com.github.vgaj.phd.server.monitor.sni.SniObservation;
import com.github.vgaj.phd.server.result.ResultsSaveXmlMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;

public class SniTests {

    @Test
    void parseValidLine() throws UnknownHostException {
        Optional<SniObservation> result = SniObservation.parse("192.168.1.10\t93.184.216.34\tWWW.Example.org");
        assertTrue(result.isPresent());
        assertEquals(InetAddress.getByName("192.168.1.10"), result.get().source());
        assertEquals(InetAddress.getByName("93.184.216.34"), result.get().destination());
        assertEquals("www.example.org", result.get().sni());
    }

    @Test
    void parseTunnelledUsesInnerAddresses() throws UnknownHostException {
        Optional<SniObservation> result = SniObservation.parse("10.0.0.1,192.168.1.10\t10.0.0.2,93.184.216.34\texample.org");
        assertTrue(result.isPresent());
        assertEquals(InetAddress.getByName("192.168.1.10"), result.get().source());
        assertEquals(InetAddress.getByName("93.184.216.34"), result.get().destination());
    }

    @Test
    void parseInvalidLines() {
        assertTrue(SniObservation.parse(null).isEmpty());
        assertTrue(SniObservation.parse("").isEmpty());
        assertTrue(SniObservation.parse("192.168.1.10\t93.184.216.34").isEmpty());
        assertTrue(SniObservation.parse("192.168.1.10\t93.184.216.34\t").isEmpty());
        assertTrue(SniObservation.parse("192.168.1.256\t93.184.216.34\texample.org").isEmpty());
        assertTrue(SniObservation.parse("fe80::1\t93.184.216.34\texample.org").isEmpty());
        // Hostnames must not be accepted for the address (would trigger a DNS lookup)
        assertTrue(SniObservation.parse("localhost\t93.184.216.34\texample.org").isEmpty());
        // Content that could be harmful when displayed
        assertTrue(SniObservation.parse("192.168.1.10\t93.184.216.34\tevil\u001b[2J.com").isEmpty());
        assertTrue(SniObservation.parse("192.168.1.10\t93.184.216.34\t<script>").isEmpty());
        assertTrue(SniObservation.parse("192.168.1.10\t93.184.216.34\t" + "a".repeat(254)).isEmpty());
    }

    @Test
    void lookupUpdatesAddress() throws UnknownHostException {
        DestinationSniLookup lookup = new DestinationSniLookup();
        InetAddress src = InetAddress.getByName("192.168.1.10");
        InetAddress dst = InetAddress.getByName("93.184.216.34");

        // A different instance of an equal address is used for display
        SourceAndDestinationAddress displayed = new SourceAndDestinationAddress(src, dst);
        lookup.updateAddress(displayed);
        assertNull(displayed.getDestinationSni());

        lookup.addData(new SourceAndDestinationAddress(src, dst), "first.example.org");
        lookup.addData(new SourceAndDestinationAddress(src, dst), "last.example.org");
        lookup.updateAddress(displayed);
        assertEquals("last.example.org", displayed.getDestinationSni());

        // Not applied to a different source
        SourceAndDestinationAddress other = new SourceAndDestinationAddress(InetAddress.getByName("192.168.1.11"), dst);
        lookup.updateAddress(other);
        assertNull(other.getDestinationSni());
    }

    @Test
    void oldLookupEntriesAreRemoved() throws UnknownHostException {
        DestinationSniLookup lookup = new DestinationSniLookup();
        AtomicLong now = new AtomicLong(0);
        ReflectionTestUtils.setField(lookup, "clock", (LongSupplier) now::get);
        ReflectionTestUtils.setField(lookup, "maxAgeMinutes", 10L);

        SourceAndDestinationAddress oldAddress = new SourceAndDestinationAddress(InetAddress.getByName("93.184.216.34"));
        SourceAndDestinationAddress newAddress = new SourceAndDestinationAddress(InetAddress.getByName("93.184.216.35"));
        lookup.addData(oldAddress, "old.example.org");
        now.set(TimeUnit.MINUTES.toMillis(5));
        lookup.addData(newAddress, "new.example.org");

        now.set(TimeUnit.MINUTES.toMillis(11));
        // Age is only used for managing the size, so an old entry is still returned until it is removed
        assertEquals("old.example.org", lookup.getSniForAddress(oldAddress));

        lookup.removeExpired();
        assertEquals(1, lookup.size());
        assertNull(lookup.getSniForAddress(oldAddress));
        assertEquals("new.example.org", lookup.getSniForAddress(newAddress));
    }

    @Test
    void lookupSizeIsCapped() throws UnknownHostException {
        DestinationSniLookup lookup = new DestinationSniLookup();
        AtomicLong now = new AtomicLong(0);
        ReflectionTestUtils.setField(lookup, "clock", (LongSupplier) now::get);
        ReflectionTestUtils.setField(lookup, "maxEntries", 10);

        for (int i = 0; i < 25; i++) {
            now.incrementAndGet();
            lookup.addData(new SourceAndDestinationAddress(InetAddress.getByAddress(new byte[]{10, 0, 0, (byte) i})), "host" + i + ".example.org");
            assertTrue(lookup.size() <= 10);
        }

        // The most recently seen is kept and the least recently seen is evicted
        assertEquals("host24.example.org", lookup.getSniForAddress(new SourceAndDestinationAddress(InetAddress.getByAddress(new byte[]{10, 0, 0, 24}))));
        assertNull(lookup.getSniForAddress(new SourceAndDestinationAddress(InetAddress.getByAddress(new byte[]{10, 0, 0, 0}))));
    }

    @Test
    void sniIsSavedWithAddress()throws UnknownHostException {
        SourceAndDestinationAddress address = new SourceAndDestinationAddress(InetAddress.getByName("93.184.216.34"));
        address.setDestinationSni("example.org");

        String xml = ResultsSaveXmlMapper.getXmlMapper().writeValueAsString(address);
        SourceAndDestinationAddress fromXml = ResultsSaveXmlMapper.getXmlMapper().readValue(xml, SourceAndDestinationAddress.class);

        assertEquals("example.org", fromXml.getDestinationSni());
        assertEquals(address, fromXml);
    }

    @Test
    void addressWithoutSniLoadsFromOldXml() throws UnknownHostException {
        SourceAndDestinationAddress address = new SourceAndDestinationAddress(InetAddress.getByName("93.184.216.34"));
        String xml = ResultsSaveXmlMapper.getXmlMapper().writeValueAsString(address)
                .replaceAll("<destinationSni[^>]*/>|<destinationSni>.*?</destinationSni>", "");
        assertFalse(xml.contains("destinationSni"));
        SourceAndDestinationAddress fromXml = ResultsSaveXmlMapper.getXmlMapper().readValue(xml, SourceAndDestinationAddress.class);
        assertNull(fromXml.getDestinationSni());
    }
}
