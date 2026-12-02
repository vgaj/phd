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

package com.github.vgaj.phd;

import com.github.vgaj.phd.common.util.EpochMinuteUtil;
import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.analysis.RawDataProcessor;
import com.github.vgaj.phd.server.analysis.RawDataProcessorUtil;
import com.github.vgaj.phd.server.lookup.HostToExecutableLookup;
import com.github.vgaj.phd.server.result.*;
import com.github.vgaj.phd.server.score.AnalysisScore;
import com.github.vgaj.phd.server.score.ResultCategorisationImpl;
import com.github.vgaj.phd.server.score.SniIntervalCategorisation;
import com.github.vgaj.phd.server.store.SniDataStore;
import com.github.vgaj.phd.server.store.TrafficDataStore;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for identifying patterns in the interval between TLS connections with the same SNI
 */
public class SniIntervalTests {

    private static final SourceAndDestinationAddress ADDRESS = new SourceAndDestinationAddress(
            (byte) 192, (byte) 168, (byte) 1, (byte) 10, (byte) 93, (byte) 184, (byte) 216, (byte) 34);

    private static final SourceAndDestinationAddress OTHER_ADDRESS = new SourceAndDestinationAddress(
            (byte) 192, (byte) 168, (byte) 1, (byte) 10, (byte) 1, (byte) 1, (byte) 1, (byte) 1);

    //////////////////
    // Interval counts
    //////////////////

    @Test
    void sniIntervalsAreCountedPerSni() {
        Map<String, Map<TransferIntervalMinutes, TransferCount>> result = new RawDataProcessorUtil().getSniIntervalCounts(Map.of(
                "a.example.org", List.of(100L, 110L, 120L, 125L, 135L),
                "b.example.org", List.of(100L, 160L, 220L)), 2);

        assertEquals(2, result.size());
        assertEquals(3, result.get("a.example.org").get(TransferIntervalMinutes.of(10)).getCount());
        assertEquals(1, result.get("a.example.org").get(TransferIntervalMinutes.of(5)).getCount());
        assertEquals(2, result.get("b.example.org").get(TransferIntervalMinutes.of(60)).getCount());
    }

    @Test
    void sniIntervalsAreExactToTheMinute() {
        Map<String, Map<TransferIntervalMinutes, TransferCount>> result = new RawDataProcessorUtil().getSniIntervalCounts(Map.of(
                "a.example.org", List.of(100L, 110L, 121L, 131L)), 2);

        assertEquals(2, result.get("a.example.org").get(TransferIntervalMinutes.of(10)).getCount());
        assertEquals(1, result.get("a.example.org").get(TransferIntervalMinutes.of(11)).getCount());
    }

    @Test
    void sniWithIntervalBelowMinimumIsExcluded() {
        Map<String, Map<TransferIntervalMinutes, TransferCount>> result = new RawDataProcessorUtil().getSniIntervalCounts(Map.of(
                "frequent.example.org", List.of(100L, 110L, 111L, 121L),
                "periodic.example.org", List.of(100L, 110L, 120L)), 2);

        assertFalse(result.containsKey("frequent.example.org"));
        assertTrue(result.containsKey("periodic.example.org"));
    }

    @Test
    void sniSeenOnceIsExcluded() {
        Map<String, Map<TransferIntervalMinutes, TransferCount>> result = new RawDataProcessorUtil().getSniIntervalCounts(Map.of(
                "once.example.org", List.of(100L)), 2);

        assertTrue(result.isEmpty());
    }

    //////////////////
    // Data store
    //////////////////

    @Test
    void storeRecordsEachMinuteOnce() {
        SniDataStore store = new SniDataStore();
        store.addData(ADDRESS, "a.example.org", 100);
        store.addData(ADDRESS, "a.example.org", 100);
        store.addData(ADDRESS, "a.example.org", 110);
        store.addData(ADDRESS, "b.example.org", 105);

        Map<String, List<Long>> data = store.getCopyOfData(ADDRESS);
        assertEquals(List.of(100L, 110L), data.get("a.example.org"));
        assertEquals(List.of(105L), data.get("b.example.org"));
        assertEquals(110L, store.getLatestEpochMinute(ADDRESS));
        assertTrue(store.getCopyOfData(OTHER_ADDRESS).isEmpty());
        assertEquals(0L, store.getLatestEpochMinute(OTHER_ADDRESS));
    }

