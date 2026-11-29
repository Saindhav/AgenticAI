package com.connector.agent.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

public class AwsSecretsManagerEnvironmentPostProcessor implements EnvironmentPostProcessor {

    private static final String SECRET_NAME = "stylekart/agent-connector/prod";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String region = environment.getProperty("spring.ai.bedrock.aws.region", "us-east-1");
        try (SecretsManagerClient client = SecretsManagerClient.builder()
                .region(Region.of(region))
                .build()) {

            String secretJson = client.getSecretValue(GetSecretValueRequest.builder()
                    .secretId(SECRET_NAME)
                    .build()).secretString();

            Map<String, Object> secrets = new ObjectMapper().readValue(
                    secretJson, new TypeReference<>() {});

            environment.getPropertySources().addFirst(
                    new MapPropertySource("awsSecretsManager", secrets));
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "Failed to load required secrets from AWS Secrets Manager: " + SECRET_NAME, ex);
        }
    }
}