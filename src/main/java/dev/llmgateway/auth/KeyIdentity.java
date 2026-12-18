package dev.llmgateway.auth;

import java.time.Instant;

public record KeyIdentity(long keyId, long userId, String allowedModels, int rpmLimit,
                          long keyLimit, long keyUsed, long userLimit, long userUsed, Instant expiresAt) {
}
