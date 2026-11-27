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

package com.github.vgaj.phd.server.score;

import com.github.vgaj.phd.common.util.EpochMinuteUtil;
import com.github.vgaj.phd.common.util.Pair;
import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;
import com.github.vgaj.phd.server.result.AnalysisResult;
import com.github.vgaj.phd.server.result.SniIntervalCount;
import com.github.vgaj.phd.server.result.TransferCount;
import com.github.vgaj.phd.server.result.TransferIntervalMinutes;
import com.github.vgaj.phd.server.result.TransferSizeBytes;
import org.springframework.beans.factory.annotation.Value;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

public class ResultCategorisationImpl implements ResultCategorisation {
    private final MessageInterface messages = Messages.getLogger(this.getClass());

    /**
     * The minimum number of pairs of transmissions at an interval that is of interest
     */
    @Value("${phd.minimum.count.at.interval}")
    private final Integer minCountAtInterval = 2;

    /**
     * The minimum number of transmissions of the same size that are considered interesting
     */
    @Value("${phd.minimum.count.of.size}")
    private final Integer minCountOfSameSize = 2;

    /**
     * If this percentage of intervals are the same then most are considered to be the same
     */
    @Value("${phd.percent.interval.same.for.most}")
    private final Integer percentageOfIntervalsNeededForMostToBeSame = 80;

    /**
     * If this percentage of sizes are the same then most are considered to be the same
     */
    @Value("${phd.percent.size.same.for.most}")
    private final Integer percentageOfSizesNeededForMostToBeSame = 80;

    private final AnalysisResult result;

    public ResultCategorisationImpl(AnalysisResult result) {
        this.result = result;
    }

    ////////////////////
    /// Interval Rules
    ////////////////////

    @Override
    public boolean areAllIntervalsTheSame_c11() {
        return result.getIntervalCount().size() == 1 &&
                result.getIntervalCount().get(0).getValue().getCount() >= minCountAtInterval;
    }

    @Override
    public boolean areMostIntervalsTheSame_c12() {
        int totalCount = result.getIntervalCount().stream().mapToInt(pair -> pair.getValue().getCount()).sum();
        Optional<Integer> countForMostCommonInterval = getCountForMostCommonInterval();

        if (totalCount > 0 && countForMostCommonInterval.isPresent()) {
            // Check if 80% are the same interval - note 80% is based on observations
            return ((double) countForMostCommonInterval.get() / totalCount) > ((double) percentageOfIntervalsNeededForMostToBeSame / 100);
        }
        return false;
    }

    @Override
    public boolean areSomeIntervalsTheSame_c13() {
        return getRepeatedTransferIntervalsStream().findAny().isPresent();
    }

    private Stream<Pair<TransferIntervalMinutes, TransferCount>> getRepeatedTransferIntervalsStream() {
        return result.getIntervalCount().stream().filter(pair -> pair.getValue().getCount() >= minCountAtInterval);
    }

    /////////////////
    /// Size Rules
    /////////////////

    @Override
    public boolean areAllTransfersTheSameSize_c21() {
        return result.getTransferSizeCount().size() == 1 &&
                result.getTransferSizeCount().get(0).getValue().getCount() >= minCountOfSameSize;
    }

    @Override
    public boolean areMostTransfersTheSameSize_c22() {
        int totalCount = result.getTransferSizeCount().stream().mapToInt(pair -> pair.getValue().getCount()).sum();
        Optional<Integer> countForMostCommonSize = getCountForMostCommonSize();
        if (totalCount > 0 && countForMostCommonSize.isPresent()) {
            // Check if 80% are the same size - note 80% is based on observations
            return ((double) countForMostCommonSize.get() / totalCount) > ((double) percentageOfSizesNeededForMostToBeSame / 100);
        }
        return false;
    }

    @Override
    public boolean areSomeTransfersTheSameSize_c23() {
        return getRepeatedTransferSizeStream().count() > 0;
    }

