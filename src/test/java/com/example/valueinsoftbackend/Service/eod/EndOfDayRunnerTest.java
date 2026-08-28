package com.example.valueinsoftbackend.Service.eod;

import com.example.valueinsoftbackend.fx.repository.FxSchedulerLockRepository;
import com.example.valueinsoftbackend.Service.operations.DatabaseQuietHoursPolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EndOfDayRunnerTest {

    @Test
    void runsChecksInOrderAndContinuesAfterFailure() {
        FxSchedulerLockRepository lockRepository = mock(FxSchedulerLockRepository.class);
        DatabaseQuietHoursPolicy quietHoursPolicy = allowingQuietHoursPolicy();
        when(lockRepository.tryAcquire(eq("end-of-day"), anyString(), eq(Duration.ofHours(20)))).thenReturn(true);
        List<String> calls = new ArrayList<>();

        EndOfDayCheck second = check("second", 200, calls, false);
        EndOfDayCheck failingFirst = check("first", 100, calls, true);
        EndOfDayRunner runner = new EndOfDayRunner(
                List.of(second, failingFirst),
                lockRepository,
                quietHoursPolicy,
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
        DatabaseQuietHoursPolicy quietHoursPolicy = allowingQuietHoursPolicy();
        when(lockRepository.tryAcquire(eq("end-of-day"), anyString(), eq(Duration.ofHours(20)))).thenReturn(false);
        List<String> calls = new ArrayList<>();
        EndOfDayRunner runner = new EndOfDayRunner(
                List.of(check("billing", 100, calls, false)),
                lockRepository,
                quietHoursPolicy,
                "Africa/Cairo",
                20
        );

        EndOfDayRunSummary summary = runner.run();

        assertThat(summary.executed()).isFalse();
        assertThat(calls).isEmpty();
        verify(lockRepository).tryAcquire(eq("end-of-day"), anyString(), eq(Duration.ofHours(20)));
    }

    @Test
    void quietHoursSkipBeforeDatabaseLockIsAttempted() {
        FxSchedulerLockRepository lockRepository = mock(FxSchedulerLockRepository.class);
        DatabaseQuietHoursPolicy quietHoursPolicy = mock(DatabaseQuietHoursPolicy.class);
        when(quietHoursPolicy.tryAcquireBackgroundExecution("end-of-day")).thenReturn(false);

        EndOfDayRunner runner = new EndOfDayRunner(
                List.of(), lockRepository, quietHoursPolicy, "Africa/Cairo", 20);

        EndOfDayRunSummary summary = runner.run();

        assertThat(summary.executed()).isFalse();
        verifyNoInteractions(lockRepository);
    }

    private DatabaseQuietHoursPolicy allowingQuietHoursPolicy() {
        DatabaseQuietHoursPolicy policy = mock(DatabaseQuietHoursPolicy.class);
        when(policy.tryAcquireBackgroundExecution("end-of-day")).thenReturn(true);
        return policy;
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
