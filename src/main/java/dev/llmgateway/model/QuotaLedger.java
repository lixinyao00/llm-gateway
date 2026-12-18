package dev.llmgateway.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("quota_ledger")
public class QuotaLedger {
    @TableId(type = IdType.AUTO)
    public Long id;
    public String requestId;
    public String type;
    public Long userId;
    public Long keyId;
    public Long deltaMicros;
    public Long balanceAfterMicros;
    public Instant createdAt;
}
