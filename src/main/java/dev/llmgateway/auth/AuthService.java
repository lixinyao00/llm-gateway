package dev.llmgateway.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.config.AppProperties;
import dev.llmgateway.mapper.QuotaLedgerMapper;
import dev.llmgateway.mapper.SysUserMapper;
import dev.llmgateway.model.QuotaLedger;
import dev.llmgateway.model.SysUser;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {
    private final SysUserMapper users;
    private final QuotaLedgerMapper ledger;
    private final AppProperties settings;
    private final JwtTokens tokens;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String missingUserHash = passwords.encode(UUID.randomUUID().toString());

    public AuthService(SysUserMapper users, QuotaLedgerMapper ledger, AppProperties settings, JwtTokens tokens) {
        this.users = users;
        this.ledger = ledger;
        this.settings = settings;
        this.tokens = tokens;
    }

    @Transactional
    public SysUser register(String username, String password) {
        checkPassword(password);
        SysUser user = newUser(normalize(username), password, "USER", settings.initialQuotaMicros());
        try {
            users.insert(user);
        } catch (DuplicateKeyException error) {
            throw new ApiException(409, "username_taken", "Username is already registered");
        }
        QuotaLedger grant = new QuotaLedger();
        grant.requestId = UUID.randomUUID().toString();
        grant.userId = user.id;
        grant.type = "GRANT";
        grant.deltaMicros = user.quotaLimitMicros;
        grant.balanceAfterMicros = user.quotaLimitMicros;
        ledger.insert(grant);
        return user;
    }

    public String login(String username, String password) {
        checkPassword(password);
        SysUser user = find(normalize(username));
        boolean matches = passwords.matches(password, user == null ? missingUserHash : user.passwordHash);
        if (!matches || user == null || !"ACTIVE".equals(user.status)) {
            throw new ApiException(401, "invalid_credentials", "Invalid username or password");
        }
        return tokens.issue(user.id, user.role);
    }

    public SysUser active(long id) {
        SysUser user = users.selectById(id);
        if (user == null || !"ACTIVE".equals(user.status)) {
            throw ApiException.unauthorized();
        }
        return user;
    }

    public void bootstrapAdmin() {
        checkPassword(settings.adminPassword());
        String username = normalize(settings.adminUsername());
        SysUser existing = find(username);
        if (existing == null) {
            try {
                users.insert(newUser(username, settings.adminPassword(), "ADMIN", 0));
                return;
            } catch (DuplicateKeyException concurrentStartup) {
                existing = find(username);
            }
        }
        if (existing == null || !"ADMIN".equals(existing.role)) {
            throw new IllegalStateException("ADMIN_USERNAME is already used by a regular account");
        }
    }

    private SysUser find(String username) {
        return users.selectOne(new QueryWrapper<SysUser>().eq("username", username));
    }

    private SysUser newUser(String username, String password, String role, long quota) {
        SysUser user = new SysUser();
        user.username = username;
        user.passwordHash = passwords.encode(password);
        user.role = role;
        user.status = "ACTIVE";
        user.quotaLimitMicros = quota;
        user.quotaUsedMicros = 0L;
        user.version = 0L;
        return user;
    }

    private static String normalize(String username) {
        String normalized = username.strip().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9_.-]{3,40}")) {
            throw ApiException.invalid("Username must be 3–40 ASCII letters, digits, dots, underscores or hyphens");
        }
        return normalized;
    }

    private static void checkPassword(String password) {
        if (password.length() < 8 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw ApiException.invalid("Password must be at least 8 characters and at most 72 UTF-8 bytes");
        }
    }
}
