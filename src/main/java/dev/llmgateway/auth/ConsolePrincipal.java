package dev.llmgateway.auth;

import dev.llmgateway.config.ApiException;

public record ConsolePrincipal(long userId, String role) {
    public static final String ATTRIBUTE = "consolePrincipal";

    public boolean admin() {
        return "ADMIN".equals(role);
    }

    public Long scope(Long requestedUserId) {
        if (admin()) {
            return requestedUserId;
        }
        if (requestedUserId != null && requestedUserId != userId) {
            throw ApiException.forbidden();
        }
        return userId;
    }
}
