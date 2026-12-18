package dev.llmgateway.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties("app")
public record AppProperties(@NotBlank String jwtSecret, @NotBlank String adminUsername,
                            @NotBlank String adminPassword, @Min(0) @Max(MAX_QUOTA) long initialQuotaMicros,
                            @Min(1) int failureThreshold, Duration breakerCooldown,
                            boolean baseline, boolean relayEnabled) {
    public static final long MAX_QUOTA = 1_000_000_000_000L;
}
