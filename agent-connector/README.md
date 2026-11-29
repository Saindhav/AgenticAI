# Agent Connector

Agent Connector is a customer support service built with Java 21, Spring Boot 4, Spring AI, LangGraph4j, AWS Bedrock, DynamoDB, and Redis Stack. It handles support conversations through two side-by-side orchestration engines: a deterministic LangGraph4j state graph and a stateful Spring AI ReAct loop.

It covers core contact center workflows: order status lookup, simulated order cancellation, return/exchange eligibility links, market-specific policy RAG, and human-in-the-loop (HITL) escalation—backed by pre-flight prompt-injection guardrails, Redis conversation memory, a market-scoped semantic cache, and FinOps token telemetry.

## Architecture

```text
                    Agent-Connector Console (index.html)
                                  |
              +-------------------+-------------------+
              |                                       |
     /api/v1/graph/chat                          /api/v1/chat
     LangGraph4j StateGraph                      Spring AI ReAct loop
              |                                       |
        SupervisorNode                         Advisor pipeline (in order)
     (intent and risk triage)                   1. LlmOpsTelemetryAdvisor
        |        |        |                     2. PromptInjectionGuardAdvisor
        |        |        |                     3. SemanticCacheAdvisor
   Policy RAG  Order    Human                   4. MessageChatMemoryAdvisor
   (self-      Agent    Escalation              5. BedrockGuardrailAdvisor
   correcting) (tools)  (HITL)                          |
        |        |                                      |
        +--------+------------------+-------------------+
                                    |
              AWS Bedrock + DynamoDB + Redis Stack
- Amazon Nova Pro (inference) & Titan Text Embeddings V2
- Amazon DynamoDB (order records) & AWS Secrets Manager (API keys)
- Local PII & prompt-leak output guardrails
- Redis Stack (vector store, semantic cache, and chat memory)
```

## What's inside

### Two conversation flows

- **LangGraph4j** (`/api/v1/graph/chat`): A supervisor node classifies each request and routes it to policy search, order tools, or human escalation. If the initial policy retrieval yields no market-matched results, the node rewrites the query into canonical policy keywords and retries once.
- **Spring AI** (`/api/v1/chat`): A stateful ReAct agent backed by `MessageWindowChatMemory` in Redis.

### Safeguards

- `PromptInjectionGuardAdvisor` inspects incoming payloads and length limits pre-flight before reaching Bedrock (blocking jailbreaks at 0 inference tokens).
- `BedrockGuardrailAdvisor` runs local output sanitization to redact credit card numbers, AWS access keys (`AKIA...`), and accidental system-prompt leaks.

### Market-specific policy search

Policy documents are embedded with Amazon Titan Text Embeddings V2 and stored in a Redis vector index (`stylekart-policy-index`). Similarity search retrieves top candidate chunks and **post-filters them by `market` metadata** in Java so `NAM` (30-day return window) and `SLAM` (15-day return window) policies remain isolated.

### Telemetry and caching

- `LlmOpsTelemetryAdvisor` logs latency, prompt/completion tokens, estimated USD cost, and `contactId` for every turn.
- `SemanticCacheAdvisor` caches answers to repeated FAQ queries in `stylekart-semantic-cache` scoped by market.

### Evaluation

`AgentEvaluationIT` is a 4-gate JUnit 5 integration suite validating graph routing accuracy, `NAM` vs. `SLAM` market isolation, LLM-as-a-Judge faithfulness, and prompt-injection defense.

## FinOps benchmark

Measured across local evaluation runs using **Amazon Nova Pro (`us.amazon.nova-pro-v1:0`)** and **Titan Text Embeddings V2** in **`us-east-1`** (averaged over 3 sample turns per path; actual latency and token counts vary by prompt length and AWS region):

| Execution path | Total tokens | Latency | Est. cost per turn | Cost reduction |
| --- | ---: | ---: | ---: | ---: |
| Single-agent ReAct (cold policy RAG) | ~7,667 | ~4,921 ms | $0.006662 | Baseline |
| LangGraph4j multi-agent (policy RAG) | ~1,467 | ~3,287 ms | $0.001556 | 76.6% |
| LangGraph4j multi-agent (human escalation) | ~148 | ~1,082 ms | $0.000128 | 98.1% |
| Semantic cache hit (paraphrased policy FAQ) | 0 | ~373 ms | $0.000000 | 100% |

