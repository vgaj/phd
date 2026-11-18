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


package com.github.vgaj.phd.server.monitor.sni;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A TLS Server Name Indication observed in a ClientHello sent from a source to a destination address
 */
public record SniObservation(InetAddress source, InetAddress destination, String sni) {

    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");

    // Only allow characters valid in a hostname (plus wildcard and underscore which are seen in practice).
    // This prevents arbitrary content from the network (e.g. terminal escape sequences) being displayed.
    private static final Pattern VALID_SNI = Pattern.compile("^[A-Za-z0-9*_.-]{1,253}$");

    /**
     * Parse a line of output from tshark in the form: ip.src TAB ip.dst TAB tls.handshake.extensions_server_name
     */
    public static Optional<SniObservation> parse(String line) {
        if (line == null) {
            return Optional.empty();
        }
        String[] fields = line.split("\t");
        if (fields.length != 3) {
            return Optional.empty();
        }
        Optional<InetAddress> source = parseIpv4(lastValue(fields[0]));
        Optional<InetAddress> destination = parseIpv4(lastValue(fields[1]));
        String sni = firstValue(fields[2]);
        if (source.isEmpty() || destination.isEmpty() || !VALID_SNI.matcher(sni).matches()) {
            return Optional.empty();
        }
        return Optional.of(new SniObservation(source.get(), destination.get(), sni.toLowerCase()));
    }

    /**
     * Where there are multiple IP headers (e.g. tunnelled traffic) the innermost is the last
     */
    private static String lastValue(String field) {
        String[] values = field.strip().split(",");
        return values[values.length - 1].strip();
    }

    private static String firstValue(String field) {
        return field.strip().split(",")[0].strip();
    }

    private static Optional<InetAddress> parseIpv4(String value) {
        var matcher = IPV4.matcher(value);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        byte[] octets = new byte[4];
        for (int i = 0; i < 4; i++) {
            int octet = Integer.parseInt(matcher.group(i + 1));
            if (octet > 255) {
                return Optional.empty();
            }
            octets[i] = (byte) octet;
        }
        try {
            // Does not perform a DNS lookup when given the raw bytes
            return Optional.of(InetAddress.getByAddress(octets));
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }
}
