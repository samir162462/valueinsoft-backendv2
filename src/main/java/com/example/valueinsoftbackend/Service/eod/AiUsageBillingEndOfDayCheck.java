package com.example.valueinsoftbackend.Service.eod;

import com.example.valueinsoftbackend.Service.billing.AiUsageBillingService;
import com.example.valueinsoftbackend.ai.config.AiProperties;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;

/** Generates the previous month's AI usage invoices on the first EOD run of each month. */
@Component
public class AiUsageBillingEndOfDayCheck implements EndOfDayCheck {

    private final AiUsageBillingService aiUsageBillingService;
    private final AiProperties aiProperties;

    public AiUsageBillingEndOfDayCheck(AiUsageBillingService aiUsageBillingService,
                                       AiProperties aiProperties) {
        this.aiUsageBillingService = aiUsageBillingService;
        this.aiProperties = aiProperties;
    }

    @Override
    public String name() {
        return "monthly-ai-usage-billing";
    }

    @Override
    public int order() {
        // Generate usage invoices before the balance settlement sweep.
        return 50;
    }

    @Override
    public void run(LocalDate businessDate) {
        if (businessDate.getDayOfMonth() != 1
                || aiProperties.getUsageBilling() == null
                || !aiProperties.getUsageBilling().isEnabled()) {
            return;
        }
        aiUsageBillingService.runMonthlyAiUsageBilling(YearMonth.from(businessDate).minusMonths(1), null);
    }
}