    private Stream<Pair<TransferSizeBytes, TransferCount>> getRepeatedTransferSizeStream() {
        return result.getTransferSizeCount().stream().filter(pair -> pair.getValue().getCount() >= minCountOfSameSize);
    }

    /////////////////
    /// SNI Interval Rules
    /// The interval rules are applied to the intervals for each SNI separately,
    /// and the rule is met if it is met for any of the SNIs
    /////////////////

    @Override
    public boolean areAllIntervalsTheSameForAnySni_c31() {
        return getSnis().stream().anyMatch(this::areAllIntervalsTheSameForSni);
    }

    @Override
    public boolean areMostIntervalsTheSameForAnySni_c32() {
        return getSnis().stream().anyMatch(this::areMostIntervalsTheSameForSni);
    }

    @Override
    public boolean areSomeIntervalsTheSameForAnySni_c33() {
        return getSnis().stream().anyMatch(this::areSomeIntervalsTheSameForSni);
    }

    @Override
    public List<SniIntervalCategorisation> getSniIntervalCategorisations() {
        return getSnis().stream()
                .filter(this::areSomeIntervalsTheSameForSni)
                .map(sni -> new SniIntervalCategorisation(sni, getLevelForSni(sni), getMostCommonIntervalForSni(sni).orElse(0)))
                .toList();
    }

    private SniIntervalCategorisation.Level getLevelForSni(String sni) {
        if (areAllIntervalsTheSameForSni(sni)) {
            return SniIntervalCategorisation.Level.ALL;
        } else if (areMostIntervalsTheSameForSni(sni)) {
            return SniIntervalCategorisation.Level.MOST;
        } else {
            return SniIntervalCategorisation.Level.SOME;
        }
    }

    private boolean areAllIntervalsTheSameForSni(String sni) {
        List<SniIntervalCount> intervalsForSni = getIntervalsForSni(sni);
        return intervalsForSni.size() == 1 &&
                intervalsForSni.get(0).getCount().getCount() >= minCountAtInterval;
    }

    private boolean areMostIntervalsTheSameForSni(String sni) {
        int totalCount = getIntervalsForSni(sni).stream().mapToInt(s -> s.getCount().getCount()).sum();
        Optional<Integer> countForMostCommonInterval = getSniIntervalsSorted(sni).map(s -> s.getCount().getCount()).findFirst();
        if (totalCount > 0 && countForMostCommonInterval.isPresent()) {
            return ((double) countForMostCommonInterval.get() / totalCount) > ((double) percentageOfIntervalsNeededForMostToBeSame / 100);
        }
        return false;
    }

    private boolean areSomeIntervalsTheSameForSni(String sni) {
        return getRepeatedSniIntervalsStream(sni).findAny().isPresent();
    }

    private Optional<Integer> getMostCommonIntervalForSni(String sni) {
        return getSniIntervalsSorted(sni).map(s -> s.getInterval().getInterval()).findFirst();
    }

    /**
     * The most common interval across all SNIs, used where there is no byte interval to use
     */
    private Optional<Integer> getMostCommonSniInterval() {
        return sortIntervalsByCountThenLongest(result.getSniIntervalCount().stream()
                .filter(s -> s.getCount().getCount() >= minCountAtInterval))
                .map(s -> s.getInterval().getInterval())
                .findFirst();
    }

    private List<String> getSnis() {
        return result.getSniIntervalCount().stream().map(SniIntervalCount::getSni).distinct().sorted().toList();
    }

    private List<SniIntervalCount> getIntervalsForSni(String sni) {
        return result.getSniIntervalCount().stream().filter(s -> s.getSni().equals(sni)).toList();
    }

    private Stream<SniIntervalCount> getRepeatedSniIntervalsStream(String sni) {
        return getIntervalsForSni(sni).stream().filter(s -> s.getCount().getCount() >= minCountAtInterval);
    }

