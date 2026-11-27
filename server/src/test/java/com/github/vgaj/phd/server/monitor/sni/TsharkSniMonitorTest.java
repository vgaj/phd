package com.github.vgaj.phd.server.monitor.sni;

import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.address.SourceAndDestinationAddressFactory;
import com.github.vgaj.phd.server.lookup.DestinationSniLookup;
import com.github.vgaj.phd.server.store.SniDataStore;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class TsharkSniMonitorTest {

    private TsharkSniMonitor makeMonitor(String interfaces) {
        TsharkSniMonitor monitor = new TsharkSniMonitor();
        ReflectionTestUtils.setField(monitor, "interfaces", interfaces);
        ReflectionTestUtils.setField(monitor, "tsharkPath", "/usr/bin/tshark");
        ReflectionTestUtils.setField(monitor, "captureFilter", "tcp dst port 443");
        ReflectionTestUtils.setField(monitor, "sessionResetPackets", 1000);
        return monitor;
    }

    @Test
    void interfacesAreParsed() {
        assertEquals(List.of("eth0", "wlan0"), makeMonitor(" eth0, ,wlan0 ").getInterfaceList());
        assertTrue(makeMonitor("").getInterfaceList().isEmpty());
    }

    @Test
    void filterIsBeforeInterfacesSoItAppliesToAll() {
        List<String> command = makeMonitor("eth0,wlan0").buildCommand();
        assertEquals("/usr/bin/tshark", command.get(0));
        int filterIndex = command.indexOf("-f");
        assertEquals("tcp dst port 443", command.get(filterIndex + 1));
        assertTrue(filterIndex < command.indexOf("-i"));
        assertEquals("eth0", command.get(command.indexOf("-i") + 1));
        assertEquals("wlan0", command.get(command.lastIndexOf("-i") + 1));
        assertEquals("1000", command.get(command.indexOf("-M") + 1));
        assertTrue(command.contains("tls.handshake.extensions_server_name"));
    }

    @Test
    void outputLinesPopulateLookup() throws Exception {
        TsharkSniMonitor monitor = makeMonitor("eth0");
        DestinationSniLookup lookup = new DestinationSniLookup();
        ReflectionTestUtils.setField(monitor, "destinationSniLookup", lookup);
        SniDataStore sniDataStore = new SniDataStore();
        ReflectionTestUtils.setField(monitor, "sniDataStore", sniDataStore);
        ReflectionTestUtils.setField(monitor, "addressFactory", new SourceAndDestinationAddressFactory());

        monitor.processLine("203.0.113.5\t93.184.216.34\tsni.example.org");
        monitor.processLine("garbage");

        SourceAndDestinationAddress address = new SourceAndDestinationAddress(
                InetAddress.getByName("203.0.113.5"), InetAddress.getByName("93.184.216.34"));
        assertEquals("sni.example.org", lookup.getSniForAddress(address));
        assertEquals(1, sniDataStore.getCopyOfData(address).get("sni.example.org").size());
    }
}
