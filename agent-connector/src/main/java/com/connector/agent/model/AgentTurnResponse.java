package com.connector.agent.model;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

public record AgentTurnResponse(
        @JsonPropertyDescription("Internal chain-of-thought reasoning about customer intent, verification, and tool results. Never shown to the customer.")
        String thinking,
        @JsonPropertyDescription("Concise, polite customer-facing reply in plain prose (1-3 sentences). Must not contain XML tags.")
        String customerMessage,
        @JsonPropertyDescription("Detected customer intent: GREETING, WISMO, CANCEL, RETURN, EXCHANGE, POLICY, or ESCALATE.")
        String detectedIntent,
        @JsonPropertyDescription("True ONLY when the customer explicitly asks for a human agent or requires escalation outside self-service.")
        boolean handoverRequired)
{}
