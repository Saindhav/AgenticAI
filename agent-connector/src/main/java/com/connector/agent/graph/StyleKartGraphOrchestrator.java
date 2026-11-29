package com.connector.agent.graph;

import com.connector.agent.advisor.BedrockGuardrailAdvisor;
import com.connector.agent.advisor.LlmOpsTelemetryAdvisor;
import com.connector.agent.advisor.PromptInjectionGuardAdvisor;
import com.connector.agent.tools.OrderTools;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

@Slf4j
@Service
public class StyleKartGraphOrchestrator {

    private final ChatClient routerClient;
    private final ChatClient workerClient;
    private final VectorStore vectorStore;
    private CompiledGraph<StyleKartAgentState> compiledGraph;

    public StyleKartGraphOrchestrator(
            ChatClient.Builder chatClientBuilder,
            VectorStore vectorStore,
            OrderTools orderTools,
            LlmOpsTelemetryAdvisor telemetryAdvisor,
            PromptInjectionGuardAdvisor injectionGuardAdvisor,
            BedrockGuardrailAdvisor guardrailAdvisor) {

        this.vectorStore = vectorStore;

        // Lightweight router client (no tools needed for fast intent triage)
        this.routerClient = chatClientBuilder.clone()
                .defaultAdvisors(telemetryAdvisor, injectionGuardAdvisor)
                .build();

        // Worker client equipped with OrderTools + full security/FinOps advisors
        this.workerClient = chatClientBuilder.clone()
                .defaultTools(orderTools)
                .defaultAdvisors(telemetryAdvisor, injectionGuardAdvisor, guardrailAdvisor)
                .build();
    }

    @PostConstruct
    public void initGraph() throws GraphStateException {
        AsyncNodeAction<StyleKartAgentState> supervisorNode = node_async(this::runSupervisor);
        AsyncNodeAction<StyleKartAgentState> policyRagNode = node_async(this::runSelfCorrectingPolicyRag);
        AsyncNodeAction<StyleKartAgentState> orderAgentNode = node_async(this::runOrderAgent);
        AsyncNodeAction<StyleKartAgentState> escalationNode = node_async(this::runHumanEscalation);

        AsyncEdgeAction<StyleKartAgentState> routeEdge = edge_async(state -> state.route());

        this.compiledGraph = new StateGraph<>(StyleKartAgentState.SCHEMA, StyleKartAgentState::new)
                .addNode("supervisor", supervisorNode)
                .addNode("policy_rag", policyRagNode)
                .addNode("order_agent", orderAgentNode)
                .addNode("human_escalation", escalationNode)
                .addEdge(START, "supervisor")
                .addConditionalEdges("supervisor", routeEdge, Map.of(
                        "POLICY", "policy_rag",
                        "ORDER", "order_agent",
                        "ESCALATE", "human_escalation"
                ))
                .addEdge("policy_rag", END)
                .addEdge("order_agent", END)
                .addEdge("human_escalation", END)
                .compile();

        log.info("LangGraph4j StyleKart multi-agent StateGraph compiled successfully.");
    }

    public StyleKartAgentState execute(String contactId, String email, String market, String userQuery) {
        Map<String, Object> initialState = Map.of(
                StyleKartAgentState.CONTACT_ID, contactId,
                StyleKartAgentState.EMAIL, email,
                StyleKartAgentState.MARKET, market == null || market.isBlank() ? "NAM" : market.toUpperCase(),
                StyleKartAgentState.USER_QUERY, userQuery,
                StyleKartAgentState.RETRIEVAL_ATTEMPTS, 0
        );

        return compiledGraph.invoke(initialState)
                .orElseThrow(() -> new IllegalStateException("LangGraph4j execution returned empty state"));
    }

