package com.connector.agent.controller;

import com.connector.agent.graph.StyleKartAgentState;
import com.connector.agent.graph.StyleKartGraphOrchestrator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.regex.Pattern;

@Slf4j
@RestController
@RequestMapping("/api/v1/graph/chat")
@RequiredArgsConstructor
public class GraphChatController {

    private static final Pattern THINKING_PATTERN = Pattern.compile("(?s)<thinking>(.*?)</thinking>");
    private static final Pattern MESSAGE_PATTERN = Pattern.compile("(?s)<message>(.*?)</message>");

    private final StyleKartGraphOrchestrator orchestrator;

    public record GraphChatRequest(String contactId, String email, String market, String message) {}
    public record GraphChatResponse(
            String contactId,
            String route,
            int retrievalAttempts,
            List<String> executionPath,
            String reply,
            boolean handoverRequired
    ) {}

    @PostMapping
    public GraphChatResponse chat(@RequestBody GraphChatRequest request) {
        String contactId = (request.contactId() == null || request.contactId().isBlank())
                ? "graph-session"
                : request.contactId().trim();

        StyleKartAgentState finalState = orchestrator.execute(
                contactId,
                request.email(),
                request.market(),
                request.message()
        );

        String rawReply = finalState.finalReply();
        var thinkingMatcher = THINKING_PATTERN.matcher(rawReply);
        if (thinkingMatcher.find()) {
            log.info("[LangGraph4j:Thinking] contactId={}: {}", contactId, thinkingMatcher.group(1).trim());
        }

        var messageMatcher = MESSAGE_PATTERN.matcher(rawReply);
        String visibleText = messageMatcher.find()
                ? messageMatcher.group(1)
                : THINKING_PATTERN.matcher(rawReply).replaceAll("");

        String cleanReply = visibleText
                .replaceAll("</?message>", "")
                .replace("[HANDOVER_REQUIRED]", "")
                .trim();

        return new GraphChatResponse(
                contactId,
                finalState.route(),
                finalState.retrievalAttempts(),
                finalState.executionPath(),
                cleanReply,
                finalState.handoverRequired()
        );
    }
}