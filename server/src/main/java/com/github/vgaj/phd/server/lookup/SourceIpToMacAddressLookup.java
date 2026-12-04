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

import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Uses nmap to lookup the MAC address and NIC details.
 * <p>
 * Each IP address is only looked up once, as this is called for every source and destination address pair,
 * so a result (including a failure) is kept for the lifetime of the application.
 */
@Component
public class SourceIpToMacAddressLookup {
    private final MessageInterface messages = Messages.getLogger(this.getClass());

    // ConcurrentHashMap does not allow null values, so a failed lookup is stored as this sentinel
    private static final String NOT_FOUND = "";

    private final ConcurrentMap<String, String> data = new ConcurrentHashMap<>();

    /**
     * @return the MAC address and NIC details, or null if they could not be determined
     */
    public String lookup(String ipAddress) {
        String result = data.get(ipAddress);
        if (result == null) {
            // We only attempt the lookup once and if it fails store a sentinel value
            try {
                String macAddressString = runNmap(ipAddress);
                result = (macAddressString != null) ? macAddressString : NOT_FOUND;
                data.put(ipAddress, result);
            } catch (InterruptedException e) {
                // Restore the interrupt flag. This failure is transient so it is not cached.
                Thread.currentThread().interrupt();
                messages.addError("nmap lookup interrupted", e);
                return null;
            } catch (IOException e) {
                messages.addError("nmap failed", e);
                data.put(ipAddress, NOT_FOUND);
                return null;
            }
        }

        return NOT_FOUND.equals(result) ? null : result;
    }

    private String runNmap(String ipAddress) throws IOException, InterruptedException {
        String[] command = {"/usr/bin/nmap", "-sn", ipAddress};
        ProcessBuilder processBuilder = new ProcessBuilder(command);
        // Merge stderr into stdout so a single reader drains both and the process cannot block on a full pipe
        processBuilder.redirectErrorStream(true);
        Process process = processBuilder.start();

        String macAddressString = null;
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Example: MAC Address: A1:B2:C3:D4:E5:F6 (Tp-link Technologies)
                if (line.startsWith("MAC Address:")) {
                    int startIndex = line.indexOf(':') + 2;
                    if (line.length() > startIndex) {
                        macAddressString = line.substring(startIndex);
                    }
                }
                sb.append(line).append('\n');
            }

            // Wait for process to finish
            int exitCode = process.waitFor();
            if (macAddressString == null) {
                messages.addError("nmap exited with code: " + exitCode);
                messages.addError(sb.toString());
            }
        } finally {
            process.destroy();
        }
        return macAddressString;
    }
}