    @Test
    void storeReturnsAddressesWithRecentData() {
        SniDataStore store = new SniDataStore();
        store.addData(ADDRESS, "a.example.org", 100);
        store.addData(OTHER_ADDRESS, "b.example.org", 200);

        assertEquals(List.of(OTHER_ADDRESS), store.getAddressesWithDataSince(150));
        assertEquals(2, store.getAddressesWithDataSince(100).size());
    }

    @Test
    void storeCapsMinutesPerSni() {
        SniDataStore store = new SniDataStore();
        ReflectionTestUtils.setField(store, "maxMinutesPerSni", 3);
        for (long minute = 1; minute <= 5; minute++) {
            store.addData(ADDRESS, "a.example.org", minute * 10);
        }

        assertEquals(List.of(30L, 40L, 50L), store.getCopyOfData(ADDRESS).get("a.example.org"));
    }

    @Test
    void storeEvictsLeastRecentlySeenSni() {
        SniDataStore store = new SniDataStore();
        ReflectionTestUtils.setField(store, "maxSnisPerAddress", 2);
        store.addData(ADDRESS, "old.example.org", 100);
        store.addData(ADDRESS, "newer.example.org", 200);
        store.addData(ADDRESS, "newest.example.org", 300);

        assertEquals(2, store.getCopyOfData(ADDRESS).size());
        assertFalse(store.getCopyOfData(ADDRESS).containsKey("old.example.org"));
    }

    @Test
    void storeEvictsLeastRecentlySeenAddresses() {
        SniDataStore store = new SniDataStore();
        ReflectionTestUtils.setField(store, "maxAddresses", 10);
        for (int i = 0; i < 11; i++) {
            store.addData(new SourceAndDestinationAddress((byte) 10, (byte) 0, (byte) 0, (byte) i), "a.example.org", 100 + i);
        }

        // Evicts down to 90% of the cap
        assertEquals(9, store.size());
        assertTrue(store.getCopyOfData(new SourceAndDestinationAddress((byte) 10, (byte) 0, (byte) 0, (byte) 0)).isEmpty());
        assertFalse(store.getCopyOfData(new SourceAndDestinationAddress((byte) 10, (byte) 0, (byte) 0, (byte) 10)).isEmpty());
    }

    //////////////////
    // Processing
    //////////////////

    private static RawDataProcessor makeProcessor(TrafficDataStore trafficDataStore, SniDataStore sniDataStore) {
        RawDataProcessor processor = new RawDataProcessor();
        ReflectionTestUtils.setField(processor, "trafficDataStore", trafficDataStore);
        ReflectionTestUtils.setField(processor, "sniDataStore", sniDataStore);
        ReflectionTestUtils.setField(processor, "hostToExecutableLookup", new HostToExecutableLookup());
        ReflectionTestUtils.setField(processor, "minIntervalMinutes", 2);
        return processor;
    }

    @Test
    void sniOnlyDataProducesResult() {
        SniDataStore sniDataStore = new SniDataStore();
        sniDataStore.addData(ADDRESS, "telemetry.example.org", 100);
        sniDataStore.addData(ADDRESS, "telemetry.example.org", 115);
        sniDataStore.addData(ADDRESS, "telemetry.example.org", 130);

        Optional<AnalysisResult> result = makeProcessor(new TrafficDataStore(), sniDataStore).processRawData(ADDRESS);

        assertTrue(result.isPresent());
        assertTrue(result.get().getIntervalCount().isEmpty());
        assertTrue(result.get().getTransferSizeCount().isEmpty());
        assertEquals(1, result.get().getSniIntervalCount().size());
        SniIntervalCount sniInterval = result.get().getSniIntervalCount().get(0);
        assertEquals("telemetry.example.org", sniInterval.getSni());
        assertEquals(15, sniInterval.getInterval().getInterval());
        assertEquals(2, sniInterval.getCount().getCount());
        assertEquals(130L, result.get().getLastSeenEpochMinute());
    }

