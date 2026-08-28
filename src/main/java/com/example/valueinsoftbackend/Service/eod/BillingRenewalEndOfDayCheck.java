package com.example.valueinsoftbackend.Service.eod;

import com.example.valueinsoftbackend.Service.billing.BillingSchedulerService;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/** Creates due renewals and settles every fully covered invoice from company balance. */
@Component
public class BillingRenewalEndOfDayCheck implements EndOfDayCheck {

    private final BillingSchedulerService billingSchedulerService;

    public BillingRenewalEndOfDayCheck(BillingSchedulerService billingSchedulerService) {
        this.billingSchedulerService = billingSchedulerService;
    }

    @Override
    public String name() {
        return "billing-renewals-and-balance-settlement";
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public void run(LocalDate businessDate) {
        billingSchedulerService.runRenewalCycle();
    }
}
