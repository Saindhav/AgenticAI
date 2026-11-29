package com.connector.agent.tools;

import com.connector.agent.service.OrderDynamoRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTools {

    private final OrderDynamoRepository orderRepository;

    @Tool(description = "Look up an order in StyleKart OLS/DynamoDB and return the sanitized 10-Point Order Summary. Requires orderNumber (e.g., SK-10001) and email.")
    public String getOrderStatus(
            @ToolParam(description = "StyleKart Order Number, e.g., SK-10001, SK-10002, or SK-10003") String orderNumber,
            @ToolParam(description = "Customer email address used for silent or explicit verification") String email) {

        log.info(">>> BEDROCK TOOL CALL: getOrderStatus(orderNumber={}, email=[REDACTED])", orderNumber);

        return orderRepository.findSanitizedOrder(orderNumber, email)
                .map(summary -> "ORDER_10_POINT_SUMMARY:\n" + summary.toPromptString())
                .orElse("VERIFICATION_OR_LOOKUP_FAILED: Order not found or email verification failed for orderNumber=" + orderNumber);
    }

    @Tool(description = "Initiate an order cancellation if 7_IsCancellable is true.")
    public String cancelOrder(
            @ToolParam(description = "StyleKart Order Number, e.g., SK-10003") String orderNumber,
            @ToolParam(description = "Verified customer email address") String email) {

        log.info(">>> BEDROCK TOOL CALL: cancelOrder(orderNumber={}, email=[REDACTED])", orderNumber);

        return orderRepository.findSanitizedOrder(orderNumber, email)
                .map(summary -> summary.isCancellable()
                        ? "CANCELLATION_INITIATED: Order " + summary.orderNumber() + " has been cancelled."
                        : "CANCELLATION_INELIGIBLE: Order " + summary.orderNumber() + " is in status " + summary.orderStatus()
                        + " and cannot be cancelled. Returnable=" + summary.isReturnableAndReason())
                .orElse("CANCELLATION_DENIED: Order not found or email verification failed.");
    }

    @Tool(description = "Initiate a self-service return if 8_IsReturnableAndReason starts with true.")
    public String initiateReturn(
            @ToolParam(description = "StyleKart Order Number, e.g., SK-10002") String orderNumber,
            @ToolParam(description = "Verified customer email address") String email) {

        log.info(">>> BEDROCK TOOL CALL: initiateReturn(orderNumber={}, email=[REDACTED])", orderNumber);

        return orderRepository.findSanitizedOrder(orderNumber, email)
                .map(summary -> summary.isReturnableAndReason().startsWith("true")
                        ? "RETURN_ELIGIBLE: Direct the customer to start their return via [order-details-link] (" + summary.returnWindowAndTrackerLink() + ")."
                        : "RETURN_INELIGIBLE: Order " + summary.orderNumber() + " is not eligible for return (" + summary.isReturnableAndReason() + ").")
                .orElse("RETURN_DENIED: Order not found or email verification failed.");
    }

    @Tool(description = "Initiate a free size exchange if 9_IsExchangeable is true.")
    public String initiateExchange(
            @ToolParam(description = "StyleKart Order Number, e.g., SK-10002") String orderNumber,
            @ToolParam(description = "Verified customer email address") String email) {

        log.info(">>> BEDROCK TOOL CALL: initiateExchange(orderNumber={}, email=[REDACTED])", orderNumber);

        return orderRepository.findSanitizedOrder(orderNumber, email)
                .map(summary -> summary.isExchangeable()
                        ? "EXCHANGE_ELIGIBLE: Order " + summary.orderNumber() + " qualifies for a free size exchange via [order-details-link] (" + summary.returnWindowAndTrackerLink() + ")."
                        : "EXCHANGE_INELIGIBLE: Order " + summary.orderNumber() + " is not eligible for an exchange (" + summary.isReturnableAndReason() + ").")
                .orElse("EXCHANGE_DENIED: Order not found or email verification failed.");
    }
}