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

package com.github.vgaj.phd.server.query;

import com.github.vgaj.phd.common.query.DisplayContent;
import com.github.vgaj.phd.common.query.DisplayResult;
import com.github.vgaj.phd.common.query.DisplayResultLine;
import com.github.vgaj.phd.common.util.EpochMinuteUtil;
import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.analysis.AnalysisCache;
import com.github.vgaj.phd.server.data.DataForAddress;
import com.github.vgaj.phd.server.lookup.DestinationSniLookup;
import com.github.vgaj.phd.server.lookup.HostDetailsLookup;
import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;
import com.github.vgaj.phd.server.result.AnalysisResult;
import com.github.vgaj.phd.server.score.AnalysisScore;
import com.github.vgaj.phd.server.score.ResultCategorisation;
import com.github.vgaj.phd.server.score.ResultCategorisationImpl;
import com.github.vgaj.phd.server.store.TrafficDataStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.*;
import java.util.stream.Collectors;

/**
 * This class is responsible for generating the model of the analysis results 
 * which can be sent to the user interface applications (web or cli) where it
 * is formatted to display to the user
 */
@Component
public class ResultsQueryProcessor {
    @Autowired
    private TrafficDataStore trafficDataStore;

    private final MessageInterface messages = Messages.getLogger(this.getClass());

    @Autowired
    private AnalysisCache analyserCache;

    @Autowired
    private DestinationSniLookup destinationSniLookup;

    @Autowired
    private HostDetailsLookup hostDetailsLookup;

    @Value("${phd.display.maximum.data.for.host}")
    private Integer maxDataToShowForHost;

    /**
     * An address with the hostname that it had when the sort started
     */
    private record DisplaySortKey(String reverseHostname, SourceAndDestinationAddress address) {
    }

    /**
     * Order by the reversed destination hostname, with addresses that have not been looked up yet last.
     * This must be a consistent ordering (e.g. not treat an address without a hostname as equal to
     * everything) otherwise sorting can fail with "Comparison method violates its general contract".
     */
    private static final Comparator<DisplaySortKey> DISPLAY_ORDER =
            Comparator.comparing(DisplaySortKey::reverseHostname, Comparator.nullsLast(Comparator.<String>naturalOrder()))
                    .thenComparing(DisplaySortKey::address); // defaulting to SourceAndDestinationAddress.compareTo

