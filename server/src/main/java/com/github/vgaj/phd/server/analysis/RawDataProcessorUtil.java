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

import com.github.vgaj.phd.server.result.TransferCount;
import com.github.vgaj.phd.server.result.TransferIntervalMinutes;
import com.github.vgaj.phd.server.result.TransferSizeBytes;
import com.github.vgaj.phd.server.data.TransferTimestamp;

import java.util.*;
import java.util.stream.Collectors;

public class RawDataProcessorUtil {
    /**
     * Helper to get a map of interval (minutes) to list to lengths of data at this interval
     *
     * @param dataForAddress Raw data for the destination
     */
    public Map<TransferIntervalMinutes, List<TransferSizeBytes>> getIntervalsBetweenData(
            List<Map.Entry<TransferTimestamp, TransferSizeBytes>> dataForAddress) {
        Map<TransferIntervalMinutes, List<TransferSizeBytes>> results = new HashMap<>();

        Collections.sort(dataForAddress, new Comparator<Map.Entry<TransferTimestamp, TransferSizeBytes>>() {
            @Override
            public int compare(Map.Entry<TransferTimestamp, TransferSizeBytes> e1, Map.Entry<TransferTimestamp, TransferSizeBytes> e2) {
                return e1.getKey().compareTo(e2.getKey());
            }
        });

        Optional<TransferTimestamp> lastRequest = Optional.empty();
        for (var e : dataForAddress) {
            if (lastRequest.isPresent()) {
                TransferIntervalMinutes interval = (e.getKey().subtract(lastRequest.get()));
                results.putIfAbsent(interval, new ArrayList<>());
                results.get(interval).add(e.getValue());
            }
            lastRequest = Optional.of(e.getKey());
        }
        return results;
    }

    /**
     * Get a map of data length to number of transfers of that length
     *
     * @param dataSizes Raw data - data sizes sent to the destination
     */
    public Map<TransferSizeBytes, TransferCount> getDataSizeFrequencies(List<TransferSizeBytes> dataSizes) {
        Map<TransferSizeBytes, TransferCount> result = new HashMap<>();
        Map<TransferSizeBytes, Long> tempResult = dataSizes.stream().map(s -> s.getSize())
                .collect(Collectors.groupingBy(s -> new TransferSizeBytes(s), Collectors.counting()));
        tempResult.entrySet().forEach(e -> result.put(e.getKey(), TransferCount.of(e.getValue().intValue())));
        return result;
    }

    /**
     * Helper to get, for each SNI, a map of interval (minutes) to number of times that interval was seen
     * between consecutive connections with that SNI.
     * Only SNIs where every interval is at least the minimum interval are included, which excludes SNIs
     * that are connected to frequently (e.g. web browsing). SNIs that were only seen once have no intervals
     * so are also excluded.
     *
     * @param minutesForSni      Raw data - SNI -> epoch minutes that the SNI was seen at
     * @param minIntervalMinutes The minimum interval between connections that is of interest
     */
    public Map<String, Map<TransferIntervalMinutes, TransferCount>> getSniIntervalCounts(
            Map<String, List<Long>> minutesForSni, int minIntervalMinutes) {
        Map<String, Map<TransferIntervalMinutes, TransferCount>> results = new TreeMap<>();
        minutesForSni.forEach((sni, minutes) -> {
            List<Long> sortedMinutes = minutes.stream().distinct().sorted().toList();
            Map<TransferIntervalMinutes, TransferCount> intervalCounts = new TreeMap<>(
                    Comparator.comparingInt(TransferIntervalMinutes::getInterval));
            boolean allIntervalsAboveMinimum = true;
            for (int i = 1; i < sortedMinutes.size(); i++) {
                int interval = (int) (sortedMinutes.get(i) - sortedMinutes.get(i - 1));
                if (interval < minIntervalMinutes) {
                    allIntervalsAboveMinimum = false;
                    break;
                }
                intervalCounts.merge(TransferIntervalMinutes.of(interval), TransferCount.of(1), TransferCount::merge);
            }
            if (allIntervalsAboveMinimum && !intervalCounts.isEmpty()) {
                results.put(sni, intervalCounts);
            }
        });
        return results;
    }

    public Map<TransferSizeBytes, TransferCount> getDataSizeFrequenciesFromRaw(List<Map.Entry<TransferTimestamp, TransferSizeBytes>> dataForAddress) {
        return getDataSizeFrequencies(dataForAddress.stream().map(e -> e.getValue()).collect(Collectors.toList()));
    }

}
