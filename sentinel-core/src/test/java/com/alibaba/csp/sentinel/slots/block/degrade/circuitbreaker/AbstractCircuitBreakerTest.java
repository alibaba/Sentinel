/*
 * Copyright 1999-2019 Alibaba Group Holding Ltd.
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
package com.alibaba.csp.sentinel.slots.block.degrade.circuitbreaker;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;

public class AbstractCircuitBreakerTest {

    @Test
    public void testRetryTimestampIsUpdatedBeforeOpenIsVisible() {
        DegradeRule rule = new DegradeRule("testRetryTimestampIsUpdatedBeforeOpenIsVisible")
            .setCount(1)
            .setGrade(RuleConstant.DEGRADE_GRADE_EXCEPTION_COUNT)
            .setStatIntervalMs(60 * 1000)
            .setTimeWindow(10)
            .setMinRequestAmount(1);
        AtomicReference<CircuitBreaker.State> stateWhenTimestampUpdated = new AtomicReference<>();
        ExceptionCircuitBreaker breaker = new ExceptionCircuitBreaker(rule) {
            @Override
            protected void updateNextRetryTimestamp() {
                stateWhenTimestampUpdated.set(currentState());
                super.updateNextRetryTimestamp();
            }
        };

        assertTrue(breaker.fromCloseToOpen(1.0d));

        // If OPEN became visible before the retry timestamp was updated, a
        // concurrent tryPass could see the stale timestamp (0 on first open)
        // and move the breaker straight to HALF_OPEN, skipping the time window.
        assertEquals(CircuitBreaker.State.CLOSED, stateWhenTimestampUpdated.get());
        assertEquals(CircuitBreaker.State.OPEN, breaker.currentState());
        assertFalse(breaker.tryPass(null));
    }
}
