package com.example.valueinsoftbackend.Service.eod;

import java.time.LocalDate;

/** A single isolated operation executed by the daily end-of-day runner. */
public interface EndOfDayCheck {

    String name();

    default int order() {
        return 1000;
    }

    void run(LocalDate businessDate);
}
