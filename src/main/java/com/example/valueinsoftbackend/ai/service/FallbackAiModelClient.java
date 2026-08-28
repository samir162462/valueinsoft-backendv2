package com.example.valueinsoftbackend.ai.service;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@Primary
@ConditionalOnProperty(prefix = "vls.ai", name = "enabled", havingValue = "false")
public class FallbackAiModelClient implements AiModelClient {

    @Override
    public AiModelResponse generate(AiModelRequest request) {
        throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "AI_DISABLED",
                "AI assistant is disabled"
        );
    }
}
