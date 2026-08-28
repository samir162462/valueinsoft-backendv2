package com.example.valueinsoftbackend.Service.eod;

import com.example.valueinsoftbackend.fx.repository.FxSchedulerLockRepository;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EndOfDayRunnerTest {

    @Test
    void runsChecksInOrderAndContinuesAfterFailure() {
        FxSchedulerLockRepository lockRepository = mock(FxSchedulerLockRepository.class);
        when(lockRepository.tryAcquire("end-of-day", anyString(), Duration.ofHours(20))).thenReturn(true);
        List<String> calls = new ArrayList<>();

        EndOfDayCheck second = check("second", 200, calls, false);
        EndOfDayCheck failingFirst = check("first", 100, calls, true);
        EndOfDayRunner runner = new EndOfDayRunner(
                List.of(second, failingFirst),
                lockRepository,
                "Africa/Cairo",
                20
        );

        EndOfDayRunSummary summary = runner.run();

        assertThat(calls).containsExactly("first", "second");
        assertThat(summary.executed()).isTrue();
        assertThat(summary.totalChecks()).isEqualTo(2);
        assertThat(summary.successfulChecks()).isEqualTo(1);
        assertThat(summary.failedChecks()).isEqualTo(1);
    }

    @Test
    void skipsAllChecksWhenAnotherInstanceOwnsTheLock() {
        FxSchedulerLockRepository lockRepository = mock(FxSchedulerLockRepository.class);
        when(lockRepository.tryAcquire("end-of-day", anyString(), Duration.ofHours(20))).thenReturn(false);
        List<String> calls = new ArrayList<>();
        EndOfDayRunner runner = new EndOfDayRunner(
                List.of(check("billing", 100, calls, false)),
                lockRepository,
                "Africa/Cairo",
                20
        );

        EndOfDayRunSummary summary = runner.run();

        assertThat(summary.executed()).isFalse();
        assertThat(calls).isEmpty();
        verify(lockRepository).tryAcquire("end-of-day", anyString(), Duration.ofHours(20));
    }

    private EndOfDayCheck check(String name, int order, List<String> calls, boolean fail) {
        return new EndOfDayCheck() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public int order() {
                return order;
            }

            @Override
            public void run(LocalDate businessDate) {
                calls.add(name);
                if (fail) {
                    throw new IllegalStateException("expected test failure");
                }
            }
        };
    }
}