    /**
     * Sort the addresses in display order.
     * The hostnames can be updated by other threads (e.g. another query or a save) so they can change during the
     * sort. Each hostname is therefore read once before sorting, otherwise a change part way through could make
     * the ordering inconsistent.
     */
    public static List<SourceAndDestinationAddress> sortForDisplay(List<SourceAndDestinationAddress> addresses) {
        return addresses.stream()
                .map(address -> new DisplaySortKey(address.getReverseDestinationHostname(), address))
                .sorted(DISPLAY_ORDER)
                .map(DisplaySortKey::address)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Generate the content for the main page
     */
    public DisplayContent getDisplayContent() {
        ArrayList<DisplayResult> results = new ArrayList<>();

        // The addresses, with any newly looked up hostnames applied before sorting by them
        List<SourceAndDestinationAddress> addresses = analyserCache.getAddresses();
        addresses.forEach(hostDetailsLookup::updateAddress);
        addresses = sortForDisplay(addresses);

        addresses.forEach(address ->
        {
            Optional<AnalysisResult> resultFromCache = analyserCache.getResult(address);
            if (resultFromCache.isPresent()) {
                AnalysisResult result = resultFromCache.get();
                ResultCategorisation resultCategorisation = new ResultCategorisationImpl(result);

                int totalBytes = 0;
                int totalTimes = 0;
                DataForAddress currentDataForAddress = trafficDataStore.getDataForAddress(address);
                if (currentDataForAddress != null) {
                    totalBytes = currentDataForAddress.getTotalBytes();
                    totalTimes = currentDataForAddress.getMinuteBlockCount();
                }

                int score = (new AnalysisScore(resultCategorisation)).getScore();
                ArrayList<DisplayResultLine> resultLines = new ArrayList<>();
                ArrayList<String> intervalSubMessages = new ArrayList<>();
                result.getIntervalCount().forEach(r ->
                        intervalSubMessages.add(r.getKey() + " min, " + r.getValue() + " times"));
                ArrayList<String> sizeSubMessages = new ArrayList<>();
                result.getTransferSizeCount().forEach(r ->
                        sizeSubMessages.add(r.getKey() + " bytes, " + r.getValue() + " times"));
                if (resultCategorisation.areAllIntervalsTheSame_c11()) {
                    resultLines.add(new DisplayResultLine("all intervals are " + resultCategorisation.getMostCommonInterval().orElse(0) + " minutes", new String[0]));
                } else if (resultCategorisation.areMostIntervalsTheSame_c12()) {
                    resultLines.add(new DisplayResultLine("most intervals are " + resultCategorisation.getMostCommonInterval().orElse(0) + " minutes", intervalSubMessages.toArray(new String[0])));
                } else if (resultCategorisation.areSomeIntervalsTheSame_c13()) {
                    DisplayResultLine resultLine = new DisplayResultLine("some intervals are the same", intervalSubMessages.toArray(new String[0]));
                    resultLines.add(resultLine);
                }
                if (resultCategorisation.areAllTransfersTheSameSize_c21()) {
                    resultLines.add(new DisplayResultLine("all transfers are " + resultCategorisation.getMostCommonSize().orElse(0) + " bytes", new String[0]));
                } else if (resultCategorisation.areMostTransfersTheSameSize_c22()) {
                    resultLines.add(new DisplayResultLine("most transfers are " + resultCategorisation.getMostCommonSize().orElse(0) + " bytes", sizeSubMessages.toArray(new String[0])));
                } else if (resultCategorisation.areSomeTransfersTheSameSize_c23()) {
                    DisplayResultLine resultLine = new DisplayResultLine("some data sizes are repeated", sizeSubMessages.toArray(new String[0]));
                    resultLines.add(resultLine);
                }
                resultCategorisation.getSniIntervalCategorisations().forEach(sniCategorisation -> {
                    String sni = sniCategorisation.sni();
                    String[] sniIntervalSubMessages = result.getSniIntervalCount().stream()
                            .filter(r -> r.getSni().equals(sni))
                            .map(r -> r.getInterval() + " min, " + r.getCount() + " times")
                            .toArray(String[]::new);
                    resultLines.add(switch (sniCategorisation.level()) {
                        case ALL -> new DisplayResultLine("all intervals for SNI " + sni + " are " + sniCategorisation.mostCommonInterval() + " minutes", new String[0]);
                        case MOST -> new DisplayResultLine("most intervals for SNI " + sni + " are " + sniCategorisation.mostCommonInterval() + " minutes", sniIntervalSubMessages);
                        case SOME -> new DisplayResultLine("some intervals for SNI " + sni + " are the same", sniIntervalSubMessages);
                    });
                });

                if (score > 0) {
                    destinationSniLookup.updateAddress(address);
                    DisplayResult displayResult = new DisplayResult(
                            address.getDesinationHostString(),
                            address.getDestinationSni(),
                            address.getDesinationAddressString(),
                            address.getSourceAddressString(),
                            address.getSourceAddressExtraDetails(),
                            result.getProbableExecutable(),
                            totalBytes,
                            totalTimes,
                            score,
                            resultCategorisation.isResultCurrent(),
                            result.getLastSeenEpochMinute(),
                            resultLines.toArray(new DisplayResultLine[0]));
                    results.add(displayResult);
                }

            }
        });

        // The messages
        ArrayList<String> messages = new ArrayList<>();
        messages.addAll(Messages.getMessages());

        return new DisplayContent(results.toArray(new DisplayResult[0]), messages.toArray(new String[0]));
    }

    /**
     * Generate the data for a given address
     */
    public ArrayList<String> getData(InetAddress source, InetAddress destination) {
        ArrayList<String> results = new ArrayList<>();
        DataForAddress dataForAddress = trafficDataStore.getDataForAddress(new SourceAndDestinationAddress(source, destination));
        if (dataForAddress != null) {
            var data = dataForAddress.getByteCountPerMinute().entrySet();
            int dataLength = data.size();
            data.stream()
                    .sorted(Comparator.comparing(e -> e.getKey()))
                    .skip(maxDataToShowForHost < dataLength ? dataLength - maxDataToShowForHost : 0)
                    .limit(maxDataToShowForHost)
                    .map(e -> EpochMinuteUtil.toString(e.getKey()) + " : " + e.getValue() + " bytes")
                    .forEach(results::add);
        }
        return results;
    }
}
