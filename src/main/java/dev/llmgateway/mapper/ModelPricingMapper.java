package dev.llmgateway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import dev.llmgateway.model.ModelPricing;
import org.apache.ibatis.annotations.Select;

public interface ModelPricingMapper extends BaseMapper<ModelPricing> {
    @Select("SELECT * FROM model_pricing WHERE model = #{model} FOR UPDATE")
    ModelPricing lockByModel(String model);
}
