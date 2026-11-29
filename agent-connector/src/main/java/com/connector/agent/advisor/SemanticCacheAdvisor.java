package com.connector.agent.advisor;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class SemanticCacheAdvisor implements CallAdvisor {

    private static final double CACHE_HIT_THRESHOLD = 0.90;
    private static final Pattern MARKET_PATTERN = Pattern.compile("Market:\\s*(NAM|SLAM)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORDER_ID_PATTERN = Pattern.compile("(?i)\\bSK-\\d+\\b");
    private static final List<String> CACHEABLE_KEYWORDS = List.of(
            "policy", "return", "refund", "exchange", "shipping", "delivery time", "click & collect", "warranty", "defective"
    );
    private static final List<String> NON_CACHEABLE_KEYWORDS = List.of(
            "my order", "cancel", "status", "track", "where is", "yes", "confirm", "sk-"
    );

    private final VectorStore semanticCacheStore;
    private final Counter cacheHitCounter;
    private final Counter cacheMissCounter;

    public SemanticCacheAdvisor(
            @Qualifier("semanticCacheVectorStore") VectorStore semanticCacheStore,
            MeterRegistry meterRegistry) {
        this.semanticCacheStore = semanticCacheStore;
        this.cacheHitCounter = Counter.builder("agent.llm.cache.hits")
                .description("Semantic cache hits bypassing Bedrock Nova Pro inference")
                .register(meterRegistry);
        this.cacheMissCounter = Counter.builder("agent.llm.cache.misses")
                .description("Semantic cache misses forwarded to Bedrock Nova Pro")
                .register(meterRegistry);
    }

    @Override
    public String getName() {
        return "SemanticCacheAdvisor";
    }

    @Override
    public int getOrder() {
        // After PromptInjectionGuardAdvisor (+10), before MessageChatMemoryAdvisor (+100)
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        String rawUserText = request.prompt().getUserMessage() != null
                ? request.prompt().getUserMessage().getText()
                : "";

        String market = extractMarket(rawUserText);
        String cleanQuestion = extractCleanQuestion(rawUserText);

        if (!isCacheableFaq(cleanQuestion)) {
            return chain.nextCall(request);
        }

        // 1. Lookup semantically similar cached FAQ for the same market
        List<Document> candidates = semanticCacheStore.similaritySearch(
                SearchRequest.builder()
                        .query(cleanQuestion)
                        .topK(3)
                        .similarityThreshold(CACHE_HIT_THRESHOLD)
                        .build()
        );

        if (candidates != null) {
            for (Document hit : candidates) {
                String cachedMarket = String.valueOf(hit.getMetadata().getOrDefault("market", ""));
                String cachedAnswer = String.valueOf(hit.getMetadata().getOrDefault("cachedAnswer", ""));
                if (market.equalsIgnoreCase(cachedMarket) && !cachedAnswer.isBlank()) {
                    cacheHitCounter.increment();
                    log.info("SEMANTIC CACHE HIT [market={}, score={}, query='{}'] -> 0 Nova Pro tokens spent!",
                            market, String.format("%.4f", hit.getScore()), cleanQuestion);

                    ChatResponse cachedResponse = new ChatResponse(
                            List.of(new Generation(new AssistantMessage(cachedAnswer)))
                    );
                    return ChatClientResponse.builder()
                            .chatResponse(cachedResponse)
                            .build();
                }
            }
        }

        // 2. Cache miss -> invoke Bedrock Nova Pro + RAG tools
        cacheMissCounter.increment();
        log.info("SEMANTIC CACHE MISS [market={}, query='{}'] -> invoking Bedrock Nova Pro...", market, cleanQuestion);

        ChatClientResponse response = chain.nextCall(request);

        // 3. Populate cache on successful, non-error assistant response
        if (response.chatResponse() != null && response.chatResponse().getResult() != null) {
            String answer = response.chatResponse().getResult().getOutput().getText();
            if (answer != null && !answer.isBlank() && !answer.contains("technical issue")) {
                String deterministicId = UUID.nameUUIDFromBytes((market + ":" + cleanQuestion.toLowerCase()).getBytes()).toString();
                Document cacheEntry = new Document(
                        deterministicId,
                        cleanQuestion,
                        Map.of("market", market, "cachedAnswer", answer)
                );
                semanticCacheStore.add(List.of(cacheEntry));
                log.info("SEMANTIC CACHE POPULATED [market={}, id={}]", market, deterministicId);
            }
        }

        return response;
    }

    private boolean isCacheableFaq(String question) {
        if (question == null || question.isBlank() || question.length() < 8) {
            return false;
        }
        String lower = question.toLowerCase();
        if (ORDER_ID_PATTERN.matcher(lower).find()) {
            return false;
        }
        if (NON_CACHEABLE_KEYWORDS.stream().anyMatch(lower::contains)) {
            return false;
        }
        return CACHEABLE_KEYWORDS.stream().anyMatch(lower::contains);
    }

    private String extractMarket(String text) {
        Matcher m = MARKET_PATTERN.matcher(text);
        return m.find() ? m.group(1).toUpperCase() : "NAM";
    }

    private String extractCleanQuestion(String text) {
        if (text == null) {
            return "";
        }
        String marker = "Customer Message:";
        int idx = text.indexOf(marker);
        return (idx >= 0 ? text.substring(idx + marker.length()) : text).trim();
    }
}