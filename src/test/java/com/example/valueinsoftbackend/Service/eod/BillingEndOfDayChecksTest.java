package com.example.valueinsoftbackend.Service.eod;

import com.example.valueinsoftbackend.Service.billing.AiUsageBillingService;
import com.example.valueinsoftbackend.Service.billing.BillingSchedulerService;
import com.example.valueinsoftbackend.ai.config.AiProperties;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BillingEndOfDayChecksTest {

    @Test
    void renewalCheckRunsTheBalanceSettlementCycle() {
        BillingSchedulerService billingSchedulerService = mock(BillingSchedulerService.class);

        new BillingRenewalEndOfDayCheck(billingSchedulerService).run(LocalDate.of(2026, 8, 10));

        verify(billingSchedulerService).runRenewalCycle();
    }

    @Test
    void dunningCheckRunsAfterRenewalThroughItsHigherOrder() {
        BillingSchedulerService billingSchedulerService = mock(BillingSchedulerService.class);
        BillingRenewalEndOfDayCheck renewal = new BillingRenewalEndOfDayCheck(billingSchedulerService);
        BillingDunningEndOfDayCheck dunning = new BillingDunningEndOfDayCheck(billingSchedulerService);

        dunning.run(LocalDate.of(2026, 8, 10));

        verify(billingSchedulerService).runDunningCycle();
        org.assertj.core.api.Assertions.assertThat(dunning.order()).isGreaterThan(renewal.order());
    }

    @Test
    void aiUsageCheckRunsOnlyOnFirstDayWhenEnabled() {
        AiUsageBillingService service = mock(AiUsageBillingService.class);
        AiProperties properties = mock(AiProperties.class);
        AiProperties.UsageBillingProperties usageBilling = mock(AiProperties.UsageBillingProperties.class);
        when(properties.getUsageBilling()).thenReturn(usageBilling);
        when(usageBilling.isEnabled()).thenReturn(true);
        AiUsageBillingEndOfDayCheck check = new AiUsageBillingEndOfDayCheck(service, properties);

        check.run(LocalDate.of(2026, 8, 1));
        check.run(LocalDate.of(2026, 8, 2));

        verify(service).runMonthlyAiUsageBilling(YearMonth.of(2026, 7), null);
        verify(service, never()).runMonthlyAiUsageBilling(YearMonth.of(2026, 8), null);
    }
}
