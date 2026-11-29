package com.connector.agent.config;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.redis.RedisVectorStore;
import org.springframework.ai.vectorstore.redis.RedisVectorStore.MetadataField;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import redis.clients.jedis.RedisClient;

@Configuration
public class VectorStoreConfig {

    @Bean(destroyMethod = "close")
    public RedisClient redisClient(
            @Value("${spring.data.redis.host:localhost}") String host,
            @Value("${spring.data.redis.port:6379}") int port) {
        return RedisClient.create(host, port);
    }

    @Bean
    public RedisVectorStore vectorStore(RedisClient redisClient, EmbeddingModel embeddingModel) {
        return RedisVectorStore.builder(redisClient, embeddingModel)
                .indexName("stylekart-policy-index")
                .prefix("stylekart:policy:vec:")
                .metadataFields(
                        MetadataField.tag("market"),
                        MetadataField.tag("docType")
                )
                .initializeSchema(true)
                .build();
    }

    @Bean
    @Qualifier("semanticCacheVectorStore")
    public RedisVectorStore semanticCacheVectorStore(RedisClient redisClient, EmbeddingModel embeddingModel) {
        return RedisVectorStore.builder(redisClient, embeddingModel)
                .indexName("stylekart-semantic-cache")
                .prefix("stylekart:cache:vec:")
                .metadataFields(
                        MetadataField.tag("market"),
                        MetadataField.text("cachedAnswer")
                )
                .initializeSchema(true)
                .build();
    }
}