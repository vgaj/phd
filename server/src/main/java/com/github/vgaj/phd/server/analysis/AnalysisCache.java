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

package com.github.vgaj.phd.server.analysis;

import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;
import com.github.vgaj.phd.server.result.AnalysisResult;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Component
public class AnalysisCache {
    private final MessageInterface messages = Messages.getLogger(this.getClass());

    private final ConcurrentMap<SourceAndDestinationAddress, AnalysisResult> currentResults = new ConcurrentHashMap<>();
    private final ConcurrentMap<SourceAndDestinationAddress, AnalysisResult> previousResults = new ConcurrentHashMap<>();

    /**
     * The instances of the addresses that the previous results were loaded with, which have the display details
     * (e.g. hostname) that were saved
     */
    private final ConcurrentMap<SourceAndDestinationAddress, SourceAndDestinationAddress> previousAddresses = new ConcurrentHashMap<>();

    public void putCurrentResult(SourceAndDestinationAddress address, AnalysisResult result) {
        if (!currentResults.containsKey(address)) {
            // This instance will be the one that is displayed and saved, so until its details have been looked up
            // it uses those that were saved, otherwise they would not be displayed and would be lost on the next save
            SourceAndDestinationAddress previousAddress = previousAddresses.get(address);
            if (previousAddress != null && previousAddress != address) {
                address.copyMissingDisplayDetailsFrom(previousAddress);
            }
        }
        if (currentResults.put(address, result) != null) {
            messages.addDebug("Updating analysis result for " + address.getSourceAndDestinationAddressString());
        } else {
            messages.addDebug("Adding analysis result for " + address.getSourceAndDestinationAddressString());
        }
    }

    public void removeCurrentResult(SourceAndDestinationAddress address) {
        if (currentResults.remove(address) != null) {
            messages.addDebug("Removing analysis result for " + address.getSourceAndDestinationAddressString());
        }
    }

    public void putPreviousResult(SourceAndDestinationAddress address, AnalysisResult result) {
        previousResults.put(address, result);
        previousAddresses.put(address, address);
    }

    public Optional<AnalysisResult> getResult(SourceAndDestinationAddress address) {
        AnalysisResult currentResult = currentResults.get(address);
        AnalysisResult previousResult = previousResults.get(address);
        if (currentResult != null && previousResult != null) {
            return Optional.of(currentResult.merge(previousResult));
        } else {
            return Optional.ofNullable((currentResult != null) ? currentResult : previousResult);
        }
    }

    public List<SourceAndDestinationAddress> getAddresses() {
        ArrayList<SourceAndDestinationAddress> addresses = new ArrayList<>(2 * (currentResults.keySet().size() + previousResults.keySet().size()));
        currentResults.keySet().forEach(address -> addresses.add(address));
        previousResults.keySet().forEach(address -> {
            if (!addresses.contains(address)) addresses.add(address);
        });
        return addresses;
    }

}
