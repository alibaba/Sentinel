/*
 * Copyright 1999-2018 Alibaba Group Holding Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.csp.sentinel.node;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import com.alibaba.csp.sentinel.node.metric.MetricNode;

/**
 * Tracks active requests and their per-second peaks. A request that is still active
 * at a second boundary contributes to the next second, even if no request arrives there.
 */
final class ConcurrencyCounter {

    private static final long SEALED = Long.MIN_VALUE;

    private final int[] completedPeaks;
    private long idleThrough;
    private long lastNonzeroSecond = -1;
    private volatile Window current = new Window(0, 0);

    ConcurrencyCounter(int seconds) {
        completedPeaks = new int[seconds];
    }

    int currentCount() {
        return (int)current.counts.get();
    }

    void add(int delta, long timeMillis) {
        long second = timeMillis / 1000;
        Window window = current;
        while (window.second < second || !window.add(delta)) {
            window = advance(second);
        }
    }

    private synchronized Window advance(long second) {
        second = Math.max(second, idleThrough);
        Window previous = current;
        if (second <= previous.second) {
            return previous;
        }
        // Seal before reading the final count and peak. A racing update will retry in the new window.
        long counts = previous.counts.getAndUpdate(value -> value | SEALED);
        int active = (int)counts;
        if (peak(counts) > 0) {
            lastNonzeroSecond = active > 0 ? second - 1 : previous.second;
        }
        long first = Math.max(previous.second, second - completedPeaks.length + 1);
        for (long t = first; t < second; t++) {
            completedPeaks[index(t)] = t == previous.second ? peak(counts) : Math.max(0, active);
        }
        current = new Window(second, active);
        return current;
    }

    /** Returns null when there are no positive peaks in the retained interval. */
    synchronized Peaks snapshot(long timeMillis) {
        long second = timeMillis / 1000;
        Window previous = current;
        if (second > previous.second && lastNonzeroSecond < Math.max(0, second - completedPeaks.length + 1)
            && (previous.counts.get() == SEALED || previous.counts.compareAndSet(0, SEALED))) {
            // Keep an empty window sealed across polls. Reopen on the next request, even if its timestamp is stale.
            idleThrough = Math.max(idleThrough, second);
            return null;
        }
        Window window = advance(second);
        long first = Math.max(0, window.second - completedPeaks.length + 1);
        int currentPeak = peak(window.counts.get());
        if (currentPeak == 0 && lastNonzeroSecond < first) {
            return null;
        }
        int[] peaks = completedPeaks.clone();
        peaks[index(window.second)] = currentPeak;
        return new Peaks(peaks, first, window.second);
    }

    static final class Peaks {
        private final int[] peaks;
        private final long first;
        private final long last;

        private Peaks(int[] peaks, long first, long last) {
            this.peaks = peaks;
            this.first = first;
            this.last = last;
        }

        void addTo(List<MetricNode> nodes) {
            for (MetricNode node : nodes) {
                long second = node.getTimestamp() / 1000;
                if (second >= first && second <= last) {
                    int index = (int)(second % peaks.length);
                    node.setConcurrency(peaks[index]);
                    peaks[index] = 0;
                }
            }
            // In-flight requests can span seconds with no other metrics.
            for (long second = first; second <= last; second++) {
                int peak = peaks[(int)(second % peaks.length)];
                if (peak > 0) {
                    MetricNode node = new MetricNode();
                    node.setTimestamp(second * 1000);
                    node.setConcurrency(peak);
                    nodes.add(node);
                }
            }
        }
    }

    private int index(long second) {
        return (int)(second % completedPeaks.length);
    }

    private static int peak(long counts) {
        return (int)(counts >>> 32) & Integer.MAX_VALUE;
    }

    private static final class Window {
        final long second;
        // Low 32 bits hold the active count. High 31 bits hold its peak and the sign bit seals the window.
        final AtomicLong counts;

        Window(long second, int active) {
            this.second = second;
            this.counts = new AtomicLong(pack(active, Math.max(0, active)));
        }

        boolean add(int delta) {
            long before = counts.get();
            while (before >= 0) {
                int active = (int)before + delta;
                if (counts.compareAndSet(before, pack(active, Math.max(peak(before), active)))) {
                    return true;
                }
                before = counts.get();
            }
            return false;
        }

        private static long pack(int active, int peak) {
            return ((long)peak << 32) | (active & 0xffffffffL);
        }
    }
}
