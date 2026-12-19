package dev.llmgateway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import dev.llmgateway.console.UsageTotals;
import dev.llmgateway.model.ApiCallLog;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface ApiCallLogMapper extends BaseMapper<ApiCallLog> {
    @Select("""
        <script>
        SELECT COUNT(*) AS call_count, COALESCE(SUM(prompt_tokens + completion_tokens), 0) AS total_tokens,
            COALESCE(SUM(cached_tokens), 0) AS total_cached_tokens,
            COALESCE(SUM(cost_micros), 0) AS total_cost_micros,
            COALESCE(AVG(CASE WHEN http_status BETWEEN 200 AND 299 THEN 1.0 ELSE 0.0 END), 0) AS success_rate,
            COALESCE(AVG(1.0 * latency_ms), 0) AS avg_latency_ms
        FROM api_call_log
        <where>
            <if test="userId != null"> AND user_id = #{userId} </if>
            <if test="keyId != null"> AND key_id = #{keyId} </if>
            <if test="model != null"> AND model = #{model} </if>
        </where>
        </script>
        """)
    UsageTotals totals(Long userId, Long keyId, String model);

    @Select("""
        <script>
        SELECT model, COUNT(*) AS call_count,
            COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens,
            COALESCE(SUM(cached_tokens), 0) AS cached_tokens,
            COALESCE(SUM(completion_tokens), 0) AS completion_tokens,
            COALESCE(SUM(cost_micros), 0) AS cost_micros,
            COALESCE(AVG(1.0 * latency_ms), 0) AS avg_latency_ms
        FROM api_call_log
        <where>
            <if test="userId != null"> AND user_id = #{userId} </if>
            <if test="keyId != null"> AND key_id = #{keyId} </if>
            <if test="model != null"> AND model = #{model} </if>
        </where>
        GROUP BY model
        ORDER BY cost_micros DESC, call_count DESC, model ASC
        </script>
        """)
    List<UsageTotals.ModelUsage> byModel(Long userId, Long keyId, String model);
}
