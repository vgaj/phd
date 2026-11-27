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

import java.util.List;
import java.util.Optional;

public interface ResultCategorisation {
    boolean areAllIntervalsTheSame_c11();

    boolean areMostIntervalsTheSame_c12();

    boolean areSomeIntervalsTheSame_c13();

    boolean areAllTransfersTheSameSize_c21();

    boolean areMostTransfersTheSameSize_c22();

    boolean areSomeTransfersTheSameSize_c23();

    boolean areAllIntervalsTheSameForAnySni_c31();

    boolean areMostIntervalsTheSameForAnySni_c32();

    boolean areSomeIntervalsTheSameForAnySni_c33();

    List<SniIntervalCategorisation> getSniIntervalCategorisations();

    boolean isRuntimeLongEnoughToDecideIfResultIsCurrent();

    boolean isResultCurrent();

    Optional<Integer> getMostCommonInterval();

    Optional<Integer> getCountForMostCommonInterval();

    Optional<Integer> getMostCommonSize();

    Optional<Integer> getCountForMostCommonSize();
}
