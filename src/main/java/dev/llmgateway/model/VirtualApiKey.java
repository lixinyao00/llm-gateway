package dev.llmgateway.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("virtual_api_key")
public class VirtualApiKey {
    @TableId(type = IdType.AUTO)
    public Long id;
    public Long userId;
    public Long quotaLimitMicros;
    public Long quotaUsedMicros;
    public Long version;
    public String keyName;
    public String keyPrefix;
    public String keyHash;
    public String allowedModels;
    public String status;
    public Integer rpmLimit;
    public Instant expiresAt;
    public Instant createdAt;
    public Instant updatedAt;

    public boolean expiredAt(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }
}
