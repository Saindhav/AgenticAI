package com.connector.agent.service;

import com.connector.agent.mapper.OlsOrderMapper;
import com.connector.agent.model.TenPointOrderSummary;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

import java.util.Map;
import java.util.Optional;

@Slf4j
@Repository
@RequiredArgsConstructor
public class OrderDynamoRepository {

    private final OlsOrderMapper olsOrderMapper;

    @Value("${spring.ai.bedrock.aws.region:us-east-1}")
    private String region;

    @Value("${dynamodb.orders-table:stylekart-orders}")
    private String tableName;

    private DynamoDbClient dynamoDbClient;

    @PostConstruct
    void init() {
        this.dynamoDbClient = DynamoDbClient.builder()
                .region(Region.of(region))
                .build();
    }

    public Optional<TenPointOrderSummary> findSanitizedOrder(String orderNumber, String sessionEmail) {
        if (orderNumber == null || orderNumber.isBlank()) {
            return Optional.empty();
        }
        var normalizedOrderNumber = orderNumber.trim().toUpperCase();
        var rawOlsJson = fetchRawOlsJson(normalizedOrderNumber);
        return olsOrderMapper.mapRawOlsTo10Points(rawOlsJson, sessionEmail);
    }

    private String fetchRawOlsJson(String orderNumber) {
        try {
            var response = dynamoDbClient.getItem(GetItemRequest.builder()
                    .tableName(tableName)
                    .key(Map.of("orderId", AttributeValue.builder().s(orderNumber).build()))
                    .build());

            if (response.hasItem() && response.item().containsKey("orderPayloadJson")) {
                return response.item().get("orderPayloadJson").s();
            }
            log.info("DynamoDB MISS [table={}, orderId={}]", tableName, orderNumber);
            return null;
        } catch (Exception ex) {
            log.error("DynamoDB lookup failed [table={}, orderId={}]", tableName, orderNumber, ex);
            throw new IllegalStateException("Order datastore unavailable", ex);
        }
    }
}