    @Test
    void sniPatternIsFoundEvenIfByteDataIsFrequent() {
        TrafficDataStore trafficDataStore = new TrafficDataStore();
        // Data every minute so the byte data does not meet the pre-criteria
        for (long minute = 100; minute <= 130; minute++) {
            trafficDataStore.addData(ADDRESS, 50, minute);
        }
        SniDataStore sniDataStore = new SniDataStore();
        sniDataStore.addData(ADDRESS, "telemetry.example.org", 100);
        sniDataStore.addData(ADDRESS, "telemetry.example.org", 110);
        sniDataStore.addData(ADDRESS, "telemetry.example.org", 120);

        Optional<AnalysisResult> result = makeProcessor(trafficDataStore, sniDataStore).processRawData(ADDRESS);

        assertTrue(result.isPresent());
        assertTrue(result.get().getIntervalCount().isEmpty());
        assertEquals(1, result.get().getSniIntervalCount().size());
    }

    @Test
    void noResultWithoutPattern() {
        SniDataStore sniDataStore = new SniDataStore();
        sniDataStore.addData(ADDRESS, "browsing.example.org", 100);
        sniDataStore.addData(ADDRESS, "browsing.example.org", 101);

        assertTrue(makeProcessor(new TrafficDataStore(), sniDataStore).processRawData(ADDRESS).isEmpty());
    }

    //////////////////
    // Categorisation and scoring
    //////////////////

    @Test
    void allIntervalsTheSameForSni() {
        AnalysisResultImpl result = new AnalysisResultImpl();
        result.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(10), TransferCount.of(5));
        result.addSniIntervalCount("b.example.org", TransferIntervalMinutes.of(3), TransferCount.of(1));
        result.addSniIntervalCount("b.example.org", TransferIntervalMinutes.of(7), TransferCount.of(1));
        ResultCategorisationImpl categorisation = new ResultCategorisationImpl(result);

