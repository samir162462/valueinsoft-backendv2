package com.example.valueinsoftbackend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

@SpringBootApplication
@ComponentScan(
        basePackages = "com.example.valueinsoftbackend",
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.REGEX,
                pattern = "com\\.example\\.valueinsoftbackend\\.ai\\..*"
        )
)
public class ValueinsoftBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(ValueinsoftBackendApplication.class, args);
    }

}
