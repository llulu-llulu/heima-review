package com.hmdp.ai.service;

import com.hmdp.ai.client.LlmClient;
import com.hmdp.ai.client.LlmException;
import com.hmdp.ai.dto.LlmRequest;
import com.hmdp.ai.dto.LlmResponse;
import com.hmdp.ai.log.AiCallLogger;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

@Service
public class LlmService {

    private static final String FALLBACK_CONTENT = "AI 服务暂时不可用，请稍后重试。";

    private final LlmClient llmClient;
    private final AiCallLogger aiCallLogger;

    public LlmService(LlmClient llmClient, AiCallLogger aiCallLogger) {
        this.llmClient = llmClient;
        this.aiCallLogger = aiCallLogger;
    }

    public LlmResponse chat(LlmRequest request) {
        long start = System.nanoTime();
        LlmResponse response;
        try {
            response = llmClient.chat(request);
        } catch (LlmException e) {
            response = LlmResponse.fallback(FALLBACK_CONTENT, e.getMessage());
        } catch (RuntimeException e) {
            response = LlmResponse.fallback(FALLBACK_CONTENT, "UNAVAILABLE");
        }
        response.setLatencyMs(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        aiCallLogger.log(request, response);
        return response;
    }
}
