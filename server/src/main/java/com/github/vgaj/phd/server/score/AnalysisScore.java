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

import lombok.Getter;

/**
 * Calculate a score of interest (0 to 100) for an Analysis Result.
 * Each contributing factor (intervals, sizes, SNI intervals) contributes an even share
 * of the total, scaled by how strongly the pattern is present.
 */
public class AnalysisScore {
    public static final int MAX_SCORE = 100;

    private static final int FACTOR_COUNT = 3;
    private static final double MAX_PER_FACTOR = (double) MAX_SCORE / FACTOR_COUNT;

    /**
     * Proportion of a factor's share awarded for each level of the pattern
     */
    private static final double ALL_WEIGHT = 1.0;
    private static final double MOST_WEIGHT = 0.8;
    private static final double SOME_WEIGHT = 0.4;

    @Getter
    private int score = 0;

    public AnalysisScore(ResultCategorisation resultCategorisation) {
        double total = 0;

        total += factorScore(
                resultCategorisation.areAllIntervalsTheSame_c11(),
                resultCategorisation.areMostIntervalsTheSame_c12(),
                resultCategorisation.areSomeIntervalsTheSame_c13());

        total += factorScore(
                resultCategorisation.areAllTransfersTheSameSize_c21(),
                resultCategorisation.areMostTransfersTheSameSize_c22(),
                resultCategorisation.areSomeTransfersTheSameSize_c23());

        total += factorScore(
                resultCategorisation.areAllIntervalsTheSameForAnySni_c31(),
                resultCategorisation.areMostIntervalsTheSameForAnySni_c32(),
                resultCategorisation.areSomeIntervalsTheSameForAnySni_c33());

        if (resultCategorisation.isRuntimeLongEnoughToDecideIfResultIsCurrent() && !resultCategorisation.isResultCurrent()) {
            total = total / 2;
        }

        score = (int) Math.min(MAX_SCORE, Math.round(total));
    }

    private static double factorScore(boolean all, boolean most, boolean some) {
        if (all) {
            return MAX_PER_FACTOR * ALL_WEIGHT;
        } else if (most) {
            return MAX_PER_FACTOR * MOST_WEIGHT;
        } else if (some) {
            return MAX_PER_FACTOR * SOME_WEIGHT;
        }
        return 0;
    }

    public String toString() {
        return String.format("%d", score);
    }
}