        assertTrue(categorisation.areAllIntervalsTheSameForAnySni_c31());
        // b.example.org has no repeated intervals so is not included
        assertEquals(List.of(new SniIntervalCategorisation("a.example.org", SniIntervalCategorisation.Level.ALL, 10)),
                categorisation.getSniIntervalCategorisations());
        // Byte rules are unaffected
        assertFalse(categorisation.areSomeIntervalsTheSame_c13());
    }

    @Test
    void mostIntervalsTheSameForSni() {
        AnalysisResultImpl result = new AnalysisResultImpl();
        result.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(10), TransferCount.of(9));
        result.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(13), TransferCount.of(1));
        ResultCategorisationImpl categorisation = new ResultCategorisationImpl(result);

        assertFalse(categorisation.areAllIntervalsTheSameForAnySni_c31());
        assertTrue(categorisation.areMostIntervalsTheSameForAnySni_c32());
        assertEquals(List.of(new SniIntervalCategorisation("a.example.org", SniIntervalCategorisation.Level.MOST, 10)),
                categorisation.getSniIntervalCategorisations());
    }

    @Test
    void someIntervalsTheSameForSni() {
        AnalysisResultImpl result = new AnalysisResultImpl();
        result.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(10), TransferCount.of(2));
        result.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(13), TransferCount.of(2));
        ResultCategorisationImpl categorisation = new ResultCategorisationImpl(result);

        assertFalse(categorisation.areAllIntervalsTheSameForAnySni_c31());
        assertFalse(categorisation.areMostIntervalsTheSameForAnySni_c32());
        assertTrue(categorisation.areSomeIntervalsTheSameForAnySni_c33());
        // Same count so the longest interval is used
        assertEquals(List.of(new SniIntervalCategorisation("a.example.org", SniIntervalCategorisation.Level.SOME, 13)),
                categorisation.getSniIntervalCategorisations());
    }

    @Test
    void sniPatternIsScoredAndCurrent() {
        AnalysisResultImpl result = new AnalysisResultImpl();
        result.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(10), TransferCount.of(5));
        result.setLastSeenEpochMinute(EpochMinuteUtil.now() - 1);
        ResultCategorisationImpl categorisation = new ResultCategorisationImpl(result);

        assertTrue(categorisation.isResultCurrent());
        assertEquals(33, new AnalysisScore(categorisation).getScore());
    }

    @Test
    void sniPatternIsNotCurrentWhenOverdue() {
        AnalysisResultImpl result = new AnalysisResultImpl();
        result.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(10), TransferCount.of(5));
        result.setLastSeenEpochMinute(EpochMinuteUtil.now() - 20);

        assertFalse(new ResultCategorisationImpl(result).isResultCurrent());
    }

    //////////////////
    // Merge and persistence
    //////////////////

    @Test
    void sniIntervalsAreMerged() {
        AnalysisResultImpl result1 = new AnalysisResultImpl();
        result1.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(10), TransferCount.of(3));
        result1.addSniIntervalCount("b.example.org", TransferIntervalMinutes.of(10), TransferCount.of(1));
        AnalysisResultImpl result2 = new AnalysisResultImpl();
        result2.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(10), TransferCount.of(4));
        result2.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(20), TransferCount.of(2));

        List<SniIntervalCount> merged = result1.merge(result2).getSniIntervalCount();

        assertEquals(3, merged.size());
        assertEquals(7, find(merged, "a.example.org", 10).getCount().getCount());
        assertEquals(2, find(merged, "a.example.org", 20).getCount().getCount());
        assertEquals(1, find(merged, "b.example.org", 10).getCount().getCount());
    }

    private static SniIntervalCount find(List<SniIntervalCount> list, String sni, int interval) {
        return list.stream()
                .filter(s -> s.getSni().equals(sni) && s.getInterval().getInterval() == interval)
                .findFirst().orElseThrow();
    }

    @Test
    void sniIntervalsRoundTripXml() {
        AnalysisResultImpl result = new AnalysisResultImpl();
        result.addIntervalCount(TransferIntervalMinutes.of(5), TransferCount.of(2));
        result.addSniIntervalCount("a.example.org", TransferIntervalMinutes.of(10), TransferCount.of(3));
        result.addSniIntervalCount("b.example.org", TransferIntervalMinutes.of(20), TransferCount.of(4));

        String xml = ResultsSaveXmlMapper.getXmlMapper().writeValueAsString(result);
        AnalysisResultImpl fromXml = ResultsSaveXmlMapper.getXmlMapper().readValue(xml, AnalysisResultImpl.class);

        assertEquals(1, fromXml.getIntervalCount().size());
        assertEquals(2, fromXml.getSniIntervalCount().size());
        assertEquals("a.example.org", fromXml.getSniIntervalCount().get(0).getSni());
        assertEquals(10, fromXml.getSniIntervalCount().get(0).getInterval().getInterval());
        assertEquals(3, fromXml.getSniIntervalCount().get(0).getCount().getCount());
        assertEquals("b.example.org", fromXml.getSniIntervalCount().get(1).getSni());
    }

    @Test
    void resultsSavedBeforeSniIntervalsCanBeLoaded() {
        // A result as saved by a previous version, without any SNI intervals
        AnalysisResultImpl result = new AnalysisResultImpl();
        result.addIntervalCount(TransferIntervalMinutes.of(5), TransferCount.of(2));
        String xml = ResultsSaveXmlMapper.getXmlMapper().writeValueAsString(result);
        assertFalse(xml.contains("sniIntervals"));

        AnalysisResultImpl fromXml = ResultsSaveXmlMapper.getXmlMapper().readValue(xml, AnalysisResultImpl.class);

        assertEquals(1, fromXml.getIntervalCount().size());
        assertTrue(fromXml.getSniIntervalCount().isEmpty());
        assertTrue(fromXml.merge(new AnalysisResultImpl()).getSniIntervalCount().isEmpty());
    }
}
