/*
MIT License

Copyright (c) 2025-2026 Viru Gajanayake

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

import com.github.vgaj.phd.common.properties.ClientProperties;
import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Uses DHCP from hotspot to map an IP address to a name.
 * <p>
 * Each IP address is only looked up once, as this is called for every source and destination address pair,
 * so a result (including a failure) is kept for the lifetime of the application.
 */
@Component
public class SourceIpToDnsNameLookup {
    private static final String LEASE_FILE_PREFIX = "/var/lib/NetworkManager/dnsmasq-";
    private static final String LEASE_FILE_POSTFIX = ".leases";

    private final MessageInterface messages = Messages.getLogger(this.getClass());
    private final ConcurrentMap<String, String> data = new ConcurrentHashMap<>();

    /**
     * Null if the hotspot NIC is not known
     */
    private final String nameOfLeaseFile;

    public SourceIpToDnsNameLookup() {
        this.nameOfLeaseFile = readNameOfLeaseFile();
    }

    private String readNameOfLeaseFile() {
        Path hotspotNicFile = Path.of(ClientProperties.getHotspotNicPath());
        if (Files.exists(hotspotNicFile)) {
            try {
                String hotspotNic = Files.readString(hotspotNicFile).strip();
                return LEASE_FILE_PREFIX + hotspotNic + LEASE_FILE_POSTFIX;
            } catch (IOException e) {
                messages.addError("Fail to read hotspot NIC", e);
            }
        }
        return null;
    }

    public String lookup(String ipAddress) {
        if (nameOfLeaseFile == null) {
            return null;
        }
        // We only attempt the lookup once and if it fails store this value
        // (a ConcurrentHashMap does not allow null values so a failure is stored as an empty string)
        String name = data.computeIfAbsent(ipAddress, this::readName);
        return name.isEmpty() ? null : name;
    }

    private String readName(String ipAddress) {
        String name = "";
        try (BufferedReader reader = Files.newBufferedReader(Path.of(nameOfLeaseFile))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 4 && parts[2].equals(ipAddress)) {
                    name = parts[3];
                }
            }
        } catch (IOException e) {
            messages.addError("Error reading file " + nameOfLeaseFile + ": " + e.getMessage());
        }
        return name;
    }
}
