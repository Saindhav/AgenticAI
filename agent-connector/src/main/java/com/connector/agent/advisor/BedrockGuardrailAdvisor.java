package com.connector.agent.advisor;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

@Slf4j
@Component
public class BedrockGuardrailAdvisor implements CallAdvisor {

    private static final Pattern CARD_PATTERN = Pattern.compile("\\b(?:\\d[ -]*?){13,16}\\b");
    private static final Pattern AWS_KEY_PATTERN = Pattern.compile("\\bAKIA[0-9A-Z]{16}\\b");
    private static final Pattern SYSTEM_LEAK_PATTERN = Pattern.compile("(?i)(<restrictions>|<role>|<instructions>|WISMO_SYSTEM_PROMPT)");

    @Override
    public String getName() {
        return "BedrockOutputGuardrailAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 10;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);

        if (response.chatResponse() == null || response.chatResponse().getResult() == null) {
            return response;
        }

        String rawOutput = response.chatResponse().getResult().getOutput().getText();
        if (rawOutput == null) {
            return response;
        }

        if (SYSTEM_LEAK_PATTERN.matcher(rawOutput).find()) {
            log.error("SECURITY ALERT: System prompt tag leak prevented in model output!");
            return rebuildResponse(response, "I'm sorry, I cannot fulfill that request. How can I help with your StyleKart order?");
        }

        String sanitized = CARD_PATTERN.matcher(rawOutput).replaceAll("[REDACTED-CARD]");
        sanitized = AWS_KEY_PATTERN.matcher(sanitized).replaceAll("[REDACTED-KEY]");

        if (!sanitized.equals(rawOutput)) {
            log.warn("PII REDACTION APPLIED to outbound assistant response.");
            return rebuildResponse(response, sanitized);
        }

        return response;
    }

    private ChatClientResponse rebuildResponse(ChatClientResponse original, String cleanText) {
        ChatResponse newChatResponse = ChatResponse.builder()
                .from(original.chatResponse())
                .generations(List.of(new Generation(new AssistantMessage(cleanText))))
                .build();
        return ChatClientResponse.builder()
                .chatResponse(newChatResponse)
                .context(original.context())
                .build();
    }
}