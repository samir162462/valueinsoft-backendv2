package com.example.valueinsoftbackend.ai.controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/** Preserves the public error contract without loading the full AI graph. */
@RestController
@ConditionalOnProperty(prefix = "vls.ai", name = "enabled", havingValue = "false")
@RequestMapping({"/api/ai", "/api/admin/ai"})
public class DisabledAiController {

    @RequestMapping(
            value = {"", "/**"},
            method = {
                    RequestMethod.GET,
                    RequestMethod.POST,
                    RequestMethod.PUT,
                    RequestMethod.PATCH,
                    RequestMethod.DELETE,
                    RequestMethod.HEAD,
                    RequestMethod.OPTIONS
            }
    )
    public void disabled() {
        throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "AI_DISABLED",
                "AI assistant is disabled"
        );
    }
}
