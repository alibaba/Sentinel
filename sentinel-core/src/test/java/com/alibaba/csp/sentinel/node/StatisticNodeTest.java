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

import com.alibaba.csp.sentinel.config.SentinelConfig;
import com.alibaba.csp.sentinel.node.metric.MetricNode;
import com.alibaba.csp.sentinel.test.AbstractTimeBasedTest;
import com.alibaba.csp.sentinel.util.TimeUtil;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Test cases for {@link StatisticNode}.
 *
 * @author cdfive
 */
public class StatisticNodeTest extends AbstractTimeBasedTest {

    private static final String LOG_PREFIX = "[StatisticNodeTest] ";

    private static final SimpleDateFormat SDF = new SimpleDateFormat("yyyy-HH-dd HH:mm:ss");

    private static final Random RANDOM = new Random();

    private static final int THREAD_COUNT = 20;

    /**
     * A simple test for statistic threadNum and qps by using StatisticNode
     *
     * <p>
     * 20 threads, 30 tasks, every task execute 10 times of bizMethod
     * one bizMethod execute within 1 second, and within 0.5 second interval to exceute next bizMthod
     * so that the total time cost will be within 1 minute
     * </p>
     *
     * <p>
     * Print the statistic info of StatisticNode and verify some results
     * </p>
     */
    @Test
    public void testStatisticThreadNumAndQps() {
        long testStartTime = TimeUtil.currentTimeMillis();

        int taskCount = 30;
        int taskBizExecuteCount = 10;

        StatisticNode node = new StatisticNode();

        ExecutorService bizEs = Executors.newFixedThreadPool(THREAD_COUNT);
        ExecutorService tickEs = Executors.newSingleThreadExecutor();

        tickEs.submit(new TickTask(node));

        List<BizTask> bizTasks = new ArrayList<>(taskBizExecuteCount);
        for (int i = 0; i < taskCount; i++) {
            bizTasks.add(new BizTask(node, taskBizExecuteCount));
        }
        try {
            bizEs.invokeAll(bizTasks);
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        log("====================================================");
        log("all biz task done, waiting 3 second to exit");
        sleep(3000);

        bizEs.shutdownNow();
        tickEs.shutdownNow();

        // now no biz method execute, so there is no curThreadNum,passQps,successQps
        assertEquals(0, node.curThreadNum(), 0.01);
        assertEquals(0, node.passQps(), 0.01);
        assertEquals(0, node.successQps(), 0.01);

        // note: total time cost should be controlled within 1 minute,
        // as the node.totalRequest() holding statistics of recent 60 seconds
        int totalRequest = taskCount * taskBizExecuteCount;
        // verify totalRequest
        assertEquals(totalRequest, node.totalRequest());
        // as all execute success, totalRequest should equal to totalSuccess
        assertEquals(totalRequest, node.totalSuccess());

        // now there are no data in time span, so the minRT should be equals to TIME_DROP_VALVE
        assertEquals(node.minRt(), SentinelConfig.statisticMaxRt(), 0.01);

        log("====================================================");
        log("testStatisticThreadNumAndQps done, cost " + (TimeUtil.currentTimeMillis() - testStartTime) + "ms");
    }

    private static class BizTask implements Callable<Object> {

        private StatisticNode node;

        private Integer bizExecuteCount;

        public BizTask(StatisticNode node, Integer bizExecuteCount) {
            this.node = node;
            this.bizExecuteCount = bizExecuteCount;
        }

        @Override
        public Object call() throws Exception {
            while (true) {
                node.increaseThreadNum();
                node.addPassRequest(1);

                long startTime = TimeUtil.currentTimeMillis();
                bizMethod();

                node.decreaseThreadNum();

                // decrease one ThreadNum, so curThreadNum should less than THREAD_COUNT
                assertTrue(node.curThreadNum() < THREAD_COUNT);

                long rt = TimeUtil.currentTimeMillis() - startTime;
                node.addRtAndSuccess(rt, 1);

                // wait random 0.5 second for simulate method call interval,
                // otherwise the curThreadNum will always be THREAD_COUNT at the beginning
                sleep(RANDOM.nextInt(500));

                bizExecuteCount--;
                if (bizExecuteCount <= 0) {
                    break;
                }
            }

            return null;
        }
    }

    private static void bizMethod() {
        // simulate biz method call in random 1 second
        sleep(RANDOM.nextInt(1000));
    }

    private static class TickTask implements Runnable {

        private StatisticNode node;

        public TickTask(StatisticNode node) {
            this.node = node;
        }

        @Override
        public void run() {
            while (true) {
                // print statistic info every 1 second
                sleep(1000);

                // the curThreadNum should not greater than THREAD_COUNT
                assertTrue(node.curThreadNum() <= THREAD_COUNT);

                logNode(node);
            }
        }
    }

    private static void sleep(long ms) {
        try {
            TimeUnit.MILLISECONDS.sleep(ms);
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }

    private static void logNode(StatisticNode node) {
        log(SDF.format(new Date()) + " curThreadNum=" + node.curThreadNum() + ",passQps=" + node.passQps()
                + ",successQps=" + node.successQps() + ",maxSuccessQps=" + node.maxSuccessQps()
                + ",totalRequest=" + node.totalRequest() + ",totalSuccess=" + node.totalSuccess()
                + ", avgRt=" + String.format("%.2f", node.avgRt()) + ", minRt=" + node.minRt());
    }

    private static void log(Object obj) {
        System.out.println(LOG_PREFIX + obj);
    }

    @Test
    public void testConcurrentThreadCountAndPeak() throws Exception {
        StatisticNode node = new StatisticNode();
        ExecutorService workers = Executors.newFixedThreadPool(THREAD_COUNT);
        CountDownLatch entered = new CountDownLatch(THREAD_COUNT);
        CountDownLatch release = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        try {
            for (int i = 0; i < THREAD_COUNT; i++) {
                tasks.add(workers.submit(() -> {
                    node.increaseThreadNum();
                    try {
                        entered.countDown();
                        release.await();
                    } finally {
                        node.decreaseThreadNum();
                    }
                    return null;
                }));
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertEquals(THREAD_COUNT, node.curThreadNum());
            assertEquals(THREAD_COUNT, node.rawMetricsInMin(null).stream()
                .mapToInt(MetricNode::getConcurrency).max().getAsInt());
            release.countDown();
            for (Future<?> task : tasks) {
                task.get(10, TimeUnit.SECONDS);
            }
            assertEquals(0, node.curThreadNum());
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    public void testConcurrencyAcrossSeconds() {
        try (MockedStatic<TimeUtil> clock = mockTimeUtil()) {
            setCurrentMillis(clock, 1900L);
            StatisticNode node = new StatisticNode();
            node.increaseThreadNum();
            node.increaseThreadNum();
            node.addPassRequest(2);
            node.decreaseThreadNum();

            setCurrentMillis(clock, 3250L);
            Map<Long, MetricNode> beforeExit = node.metrics();
            assertEquals(2, beforeExit.get(1000L).getConcurrency());
            assertEquals(1, beforeExit.get(2000L).getConcurrency());
            assertEquals(0, beforeExit.get(2000L).getPassQps());
            assertEquals(0, beforeExit.get(2000L).getSuccessQps());
            List<MetricNode> current = node.rawMetricsInMin(t -> t == 3000L);
            assertEquals(1, current.size());
            assertEquals(1, current.get(0).getConcurrency());

            setCurrentMillis(clock, 4150L);
            node.addRtAndSuccess(2250, 1);
            node.decreaseThreadNum();
            setCurrentMillis(clock, 6200L);
            Map<Long, MetricNode> afterExit = node.metrics();
            assertEquals(2, afterExit.size());
            assertEquals(1, afterExit.get(3000L).getConcurrency());
            assertEquals(1, afterExit.get(4000L).getConcurrency());
            assertEquals(1, afterExit.get(4000L).getSuccessQps());
            assertTrue(node.metrics().isEmpty());
        }
    }

    @Test
    public void testRawMetricsReadAtSecondBoundary() {
        try (MockedStatic<TimeUtil> clock = mockTimeUtil()) {
            setCurrentMillis(clock, 1900L);
            StatisticNode node = new StatisticNode();
            node.increaseThreadNum();
            node.addPassRequest(1);
            clock.when(TimeUtil::currentTimeMillis).thenReturn(1999L, 2000L);
            List<MetricNode> beforeBoundary = node.rawMetricsInMin(null);
            assertEquals(1, beforeBoundary.size());
            assertEquals(1000L, beforeBoundary.get(0).getTimestamp());
            assertEquals(1, beforeBoundary.get(0).getConcurrency());
            List<MetricNode> afterBoundary = node.rawMetricsInMin(t -> t == 2000L);
            assertEquals(1, afterBoundary.size());
            assertEquals(1, afterBoundary.get(0).getConcurrency());
        }
    }

    @Test
    public void testDelayedUpdateAfterIdlePolls() {
        try (MockedStatic<TimeUtil> clock = mockTimeUtil()) {
            StatisticNode node = new StatisticNode();
            setCurrentMillis(clock, 61000L);
            node.metrics();
            setCurrentMillis(clock, 83000L);
            node.metrics();

            // Simulate an entry that read the time before the last poll and updated the counter afterwards.
            setCurrentMillis(clock, 82000L);
            node.increaseThreadNum();
            node.decreaseThreadNum();
            setCurrentMillis(clock, 84000L);
            Map<Long, MetricNode> rows = node.metrics();
            assertEquals(1, rows.size());
            assertEquals(1, rows.get(83000L).getConcurrency());
        }
    }

    @Test
    public void testConcurrencyAfterMinuteWindowRollsOver() {
        try (MockedStatic<TimeUtil> clock = mockTimeUtil()) {
            setCurrentMillis(clock, 1100L);
            StatisticNode node = new StatisticNode();
            node.increaseThreadNum();
            node.increaseThreadNum();
            node.decreaseThreadNum();
            setCurrentMillis(clock, 121200L);
            List<MetricNode> retained = node.rawMetricsInMin(null);
            assertEquals(60, retained.size());
            for (MetricNode row : retained) {
                assertTrue(row.getTimestamp() >= 62000L && row.getTimestamp() <= 121000L);
                assertEquals(1, row.getConcurrency());
            }
            node.decreaseThreadNum();
            setCurrentMillis(clock, 182200L);
            node.addPassRequest(1);
            setCurrentMillis(clock, 183200L);
            Map<Long, MetricNode> rows = node.metrics();
            assertEquals(1, rows.size());
            assertEquals(0, rows.get(182000L).getConcurrency());
        }
    }
}
