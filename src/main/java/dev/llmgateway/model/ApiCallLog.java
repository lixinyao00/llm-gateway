package dev.llmgateway.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("api_call_log")
public class ApiCallLog {
    @TableId(type = IdType.AUTO)
    public Long id;
    public String requestId;
    public String model;
    public String errorMsg;
    public Long userId;
    public Long keyId;
    public Long channelId;
    public Long promptTokens;
    public Long completionTokens;
    public Long costMicros;
    public Long latencyMs;
    public Integer httpStatus;
    public Boolean streamMode;
    public Instant createdAt;
}
