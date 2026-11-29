package com.connector.agent.model;

import lombok.Builder;

/**
 * Immutable 10-Point Normalized Order Contract passed to the AI Agent.
 * Structurally excludes all PII (street address, phone, email) and monetary totals.
 */
@Builder
public record TenPointOrderSummary(
        String orderNumber,
        String orderStatus,
        String orderDate,
        String fulfillmentAndDelivery,
        String carrierAndService,
        String itemsSummary,
        boolean isCancellable,
        String isReturnableAndReason,
        boolean isExchangeable,
        String returnWindowAndTrackerLink
) {
    public String toPromptString() {
        return """
                1_OrderNumber: %s
                2_OrderStatus: %s
                3_OrderDate: %s
                4_FulfillmentAndDelivery: %s
                5_CarrierAndService: %s
                6_ItemsSummary: %s
                7_IsCancellable: %s
                8_IsReturnableAndReason: %s
                9_IsExchangeable: %s
                10_ReturnWindowAndTrackerLink: %s
                """.formatted(
                orderNumber,
                orderStatus,
                orderDate,
                fulfillmentAndDelivery,
                carrierAndService,
                itemsSummary,
                isCancellable,
                isReturnableAndReason,
                isExchangeable,
                returnWindowAndTrackerLink
        );
    }
}