## Project structure

```text
agent-connector/
├── docker-compose.yml        # Redis Stack (RediSearch, ReJSON, AOF persistence)
├── LICENSE                   # MIT License
├── pom.xml                   # Spring Boot 4, Spring AI, LangGraph4j, AWS SDK v2
└── src/
    ├── main/
    │   ├── java/com/connector/agent/
    │   │   ├── advisor/
    │   │   │   ├── BedrockGuardrailAdvisor.java      # Local output PII and leak sanitizer
    │   │   │   ├── LlmOpsTelemetryAdvisor.java       # Latency, tokens, and cost telemetry
    │   │   │   ├── PromptInjectionGuardAdvisor.java  # Pre-flight jailbreak and payload guard
    │   │   │   └── SemanticCacheAdvisor.java         # Market-scoped FAQ cache in Redis
    │   │   ├── config/
    │   │   │   ├── AgentPrompts.java                 # System prompt templates
    │   │   │   ├── AwsBedrockConfig.java             # Bedrock and DynamoDB client configuration
    │   │   │   ├── AwsSecretsEnvironmentPostProcessor.java # Loads Secrets Manager keys at startup
    │   │   │   ├── RedisChatMemoryRepository.java    # Redis-backed conversation memory store
    │   │   │   └── VectorStoreConfig.java            # Redis Stack vector index configuration
    │   │   ├── controller/
    │   │   │   ├── ChatController.java               # Spring AI endpoint (/api/v1/chat)
    │   │   │   └── GraphChatController.java          # LangGraph4j endpoint (/api/v1/graph/chat)
    │   │   ├── graph/
    │   │   │   ├── StyleKartAgentState.java          # Shared graph state and channels
    │   │   │   └── StyleKartGraphOrchestrator.java   # Supervisor, RAG, order, and HITL nodes
    │   │   ├── mapper/                               # Order payload JSON mappers
    │   │   ├── model/                                # Domain DTOs and order records
    │   │   ├── repository/
    │   │   │   └── OrderDynamoRepository.java        # DynamoDB order lookup repository
    │   │   ├── service/
    │   │   │   └── PolicyIngestionRunner.java        # Seeds market-specific policies at startup
    │   │   └── tools/
    │   │       ├── OrderTools.java                   # Order status, simulated cancel, and return links
    │   │       └── PolicyTools.java                  # Market post-filtered policy search
    │   └── resources/
    │       ├── application.yaml                      # Bedrock, Redis, AWS, and vector store config
    │       └── static/index.html                     # Console UI for testing both engines
    └── test/
        └── java/com/connector/agent/eval/
            └── AgentEvaluationIT.java                # 4-gate automated AI evaluation suite
```

## Getting started

### Prerequisites

- **Java 21+** and **Maven 3.9+**
- **Docker Desktop** or **Rancher Desktop** (for Redis Stack)
- **AWS Credentials** (`AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_REGION=us-east-1`) with Bedrock model access enabled for **Amazon Nova Pro** and **Titan Text Embeddings V2**, plus IAM permissions for `bedrock:InvokeModel`, `secretsmanager:GetSecretValue`, and `dynamodb:GetItem`.
- **AWS Secrets Manager:** Create secret `stylekart/agent-connector/prod` containing JSON key `stylekart.order-service.api-key` (required during Spring Boot startup).
- **Amazon DynamoDB:** Create table `stylekart-orders` with partition key `orderId` (`String`) and attribute `orderPayloadJson` (`String`), seeded with sample order `SK-10001` (used by `AgentEvaluationIT`).

### 1. Start Redis Stack

```bash
docker-compose up -d
```

### 2. Run the application

```bash
mvn spring-boot:run
```

Open `http://localhost:8080` to launch the Agent-Connector Console.

### 3. Run the evaluation suite

```bash
mvn test -Dtest=AgentEvaluationIT
```