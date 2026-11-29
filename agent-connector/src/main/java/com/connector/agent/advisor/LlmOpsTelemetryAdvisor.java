package com.connector.agent.advisor;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class LlmOpsTelemetryAdvisor implements CallAdvisor {

    // Amazon Nova Pro On-Demand pricing (USD per 1M tokens)
    private static final double NOVA_PRO_INPUT_COST_PER_MILLION = 0.80;
    private static final double NOVA_PRO_OUTPUT_COST_PER_MILLION = 3.20;

    private final Timer turnLatencyTimer;
    private final Counter promptTokensCounter;
    private final Counter completionTokensCounter;
    private final DistributionSummary costPerTurnSummary;

    public LlmOpsTelemetryAdvisor(MeterRegistry meterRegistry) {
        this.turnLatencyTimer = Timer.builder("agent.llm.turn.latency")
                .description("End-to-end latency of an AI agent conversation turn including tool calls")
                .publishPercentileHistogram()
                .register(meterRegistry);

        this.promptTokensCounter = Counter.builder("agent.llm.tokens.prompt")
                .description("Cumulative Bedrock input/prompt tokens consumed")
                .register(meterRegistry);

        this.completionTokensCounter = Counter.builder("agent.llm.tokens.completion")
                .description("Cumulative Bedrock output/completion tokens generated")
                .register(meterRegistry);

        this.costPerTurnSummary = DistributionSummary.builder("agent.llm.cost.usd")
                .description("Estimated USD cost per agent turn based on Amazon Nova Pro rates")
                .baseUnit("USD")
                .register(meterRegistry);
    }

    @Override
    public String getName() {
        return "LlmOpsTelemetryAdvisor";
    }

    @Override
    public int getOrder() {
        // Outermost advisor to measure full end-to-end turn latency & token spend
        return Ordered.HIGHEST_PRECEDENCE + 5;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        long startNanos = System.nanoTime();
        String contactId = String.valueOf(request.context().getOrDefault("chat_memory_conversation_id", "unknown"));

        ChatClientResponse response = chain.nextCall(request);

        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        turnLatencyTimer.record(durationMs, TimeUnit.MILLISECONDS);

        int promptTokens = 0;
        int completionTokens = 0;
        int totalTokens = 0;
        String modelId = "short-circuited";

        if (response.chatResponse() != null && response.chatResponse().getMetadata() != null) {
            if (response.chatResponse().getMetadata().getModel() != null) {
                modelId = response.chatResponse().getMetadata().getModel();
            }
            Usage usage = response.chatResponse().getMetadata().getUsage();
            if (usage != null) {
                promptTokens = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
                completionTokens = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;
                totalTokens = usage.getTotalTokens() != null ? usage.getTotalTokens() : (promptTokens + completionTokens);
            }
        }

        double estimatedCostUsd =
                (promptTokens / 1_000_000.0) * NOVA_PRO_INPUT_COST_PER_MILLION +
                        (completionTokens / 1_000_000.0) * NOVA_PRO_OUTPUT_COST_PER_MILLION;

        if (promptTokens > 0 || completionTokens > 0) {
            promptTokensCounter.increment(promptTokens);
            completionTokensCounter.increment(completionTokens);
            costPerTurnSummary.record(estimatedCostUsd);
        }

        log.info("LLMOPS TELEMETRY | contactId={} | model={} | latencyMs={} | promptTokens={} | completionTokens={} | totalTokens={} | estCostUsd=${}",
                contactId,
                modelId,
                durationMs,
                promptTokens,
                completionTokens,
                totalTokens,
                String.format("%.6f", estimatedCostUsd));

        return response;
    }
}