package com.connector.agent.mapper;

import com.connector.agent.model.TenPointOrderSummary;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Anti-Corruption Layer transforming raw OLS Full Response Payloads into a
 * zero-PII, deterministic 10-Point Order Summary for Agentic AI tool consumption.
 */
@Slf4j
@Component
public class OlsOrderMapper {

    private static final String ORDER_TRACKER_BASE_URL = "https://www.example.com/order-details?data=";
    private final ObjectMapper objectMapper = new ObjectMapper();

    public Optional<TenPointOrderSummary> mapRawOlsTo10Points(String rawOlsJson, String sessionEmail) {
        if (rawOlsJson == null || rawOlsJson.isBlank()) {
            return Optional.empty();
        }

        try {
            var root = objectMapper.readTree(rawOlsJson);
            var orderNumber = root.path("number").asString("");
            if (orderNumber.isBlank()) {
                log.warn("OLS payload missing 'number' attribute");
                return Optional.empty();
            }

            if (!isEmailVerified(root, sessionEmail)) {
                log.warn("Zero-trust email verification failed for orderNumber={}", orderNumber);
                return Optional.empty();
            }

            var firstLine = root.path("lines").path(0);
            var firstLineStatus = firstLine.path("statuses").path(0);
            var firstShipment = root.path("shipment").path("shipments").path(0);

            var summary = TenPointOrderSummary.builder()
                    .orderNumber(orderNumber)
                    .orderStatus(root.path("status").asString("UNKNOWN"))
                    .orderDate(root.path("date").asString(""))
                    .fulfillmentAndDelivery(buildDeliverySummary(root, firstShipment, firstLine))
                    .carrierAndService(resolveCarrierService(root, firstLine))
                    .itemsSummary(buildItemsSummary(root.path("lines")))
                    .isCancellable(root.path("isCancellable").asBoolean(false))
                    .isReturnableAndReason(formatReturnEligibility(root, firstLineStatus))
                    .isExchangeable(root.path("isExchangeable").asBoolean(false))
                    .returnWindowAndTrackerLink(buildReturnAndLinkSummary(root, firstLine))
                    .build();

            return Optional.of(summary);

        } catch (Exception ex) {
            log.error("Failed to transform raw OLS payload into 10-point contract: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private boolean isEmailVerified(JsonNode root, String sessionEmail) {
        if (sessionEmail == null || sessionEmail.isBlank()) {
            return false;
        }
        var onFileEmail = root.path("customer").path("email").asString("");
        return !onFileEmail.isBlank() && onFileEmail.equalsIgnoreCase(sessionEmail.trim());
    }

    private String buildDeliverySummary(JsonNode root, JsonNode firstShipment, JsonNode firstLine) {
        var fulfillment = root.path("fulfillmentMethod").asString("Inline");
        var actualDelivery = firstShipment.path("actualDates").path("delivery").asString("");
        var expectedDelivery = firstLine.path("expectedDates").path("delivery").asString("");
        var deliveryTimestamp = actualDelivery.isBlank() ? "Pending" : actualDelivery;

        return switch (fulfillment.toLowerCase()) {
            case "clickandcollect" -> {
                var storeName = root.path("shipment").path("collectionPoint").path("name").asString("Selected Store");
                yield "ClickAndCollect (%s) | ActualDelivery=%s | ExpectedDelivery=%s"
                        .formatted(storeName, deliveryTimestamp, expectedDelivery);
            }
            default -> "%s | ActualDelivery=%s | ExpectedDelivery=%s"
                    .formatted(fulfillment, deliveryTimestamp, expectedDelivery);
        };
    }

    private String resolveCarrierService(JsonNode root, JsonNode firstLine) {
        var carrierCode = firstLine.path("carrierServiceCode").asString("NONE");
        var shippingMethod = root.path("shipment").path("deliveryInformation").path(0)
                .path("shippingMethodName").asString("");
        return shippingMethod.isBlank() ? carrierCode : carrierCode + " (" + shippingMethod + ")";
    }

    private String buildItemsSummary(JsonNode linesNode) {
        if (!linesNode.isArray() || linesNode.isEmpty()) {
            return "No line items";
        }
        return StreamSupport.stream(linesNode.spliterator(), false)
                .map(line -> "[Pos %d] %s (SKU: %s, Color: %s, Size: %s, Qty: %d)".formatted(
                        line.path("number").asInt(1),
                        line.path("productName").asString(""),
                        line.path("sku").asString(""),
                        line.path("color").asString(""),
                        line.path("productLiteralSize").asString(""),
                        line.path("orderedQuantity").asInt(1)))
                .collect(Collectors.joining(" | "));
    }

    private String formatReturnEligibility(JsonNode root, JsonNode firstLineStatus) {
        boolean isReturnable = root.path("isReturnable").asBoolean(false);
        var reason = firstLineStatus.path("nonReturnableReason").asString(isReturnable ? "ELIGIBLE" : "INELIGIBLE");
        return isReturnable + " (Reason: " + reason + ")";
    }

    private String buildReturnAndLinkSummary(JsonNode root, JsonNode firstLine) {
        var returnUntil = firstLine.path("additionalDates").path("returnable").path("to").asString("N/A");
        var encodedOrderId = URLEncoder.encode(root.path("id").asString(""), StandardCharsets.UTF_8);
        return "ReturnableUntil=%s | OrderTrackerLink=%s%s"
                .formatted(returnUntil, ORDER_TRACKER_BASE_URL, encodedOrderId);
    }
}