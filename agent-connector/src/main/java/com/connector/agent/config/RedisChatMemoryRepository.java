package com.connector.agent.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Repository
@RequiredArgsConstructor
public class RedisChatMemoryRepository implements ChatMemoryRepository {

    private static final String KEY_PREFIX = "stylekart:chat:memory:";
    private static final Duration SESSION_TTL = Duration.ofMinutes(30);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public record StoredMessage(String role, String content) {}

    @Override
    public List<String> findConversationIds() {
        var keys = redisTemplate.keys(KEY_PREFIX + "*");
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        return keys.stream()
                .map(k -> k.substring(KEY_PREFIX.length()))
                .toList();
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        String key = KEY_PREFIX + conversationId;
        List<String> rawEntries = redisTemplate.opsForList().range(key, 0, -1);
        if (rawEntries == null || rawEntries.isEmpty()) {
            return List.of();
        }

        List<Message> messages = new ArrayList<>(rawEntries.size());
        for (String json : rawEntries) {
            try {
                StoredMessage stored = objectMapper.readValue(json, StoredMessage.class);
                if (stored.content() == null || stored.content().isBlank()) {
                    continue;
                }
                if (MessageType.USER.name().equals(stored.role())) {
                    messages.add(new UserMessage(stored.content()));
                } else if (MessageType.ASSISTANT.name().equals(stored.role())) {
                    messages.add(new AssistantMessage(stored.content()));
                }
            } catch (Exception ex) {
                log.warn("Skipping corrupted Redis chat memory entry [conversationId={}]", conversationId, ex);
            }
        }
        return messages;
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        String key = KEY_PREFIX + conversationId;
        redisTemplate.delete(key);

        if (messages == null || messages.isEmpty()) {
            return;
        }

        List<String> serialized = new ArrayList<>(messages.size());
        for (Message msg : messages) {
            if (msg.getMessageType() != MessageType.USER && msg.getMessageType() != MessageType.ASSISTANT) {
                continue;
            }
            String cleanContent = sanitizeForStorage(msg.getText());
            if (cleanContent.isBlank()) {
                continue;
            }
            try {
                serialized.add(objectMapper.writeValueAsString(
                        new StoredMessage(msg.getMessageType().name(), cleanContent)));
            } catch (Exception ex) {
                log.error("Failed to serialize chat message for Redis [conversationId={}]", conversationId, ex);
            }
        }

        if (!serialized.isEmpty()) {
            redisTemplate.opsForList().rightPushAll(key, serialized);
            redisTemplate.expire(key, SESSION_TTL);
        }
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        redisTemplate.delete(KEY_PREFIX + conversationId);
    }

    private String sanitizeForStorage(String text) {
        if (text == null) {
            return "";
        }
        // Strip transient [Session Context -> ...] header so verified emails are never persisted in Redis
        if (text.contains("Customer Message:")) {
            return text.substring(text.indexOf("Customer Message:") + "Customer Message:".length()).trim();
        }
        return text.trim();
    }
}