package dev.llmgateway.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("sys_user")
public class SysUser {
    @TableId(type = IdType.AUTO)
    public Long id;
    public String username;
    public String passwordHash;
    public String role;
    public String status;
    public Long quotaLimitMicros;
    public Long quotaUsedMicros;
    public Long version;
    public Instant createdAt;
    public Instant updatedAt;
}