    private Stream<SniIntervalCount> getSniIntervalsSorted(String sni) {
        return sortIntervalsByCountThenLongest(getRepeatedSniIntervalsStream(sni));
    }

    private static Stream<SniIntervalCount> sortIntervalsByCountThenLongest(Stream<SniIntervalCount> intervals) {
        return intervals.sorted((interval1, interval2) -> {
            if (interval1.getCount().getCount() == interval2.getCount().getCount()) {
                // If two intervals have the same count then return the longest
                return interval2.getInterval().getInterval() - interval1.getInterval().getInterval();
            } else {
                return interval2.getCount().getCount() - interval1.getCount().getCount();
            }
        });
    }

    private Stream<Pair<TransferIntervalMinutes, TransferCount>> getIntervalsSorted() {
        return getRepeatedTransferIntervalsStream()
                .sorted((interval1, interval2) -> {
                    if (interval1.getValue().getCount() == interval2.getValue().getCount()) {
                        // If two frequencies have the same count then return the longest
                        return interval2.getKey().getInterval() - interval1.getKey().getInterval();
                    } else {
                        return interval2.getValue().getCount() - interval1.getValue().getCount();
                    }
                });
    }

    private Stream<Pair<TransferSizeBytes, TransferCount>> getSizesSorted() {
        return getRepeatedTransferSizeStream()
                .sorted((size1, size2) -> {
                    if (size1.getValue().getCount() == size2.getValue().getCount()) {
                        // If two sizes have the same count then return the largest
                        return size2.getKey().getSize() - size1.getKey().getSize();
                    } else {
                        return size2.getValue().getCount() - size1.getValue().getCount();
                    }
                });
    }

    @Override
    public Optional<Integer> getMostCommonInterval() {
        return getIntervalsSorted()
                .map(x -> x.getKey().getInterval())
                .findFirst();
    }

    @Override
    public Optional<Integer> getCountForMostCommonInterval() {
        return getIntervalsSorted()
                .map(x -> x.getValue().getCount())
                .findFirst();
    }

    @Override
    public Optional<Integer> getMostCommonSize() {
        return getSizesSorted()
                .map(x -> x.getKey().getSize())
                .findFirst();
    }

    @Override
    public Optional<Integer> getCountForMostCommonSize() {
        return getSizesSorted()
                .map(x -> x.getValue().getCount())
                .findFirst();
    }

    /**
     * The interval at which the destination is expected to be seen.
     * This is the most common interval between data, or if there is no pattern in that,
     * the most common interval between connections with the same SNI.
     */
    private Optional<Integer> getIntervalForCurrencyCheck() {
        return getMostCommonInterval().or(this::getMostCommonSniInterval);
    }

    /**
     * Determines whether the application has been running for long enough that the
     * address for the result should have been seen
     */
    @Override
    public boolean isRuntimeLongEnoughToDecideIfResultIsCurrent() {
        Optional<Integer> mostCommonInterval = getIntervalForCurrencyCheck();

        long uptimeMinutes = ManagementFactory.getRuntimeMXBean().getUptime() / 60000;

        // After starting we wait for the interval and a buffer to allow for processing
        // delays before we check if a previously identified pattern is current
        // The buffer includes the delay for information from the BPF program to be read,
        // to be processed, and the analysis to be performed
        return (mostCommonInterval.isEmpty() || uptimeMinutes > (mostCommonInterval.get() + 2));
    }

    /**
     * Determines whether the result is current by looking at when it was last seen
     * and the interval it is usually seen at
     */
    @Override
    public boolean isResultCurrent() {
        Optional<Integer> mostCommonInterval = getIntervalForCurrencyCheck();

        long minutesSinceLastSeen = EpochMinuteUtil.now() - result.getLastSeenEpochMinute();

        return mostCommonInterval.isPresent() && (minutesSinceLastSeen < (mostCommonInterval.get() + 2));
    }

}
