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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.Test;

import com.alibaba.csp.sentinel.Entry;
import com.alibaba.csp.sentinel.context.Context;
import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;

/**
 * A request admitted while CLOSED that completes during HALF_OPEN must not
 * decide the half-open state; only the detecting (probe) request may.
 */
public class HalfOpenDetectingRequestTest {

    private Context contextWith(Entry entry) {
        Context context = mock(Context.class);
        when(context.getCurEntry()).thenReturn(entry);
        return context;
    }

    private void openAndProbe(AbstractCircuitBreaker breaker, Entry probe) {
        breaker.currentState.set(CircuitBreaker.State.OPEN);
        breaker.nextRetryTimestamp = 0;
        assertTrue(breaker.tryPass(contextWith(probe)));
        assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.currentState());
        // No other request is admitted while the probe is in flight.
        assertFalse(breaker.tryPass(contextWith(mock(Entry.class))));
    }

    @Test
    public void testExceptionBreakerLateSuccessDoesNotClose() {
        DegradeRule rule = new DegradeRule("res")
            .setGrade(RuleConstant.DEGRADE_GRADE_EXCEPTION_RATIO)
            .setCount(0.5d)
            .setMinRequestAmount(1)
            .setStatIntervalMs(10 * 1000)
            .setTimeWindow(10);
        ExceptionCircuitBreaker breaker = new ExceptionCircuitBreaker(rule);

        Entry probe = mock(Entry.class);
        openAndProbe(breaker, probe);

        // Late success of a request admitted before the breaker opened.
        Entry late = mock(Entry.class);
        when(late.getError()).thenReturn(null);
        breaker.onRequestComplete(contextWith(late));
        assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.currentState());

        // The probe itself fails: the breaker re-opens.
        when(probe.getError()).thenReturn(new RuntimeException("still down"));
        breaker.onRequestComplete(contextWith(probe));
        assertEquals(CircuitBreaker.State.OPEN, breaker.currentState());
    }

    @Test
    public void testExceptionBreakerProbeSuccessCloses() {
        DegradeRule rule = new DegradeRule("res")
            .setGrade(RuleConstant.DEGRADE_GRADE_EXCEPTION_RATIO)
            .setCount(0.5d)
            .setMinRequestAmount(1)
            .setStatIntervalMs(10 * 1000)
            .setTimeWindow(10);
        ExceptionCircuitBreaker breaker = new ExceptionCircuitBreaker(rule);

        Entry probe = mock(Entry.class);
        openAndProbe(breaker, probe);

        // Late failure must not re-open either.
        Entry late = mock(Entry.class);
        when(late.getError()).thenReturn(new RuntimeException("late"));
        breaker.onRequestComplete(contextWith(late));
        assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.currentState());

        when(probe.getError()).thenReturn(null);
        breaker.onRequestComplete(contextWith(probe));
        assertEquals(CircuitBreaker.State.CLOSED, breaker.currentState());
    }

    @Test
    public void testResponseTimeBreakerLateFastRequestDoesNotClose() {
        DegradeRule rule = new DegradeRule("res")
            .setGrade(RuleConstant.DEGRADE_GRADE_RT)
            .setCount(100)
            .setSlowRatioThreshold(0.5d)
            .setMinRequestAmount(1)
            .setStatIntervalMs(10 * 1000)
            .setTimeWindow(10);
        ResponseTimeCircuitBreaker breaker = new ResponseTimeCircuitBreaker(rule);

        Entry probe = mock(Entry.class);
        openAndProbe(breaker, probe);

        Entry late = mock(Entry.class);
        when(late.getCreateTimestamp()).thenReturn(1000L);
        when(late.getCompleteTimestamp()).thenReturn(1010L);
        breaker.onRequestComplete(contextWith(late));
        assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.currentState());

        // The probe is slow: the breaker re-opens.
        when(probe.getCreateTimestamp()).thenReturn(1000L);
        when(probe.getCompleteTimestamp()).thenReturn(2000L);
        breaker.onRequestComplete(contextWith(probe));
        assertEquals(CircuitBreaker.State.OPEN, breaker.currentState());
    }
}
