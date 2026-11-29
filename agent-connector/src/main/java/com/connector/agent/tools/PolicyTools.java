package com.connector.agent.tools;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class PolicyTools {

    private final VectorStore vectorStore;

    @Tool(description = "Search official StyleKart customer support policies (returns, refunds, size exchanges, shipping timelines, Click & Collect holds, and defective/damaged product claims) filtered by customer market (NAM or SLAM). Always call this tool when the customer asks a policy question.")
    public String searchStyleKartPolicy(
            @ToolParam(description = "Semantic search query describing the customer's policy question, e.g. 'return window and refund timeline' or 'size exchange rules'") String query,
            @ToolParam(description = "Customer market code from Session Context: NAM or SLAM") String market) {

        String normalizedMarket = (market == null || market.isBlank()) ? "NAM" : market.trim().toUpperCase();
        log.info(">>> BEDROCK RAG TOOL CALL: searchStyleKartPolicy(market={}, query='{}')", normalizedMarket, query);

        try {
            SearchRequest request = SearchRequest.builder()
                    .query(query)
                    .topK(6)
                    .similarityThreshold(0.25)
                    .build();

            List<Document> matches = vectorStore.similaritySearch(request);
            log.info("RAW VECTOR SEARCH [totalMatches={}] -> {}",
                    matches == null ? 0 : matches.size(),
                    matches == null ? "[]" : matches.stream()
                            .map(d -> "market=" + d.getMetadata().get("market") + ", score=" + d.getScore())
                            .toList());
            List<Document> marketMatches = (matches == null) ? List.of() : matches.stream()
                    .filter(doc -> normalizedMarket.equalsIgnoreCase(
                            String.valueOf(doc.getMetadata().getOrDefault("market", ""))))
                    .limit(3)
                    .toList();

            if (marketMatches.isEmpty()) {
                log.warn("RAG MISS [market={}, query='{}']", normalizedMarket, query);
                return "NO_POLICY_MATCH_FOUND: No official StyleKart policy document matched this query for market " + normalizedMarket + ".";
            }

            log.info("RAG HIT [market={}, matchedChunks={}]", normalizedMarket, marketMatches.size());
            return marketMatches.stream()
                    .map(doc -> "[Source: " + doc.getMetadata().getOrDefault("source", "policy") + " | Market: " + normalizedMarket + "]\n" + doc.getText())
                    .collect(Collectors.joining("\n\n---\n\n"));
        } catch (Exception e) {
            log.error("RAG SEARCH ERROR [market={}, query='{}']: {}", normalizedMarket, query, e.getMessage(), e);
            throw e;
        }
    }
}