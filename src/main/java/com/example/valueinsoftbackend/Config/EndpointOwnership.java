package com.example.valueinsoftbackend.Config;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Reviewed API ownership metadata used by the production endpoint contract.
 * Runtime authorization remains enforced by the service-layer capability
 * checks; this annotation makes that expected policy auditable and drift-safe.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface EndpointOwnership {

    Consumer consumer();

    String owner();

    String capability() default "";

    DataScope dataScope();

    Lifecycle lifecycle() default Lifecycle.ACTIVE;

    String reviewStatus() default "ENGINEERING_REVIEWED";

    enum Consumer {
        ADMIN_UI,
        COMPANY_UI,
        BRANCH_UI,
        PUBLIC,
        WEBHOOK,
        INTERNAL
    }

    enum DataScope {
        PLATFORM,
        COMPANY,
        COMPANY_BRANCH,
        PUBLIC,
        EXTERNAL_PROVIDER,
        INTERNAL
    }

    enum Lifecycle {
        ACTIVE,
        DEPRECATED
    }
}
