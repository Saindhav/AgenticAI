package com.connector.agent.graph;

import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class StyleKartAgentState extends AgentState {

    public static final String CONTACT_ID = "contactId";
    public static final String EMAIL = "email";
    public static final String MARKET = "market";
    public static final String USER_QUERY = "userQuery";
    public static final String ROUTE = "route";
    public static final String RETRIEVED_CONTEXT = "retrievedContext";
    public static final String RETRIEVAL_ATTEMPTS = "retrievalAttempts";
    public static final String FINAL_REPLY = "finalReply";
    public static final String HANDOVER_REQUIRED = "handoverRequired";
    public static final String EXECUTION_PATH = "executionPath";

    public static final Map<String, Channel<?>> SCHEMA = Map.of(
            EXECUTION_PATH, Channels.appender(ArrayList::new)
    );

    public StyleKartAgentState(Map<String, Object> initData) {
        super(initData);
    }

    public String contactId() {
        return this.<String>value(CONTACT_ID).orElse("anonymous");
    }

    public String email() {
        return this.<String>value(EMAIL).orElse("");
    }

    public String market() {
        return this.<String>value(MARKET).orElse("NAM");
    }

    public String userQuery() {
        return this.<String>value(USER_QUERY).orElse("");
    }

    public String route() {
        return this.<String>value(ROUTE).orElse("ESCALATE");
    }

    public String retrievedContext() {
        return this.<String>value(RETRIEVED_CONTEXT).orElse("");
    }

    public int retrievalAttempts() {
        return this.<Integer>value(RETRIEVAL_ATTEMPTS).orElse(0);
    }

    public String finalReply() {
        return this.<String>value(FINAL_REPLY).orElse("");
    }

    public boolean handoverRequired() {
        return this.<Boolean>value(HANDOVER_REQUIRED).orElse(false);
    }

    public List<String> executionPath() {
        return this.<List<String>>value(EXECUTION_PATH).orElse(List.of());
    }
}