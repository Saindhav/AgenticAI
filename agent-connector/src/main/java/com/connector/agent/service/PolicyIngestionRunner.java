package com.connector.agent.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class PolicyIngestionRunner implements CommandLineRunner {

    private final VectorStore vectorStore;

    @Override
    public void run(String... args) {
        // Idempotency check: skip ingestion if policy vectors are already indexed in Redis
        List<Document> existing = vectorStore.similaritySearch(
                SearchRequest.builder()
                        .query("StyleKart return policy")
                        .topK(1)
                        .build()
        );

        if (existing != null && !existing.isEmpty()) {
            log.info("Policy Vector Store already populated ({} sample hit) — skipping Bedrock Titan embedding ingestion.", existing.size());
            return;
        }

        log.info("Ingesting StyleKart policy documents into RedisVectorStore via Amazon Titan Embeddings V2...");

        List<Document> rawDocs = new ArrayList<>();
        rawDocs.addAll(loadPolicyFile("policies/nam-policies.md", "NAM"));
        rawDocs.addAll(loadPolicyFile("policies/slam-policies.md", "SLAM"));

        TokenTextSplitter splitter = TokenTextSplitter.builder()
                .withChunkSize(300)
                .withMinChunkSizeChars(100)
                .withMinChunkLengthToEmbed(20)
                .withMaxNumChunks(100)
                .withKeepSeparator(true)
                .build();

        List<Document> chunks = splitter.apply(rawDocs);
        vectorStore.add(chunks);

        log.info("Successfully embedded and indexed {} policy chunks into RedisVectorStore.", chunks.size());
    }

    private List<Document> loadPolicyFile(String classpathLocation, String market) {
        TextReader reader = new TextReader(new ClassPathResource(classpathLocation));
        reader.getCustomMetadata().putAll(Map.of(
                "market", market,
                "docType", "policy"
        ));
        return reader.get();
    }
}