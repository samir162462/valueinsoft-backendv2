package com.example.valueinsoftbackend.Service.eod;

import com.example.valueinsoftbackend.Service.billing.BillingSchedulerService;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/** Applies the existing grace-period and retry rules after renewals are processed. */
@Component
public class BillingDunningEndOfDayCheck implements EndOfDayCheck {

    private final BillingSchedulerService billingSchedulerService;

    public BillingDunningEndOfDayCheck(BillingSchedulerService billingSchedulerService) {
        this.billingSchedulerService = billingSchedulerService;
    }

    @Override
    public String name() {
        return "billing-dunning";
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public void run(LocalDate businessDate) {
        billingSchedulerService.runDunningCycle();
    }
}
