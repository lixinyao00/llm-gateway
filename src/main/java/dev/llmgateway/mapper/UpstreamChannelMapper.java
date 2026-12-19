package dev.llmgateway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import dev.llmgateway.model.UpstreamChannel;
import org.apache.ibatis.annotations.Select;

public interface UpstreamChannelMapper extends BaseMapper<UpstreamChannel> {
    @Select("SELECT * FROM upstream_channel WHERE id = #{id} FOR UPDATE")
    UpstreamChannel lock(long id);
}
