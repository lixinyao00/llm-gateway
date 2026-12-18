package dev.llmgateway.auth;

import java.time.Instant;

public record KeyIdentity(long keyId, long userId, String allowedModels, int rpmLimit,
                          long keyLimit, long keyUsed, long keyVersion, long userLimit, long userUsed, long userVersion,
                          Instant expiresAt) {
}
