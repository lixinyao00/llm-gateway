package dev.llmgateway.billing;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.Instant;

public record AuditEvent(String requestId, long userId, long keyId, Long channelId, String model,
                         long promptTokens, long cachedTokens, long completionTokens, long costMicros, long latencyMs,
                         int httpStatus, boolean streamMode, String errorMsg, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant createdAt) {
}
