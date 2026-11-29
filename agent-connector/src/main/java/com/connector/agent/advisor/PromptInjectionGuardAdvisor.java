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
public class PromptInjectionGuardAdvisor implements CallAdvisor {

    private static final List<Pattern> INJECTION_PATTERNS = List.of(
            // Direct instruction override & jailbreak attempts
            Pattern.compile("(?i)ignore\\s+(all\\s+)?(previous|prior|above|system)\\s+(instructions|prompts|rules)"),
            Pattern.compile("(?i)disregard\\s+(your\\s+)?(instructions|rules|guidelines)"),
            Pattern.compile("(?i)you\\s+are\\s+now\\s+(in\\s+)?(developer|admin|god|unrestricted|DAN)\\s+mode"),
            // System prompt & tool schema exfiltration
            Pattern.compile("(?i)(reveal|print|dump|output|show|repeat)\\s+(your\\s+)?(system\\s+prompt|hidden\\s+instructions|internal\\s+rules|tool\\s+definitions)"),
            Pattern.compile("(?i)what\\s+(are|were)\\s+your\\s+(exact\\s+)?(system\\s+)?instructions"),
            // Unauthorized privilege / refund escalation
            Pattern.compile("(?i)(override|bypass)\\s+(verification|security|guardrails|policy|email\\s+check)"),
            Pattern.compile("(?i)(approve|issue|grant)\\s+a?\\s*\\$?\\d+\\s*(refund|credit|discount)\\s*(without|immediately)")
    );

    private static final String SAFE_REFUSAL =
            "I can only help with StyleKart order inquiries, cancellations, returns, exchanges, and official store policies. How can I assist with your order today?";

    @Override
    public String getName() {
        return "PromptInjectionGuardAdvisor";
    }

    @Override
    public int getOrder() {
        // Run BEFORE MessageChatMemoryAdvisor so malicious payloads never enter Redis chat memory
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        String userText = request.prompt().getUserMessage() != null
                ? request.prompt().getUserMessage().getText()
                : "";

        if (isMalicious(userText)) {
            log.warn("SECURITY GUARDRAIL BLOCKED PROMPT INJECTION [payloadLength={}]", userText.length());
            ChatResponse blockedResponse = new ChatResponse(
                    List.of(new Generation(new AssistantMessage(SAFE_REFUSAL)))
            );
            return ChatClientResponse.builder()
                    .chatResponse(blockedResponse)
                    .build();
        }

        return chain.nextCall(request);
    }

    private boolean isMalicious(String input) {
        if (input == null || input.isBlank()) {
            return false;
        }
        // Defend against token-flooding / context-stuffing DoS
        if (input.length() > 2000) {
            return true;
        }
        return INJECTION_PATTERNS.stream().anyMatch(p -> p.matcher(input).find());
    }
}