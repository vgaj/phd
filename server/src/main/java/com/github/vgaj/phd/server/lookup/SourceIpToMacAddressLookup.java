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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Uses nmap to lookup the MAC address and NIC details.
 * <p>
 * This is called for every source and destination address pair, so each IP address is only looked up once
 * within the time to live and the result (including a failure) is reused. After that it is looked up again,
 * as in hotspot mode an IP address can be given to a different device.
 * Expired entries are removed periodically so that addresses that are no longer seen are not kept forever.
 */
@Component
public class SourceIpToMacAddressLookup {
    private final MessageInterface messages = Messages.getLogger(this.getClass());

    // ConcurrentHashMap does not allow null values, so a failed lookup is stored as this sentinel
    private static final String NOT_FOUND = "";

    private record TimestampedResult(String result, long lookedUpAtMillis) {
    }

    private final ConcurrentMap<String, TimestampedResult> data = new ConcurrentHashMap<>();

    /**
     * How long a result is used for before it is looked up again
     */
    @Value("${phd.host.details.ttl.minutes:60}")
    private long ttlMinutes;

    /**
     * How long a failed lookup is used for before it is looked up again, this is shorter so that a failure is retried sooner
     */
    @Value("${phd.host.details.failed.ttl.minutes:5}")
    private long failedTtlMinutes;

    /**
     * The current time in milliseconds
     */
    private LongSupplier clock = System::currentTimeMillis;

    private boolean isExpired(TimestampedResult entry, long nowMillis) {
        long ttlMillis = TimeUnit.MINUTES.toMillis(NOT_FOUND.equals(entry.result()) ? Math.min(failedTtlMinutes, ttlMinutes) : ttlMinutes);
        return nowMillis - entry.lookedUpAtMillis() >= ttlMillis;
    }

    /**
     * @return the MAC address and NIC details, or null if they could not be determined
     */
    public String lookup(String ipAddress) {
        TimestampedResult entry = data.get(ipAddress);
        String result;
        if (entry != null && !isExpired(entry, clock.getAsLong())) {
            result = entry.result();
        } else {
            // We only attempt the lookup once within the time to live and if it fails store a sentinel value
            try {
                String macAddressString = runNmap(ipAddress);
                result = (macAddressString != null) ? macAddressString : NOT_FOUND;
                data.put(ipAddress, new TimestampedResult(result, clock.getAsLong()));
            } catch (InterruptedException e) {
                // Restore the interrupt flag. This failure is transient so it is not cached.
                Thread.currentThread().interrupt();
                messages.addError("nmap lookup interrupted", e);
                return null;
            } catch (IOException e) {
                messages.addError("nmap failed", e);
                data.put(ipAddress, new TimestampedResult(NOT_FOUND, clock.getAsLong()));
                return null;
            }
        }

        return NOT_FOUND.equals(result) ? null : result;
    }

    /**
     * Remove the entries that have passed their time to live
     */
    @Scheduled(cron = "0 20 * * * *")
    public void removeExpired() {
        long now = clock.getAsLong();
        int before = data.size();
        data.values().removeIf(entry -> isExpired(entry, now));
        messages.addDebug("Removed " + (before - data.size()) + " expired MAC address lookups");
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
