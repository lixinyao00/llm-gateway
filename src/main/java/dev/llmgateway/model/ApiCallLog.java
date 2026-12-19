package dev.llmgateway.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("api_call_log")
public class ApiCallLog {
    public static final String ESTIMATED_USAGE = "Upstream usage missing, charged estimate";
    public static final String RECOVERED_RESERVATION = "Reservation recovered after request deadline";

    @TableId(type = IdType.AUTO)
    public Long id;
    public String requestId;
    public String model;
    public String errorMsg;
    public Long userId;
    public Long keyId;
    public Long channelId;
    public Long promptTokens;
    public Long cachedTokens;
    public Long completionTokens;
    public Long costMicros;
    public Long latencyMs;
    public Integer httpStatus;
    public Boolean streamMode;
    public Instant createdAt;

    public boolean isEstimatedCharge() {
        return costMicros != null && costMicros > 0 && errorMsg != null
                && (errorMsg.contains(ESTIMATED_USAGE) || errorMsg.contains(RECOVERED_RESERVATION));
    }
}
