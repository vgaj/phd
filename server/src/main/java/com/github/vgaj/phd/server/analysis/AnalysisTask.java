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

import com.github.vgaj.phd.common.util.EpochMinuteUtil;
import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;
import com.github.vgaj.phd.server.result.AnalysisResult;
import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.store.SniDataStore;
import com.github.vgaj.phd.server.store.TrafficDataStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

@Component
public class AnalysisTask {
    private final MessageInterface messages = Messages.getLogger(this.getClass());
    @Autowired
    private AnalysisCache analysisCache;
    @Autowired
    private TrafficDataStore trafficDataStore;
    @Autowired
    private SniDataStore sniDataStore;
    @Autowired
    private RawDataProcessorInterface analyser;

    // 40th second of every minute
    @Scheduled(cron = "40 * * * * *")
    public void processRawData() {
        long start = System.currentTimeMillis();

        // Only process new data
        long epochMinuteReference = EpochMinuteUtil.now() - 1;

        // Addresses from the traffic data store are added first as those are the instances
        // that have had the hostname and other display details looked up
        Set<SourceAndDestinationAddress> addresses = new LinkedHashSet<>(trafficDataStore.getAddressesWithDataSince(epochMinuteReference));
        addresses.addAll(sniDataStore.getAddressesWithDataSince(epochMinuteReference));

        addresses.forEach(address -> {
            Optional<AnalysisResult> result = analyser.processRawData(address);
            if (result.isPresent()) {
                // Addresses from the SNI data store will not have had the display details looked up.
                // This does nothing if the lookup has already been queued for this instance.
                trafficDataStore.queueHostDetailsLookup(address);
                analysisCache.putCurrentResult(address, result.get());
            } else {
                analysisCache.removeCurrentResult(address);
            }
        });
        messages.addDebug("Total time (ms) to analyse: " + (System.currentTimeMillis() - start));
    }
}