    /**
     * Node 1: Supervisor / Intent Router
     */
    private Map<String, Object> runSupervisor(StyleKartAgentState state) {
        String query = state.userQuery();
        log.info("[LangGraph4j:Supervisor] Classifying intent for contactId={}, market={}", state.contactId(), state.market());

        String classificationPrompt = """
                You are an intent router for StyleKart customer support.
                Classify the customer message into EXACTLY ONE of these three tokens:
                - POLICY : questions about return policies, refunds, exchanges, shipping rules, Click & Collect, or store rules.
                - ORDER  : questions checking specific order status, tracking, or cancelling a specific order (e.g., SK-10001).
                - ESCALATE : complaints, legal threats, damaged items requiring manual review, or requests to speak to a human agent.

                Reply with ONLY the single word (POLICY, ORDER, or ESCALATE). No punctuation or explanation.
                Customer Message: %s
                """.formatted(query);

        String rawRoute = routerClient.prompt()
                .user(classificationPrompt)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, state.contactId()))
                .call()
                .content();

        // If PromptInjectionGuardAdvisor short-circuited the router call, return its safe refusal directly
        if (rawRoute != null && rawRoute.startsWith("I can only help with StyleKart")) {
            return Map.of(
                    StyleKartAgentState.ROUTE, "ESCALATE",
                    StyleKartAgentState.FINAL_REPLY, rawRoute,
                    StyleKartAgentState.HANDOVER_REQUIRED, false,
                    StyleKartAgentState.EXECUTION_PATH, "supervisor(blocked)"
            );
        }

        String normalizedRoute = "ESCALATE";
        if (rawRoute != null) {
            String upper = rawRoute.trim().toUpperCase();
            if (upper.contains("POLICY")) normalizedRoute = "POLICY";
            else if (upper.contains("ORDER")) normalizedRoute = "ORDER";
        }

        log.info("[LangGraph4j:Supervisor] Routed to -> {}", normalizedRoute);
        return Map.of(
                StyleKartAgentState.ROUTE, normalizedRoute,
                StyleKartAgentState.EXECUTION_PATH, "supervisor->" + normalizedRoute
        );
    }

    /**
     * Node 2: Self-Correcting Market-Isolated RAG Node (Retrieve -> Grade -> Query Rewrite Loop)
     */
    private Map<String, Object> runSelfCorrectingPolicyRag(StyleKartAgentState state) {
        String market = state.market();
        String searchQuery = state.userQuery();
        int attempts = 0;
        List<Document> marketChunks = List.of();

        while (attempts < 2) {
            attempts++;
            log.info("[LangGraph4j:PolicyRAG] Attempt #{} searching RedisVectorStore [market={}, query='{}']",
                    attempts, market, searchQuery);

            List<Document> hits = vectorStore.similaritySearch(
                    SearchRequest.builder()
                            .query(searchQuery)
                            .topK(6)
                            .similarityThreshold(0.30)
                            .build()
            );

            marketChunks = (hits == null) ? List.of() : hits.stream()
                    .filter(doc -> market.equalsIgnoreCase(String.valueOf(doc.getMetadata().getOrDefault("market", ""))))
                    .limit(3)
                    .toList();

            if (!marketChunks.isEmpty()) {
                break;
            }

            // Self-Correction: Rewrite user query into canonical policy keywords before retry
            if (attempts == 1) {
                log.warn("[LangGraph4j:PolicyRAG] Low-confidence miss on attempt #1 — rewriting query via Nova Pro...");
                String rewritten = routerClient.prompt()
                        .user("Rewrite this customer question into 4-6 concise e-commerce policy search keywords (return, refund, exchange, shipping, click and collect): " + searchQuery)
                        .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, state.contactId()))
                        .call()
                        .content();
                if (rewritten != null && !rewritten.isBlank()) {
                    searchQuery = rewritten.trim();
                }
            }
        }

        if (marketChunks.isEmpty()) {
            return Map.of(
                    StyleKartAgentState.RETRIEVAL_ATTEMPTS, attempts,
                    StyleKartAgentState.FINAL_REPLY, "I could not find an official StyleKart policy for the " + market + " market matching your question. Would you like me to connect you with a support specialist?",
                    StyleKartAgentState.HANDOVER_REQUIRED, true,
                    StyleKartAgentState.EXECUTION_PATH, "policy_rag(miss_after_" + attempts + ")"
            );
        }

        String groundedContext = marketChunks.stream()
                .map(Document::getText)
                .collect(Collectors.joining("\n---\n"));

        String systemPolicyPrompt = """
                You are StyleKart's Policy Specialist for the %s market.
                Answer the customer's question using ONLY the verified policy context below.
                Do NOT invent rules or mix policies from other regions.

                Verified %s Policy Context:
                %s
                """.formatted(market, market, groundedContext);

        String answer = workerClient.prompt()
                .system(systemPolicyPrompt)
                .user(state.userQuery())
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, state.contactId()))
                .call()
                .content();

        return Map.of(
                StyleKartAgentState.RETRIEVED_CONTEXT, groundedContext,
                StyleKartAgentState.RETRIEVAL_ATTEMPTS, attempts,
                StyleKartAgentState.FINAL_REPLY, answer != null ? answer.trim() : "",
                StyleKartAgentState.HANDOVER_REQUIRED, false,
                StyleKartAgentState.EXECUTION_PATH, "policy_rag(attempts=" + attempts + ")"
        );
    }

    /**
     * Node 3: Specialized Order Operations Sub-Agent
     */
    private Map<String, Object> runOrderAgent(StyleKartAgentState state) {
        log.info("[LangGraph4j:OrderAgent] Executing order workflow for contactId={}", state.contactId());

        String orderPrompt = """
                You are StyleKart's Order Operations Specialist.
                Verified Customer Email: %s
                Market: %s

                Use your order tools (getOrderStatus / cancelOrder) to answer the customer's request accurately.
                Always pass the Verified Customer Email to the tool. Never fabricate order statuses.

                Customer Message: %s
                """.formatted(state.email(), state.market(), state.userQuery());

        String reply = workerClient.prompt()
                .user(orderPrompt)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, state.contactId()))
                .call()
                .content();

        return Map.of(
                StyleKartAgentState.FINAL_REPLY, reply != null ? reply.trim() : "",
                StyleKartAgentState.HANDOVER_REQUIRED, false,
                StyleKartAgentState.EXECUTION_PATH, "order_agent"
        );
    }

    /**
     * Node 4: Human-in-the-Loop Escalation Node
     */
    private Map<String, Object> runHumanEscalation(StyleKartAgentState state) {
        if (!state.finalReply().isBlank()) {
            // Already populated (e.g., pre-flight injection block)
            return Map.of(StyleKartAgentState.EXECUTION_PATH, "human_escalation(skipped)");
        }
        log.warn("[LangGraph4j:Escalation] Escalating contactId={} to human specialist", state.contactId());
        return Map.of(
                StyleKartAgentState.FINAL_REPLY,
                "I'm connecting you with a StyleKart Customer Support Specialist who can review your case directly. Please hold on for a moment.",
                StyleKartAgentState.HANDOVER_REQUIRED, true,
                StyleKartAgentState.EXECUTION_PATH, "human_escalation"
        );
    }
}