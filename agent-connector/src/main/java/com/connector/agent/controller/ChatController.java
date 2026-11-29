package com.connector.agent.controller;

import com.connector.agent.advisor.LlmOpsTelemetryAdvisor;
import com.connector.agent.advisor.PromptInjectionGuardAdvisor;
import com.connector.agent.advisor.SemanticCacheAdvisor;
import com.connector.agent.config.AgentPrompts;
import com.connector.agent.advisor.BedrockGuardrailAdvisor;
import com.connector.agent.config.RedisChatMemoryRepository;
import com.connector.agent.tools.OrderTools;
import com.connector.agent.tools.PolicyTools;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.core.Ordered;

import java.util.regex.Pattern;

@Slf4j
@RestController
@RequestMapping("/api/v1/chat")
public class ChatController {

    private static final Pattern THINKING_PATTERN = Pattern.compile("(?s)<thinking>(.*?)</thinking>");
    private static final Pattern MESSAGE_PATTERN = Pattern.compile("(?s)<message>(.*?)</message>");

    private final ChatClient chatClient;

    public ChatController(ChatClient.Builder builder,
                          OrderTools orderTools,
                          PolicyTools policyTools,
                          LlmOpsTelemetryAdvisor  llmOpsTelemetryAdvisor,
                          PromptInjectionGuardAdvisor promptInjectionGuardAdvisor,
                          SemanticCacheAdvisor  semanticCacheAdvisor,
                          BedrockGuardrailAdvisor bedrockGuardrailAdvisor,
                          RedisChatMemoryRepository redisChatMemoryRepository) {

        ChatMemory chatMemory = MessageWindowChatMemory.builder()
                .chatMemoryRepository(redisChatMemoryRepository)
                .maxMessages(20)
                .build();

        MessageChatMemoryAdvisor memoryAdvisor = MessageChatMemoryAdvisor.builder(chatMemory)
                .order(Ordered.HIGHEST_PRECEDENCE + 100)
                .build();

        this.chatClient = builder
                .defaultSystem(AgentPrompts.WISMO_SYSTEM_PROMPT)
                .defaultTools(orderTools, policyTools)
                .defaultAdvisors(llmOpsTelemetryAdvisor,
                        promptInjectionGuardAdvisor,
                        semanticCacheAdvisor,
                        memoryAdvisor,
                        bedrockGuardrailAdvisor)
                .build();
    }

    public record ChatRequest(String contactId, String email, String market, String message) {}
    public record ChatResponse(String contactId, String reply, boolean handoverRequired) {}

    @PostMapping
    public ChatResponse chat(@RequestBody ChatRequest request) {
        String conversationId = (request.contactId() == null || request.contactId().isBlank())
                ? "anonymous-session"
                : request.contactId().trim();

        var contextualPrompt = """
                [Session Context -> Market: %s | Verified Session Email: %s | hoo_status: open]
                Customer Message: %s
                """.formatted(request.market(), request.email(), request.message());

        var rawResponse = chatClient.prompt()
                .user(contextualPrompt)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, conversationId))
                .call()
                .content();

        if (rawResponse == null || rawResponse.isBlank()) {
            return new ChatResponse(conversationId, "I'm sorry, I couldn't process that request.", false);
        }

        var thinkingMatcher = THINKING_PATTERN.matcher(rawResponse);
        if (thinkingMatcher.find()) {
            log.info("Agent Thinking [contactId={}]: {}", conversationId, thinkingMatcher.group(1).trim());
        }

        var messageMatcher = MESSAGE_PATTERN.matcher(rawResponse);
        var visibleText = messageMatcher.find()
                ? messageMatcher.group(1)
                : THINKING_PATTERN.matcher(rawResponse).replaceAll("");

        boolean handoverRequired = visibleText.contains("[HANDOVER_REQUIRED]");
        var cleanReply = visibleText
                .replaceAll("</?message>", "")
                .replace("[HANDOVER_REQUIRED]", "")
                .trim();

        return new ChatResponse(conversationId, cleanReply, handoverRequired);
    }
}