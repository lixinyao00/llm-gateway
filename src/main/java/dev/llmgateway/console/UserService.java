package dev.llmgateway.console;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import dev.llmgateway.auth.KeyAuthenticator;
import dev.llmgateway.billing.QuotaAccounts;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.mapper.QuotaLedgerMapper;
import dev.llmgateway.mapper.SysUserMapper;
import dev.llmgateway.mapper.VirtualApiKeyMapper;
import dev.llmgateway.model.QuotaLedger;
import dev.llmgateway.model.SysUser;
import dev.llmgateway.model.VirtualApiKey;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class UserService {
    private final SysUserMapper users;
    private final VirtualApiKeyMapper keys;
    private final QuotaLedgerMapper ledger;
    private final QuotaAccounts quota;
    private final KeyAuthenticator authenticator;

    public UserService(SysUserMapper users, VirtualApiKeyMapper keys, QuotaLedgerMapper ledger,
                       QuotaAccounts quota, KeyAuthenticator authenticator) {
        this.users = users;
        this.keys = keys;
        this.ledger = ledger;
        this.quota = quota;
        this.authenticator = authenticator;
    }

    public List<UserView> list(Long id, String status) {
        return users.selectList(new QueryWrapper<SysUser>().eq(id != null, "id", id)
                        .eq(status != null, "status", status).orderByDesc("id"))
                .stream().map(this::view).toList();
    }

    public UserView view(SysUser user) {
        return UserView.from(user, quota.usage(QuotaAccounts.user(user.id)));
    }

    @Transactional(timeout = 10)
    public UserView changeQuota(long id, long limit) {
        SysUser user = requireLocked(id);
        long previous = user.quotaLimitMicros;
        List<VirtualApiKey> owned = owned(id);
        if (limit == previous) {
            quota.changeCap(QuotaAccounts.user(id), user.quotaUsedMicros, previous, limit, user.version);
            authenticator.invalidateOnChange(owned.stream().map(key -> key.keyHash).toList());
            return view(user);
        }
        Instant now = Instant.now();
        var blocking = owned.stream().filter(key -> "ACTIVE".equals(key.status) && !key.expiredAt(now))
                .filter(key -> key.quotaLimitMicros > limit).map(key -> "#" + key.id).toList();
        if (!blocking.isEmpty()) {
            String ids = blocking.stream().limit(8).collect(Collectors.joining(", "));
            if (blocking.size() > 8) {
                ids += " …";
            }
            throw new ApiException(409, "key_limits_exceed_account", "请先降低仍生效的子 Key 配额（" + ids + "）");
        }
        quota.changeCap(QuotaAccounts.user(id), user.quotaUsedMicros, previous, limit, user.version);
        authenticator.invalidateOnChange(owned.stream().map(key -> key.keyHash).toList());
        if (users.changeQuota(id, limit, user.version) != 1) {
            throw new ApiException(409, "quota_conflict", "Limit is below recorded quota usage");
        }
        user.quotaLimitMicros = limit;
        QuotaLedger grant = new QuotaLedger();
        grant.requestId = UUID.randomUUID().toString();
        grant.userId = id;
        grant.type = "GRANT";
        grant.deltaMicros = limit - previous;
        grant.balanceAfterMicros = limit - user.quotaUsedMicros;
        ledger.insert(grant);
        return view(user);
    }

    @Transactional(timeout = 10)
    public UserView changeStatus(long actorId, long id, String status) {
        if (!List.of("ACTIVE", "DISABLED").contains(status)) {
            throw ApiException.invalid("Invalid user status");
        }
        if (actorId == id && "DISABLED".equals(status)) {
            throw ApiException.invalid("Cannot disable the current administrator");
        }
        SysUser user = requireLocked(id);
        authenticator.invalidateOnChange(owned(id).stream().map(key -> key.keyHash).toList());
        users.update(null, new UpdateWrapper<SysUser>().eq("id", id).set("status", status)
                .set("updated_at", Instant.now()).setSql("version = version + 1"));
        user.status = status;
        return view(user);
    }

    private List<VirtualApiKey> owned(long id) {
        return keys.selectList(new QueryWrapper<VirtualApiKey>().eq("user_id", id));
    }

    private SysUser requireLocked(long id) {
        SysUser user = users.lock(id);
        if (user == null) {
            throw ApiException.missing("User not found");
        }
        return user;
    }

    public record UserView(long id, String username, String role, String status,
                           long quotaLimitMicros, long quotaUsedMicros, long remainingMicros) {
        static UserView from(SysUser user, Long liveUsed) {
            long used = liveUsed == null ? user.quotaUsedMicros : liveUsed;
            return new UserView(user.id, user.username, user.role, user.status,
                    user.quotaLimitMicros, used, Math.max(0, user.quotaLimitMicros - used));
        }
    }
}
