package dev.llmgateway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import dev.llmgateway.model.VirtualApiKey;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface VirtualApiKeyMapper extends BaseMapper<VirtualApiKey> {
    @Select("SELECT * FROM virtual_api_key WHERE id = #{id} FOR UPDATE")
    VirtualApiKey lock(long id);

    @Update("""
        UPDATE virtual_api_key SET quota_used_micros = quota_used_micros + #{cost},
            version = version + 1, updated_at = CURRENT_TIMESTAMP
        WHERE id = #{id} AND quota_used_micros BETWEEN 0 AND quota_limit_micros - #{cost}
        """)
    int consume(long id, long cost);

    @Update("""
        UPDATE virtual_api_key SET key_name = #{keyName}, allowed_models = #{allowedModels},
            rpm_limit = #{rpmLimit}, quota_limit_micros = #{quotaLimitMicros}, status = #{status},
            expires_at = #{expiresAt}, version = version + 1, updated_at = CURRENT_TIMESTAMP
        WHERE id = #{id} AND version = #{version} AND quota_used_micros <= #{quotaLimitMicros}
        """)
    int change(VirtualApiKey key);
}
