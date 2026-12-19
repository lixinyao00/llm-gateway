package dev.llmgateway.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("model_pricing")
public class ModelPricing {
    @TableId(type = IdType.AUTO)
    public Long id;
    public String model;
    public Long inputMicrosPerMillion;
    public Long cachedInputMicrosPerMillion;
    public Long outputMicrosPerMillion;
    public Instant updatedAt;
}
