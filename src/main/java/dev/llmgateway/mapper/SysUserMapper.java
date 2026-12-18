package dev.llmgateway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import dev.llmgateway.model.SysUser;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface SysUserMapper extends BaseMapper<SysUser> {
    @Select("SELECT * FROM sys_user WHERE id = #{id} FOR UPDATE")
    SysUser lock(long id);

    @Update("""
        UPDATE sys_user SET quota_used_micros = quota_used_micros + #{cost},
            version = version + 1, updated_at = CURRENT_TIMESTAMP
        WHERE id = #{id} AND quota_used_micros BETWEEN 0 AND quota_limit_micros - #{cost}
        """)
    int consume(long id, long cost);

    @Update("""
        UPDATE sys_user SET quota_limit_micros = #{limit}, version = version + 1,
            updated_at = CURRENT_TIMESTAMP
        WHERE id = #{id} AND version = #{version} AND quota_used_micros <= #{limit}
        """)
    int changeQuota(long id, long limit, long version);
}
