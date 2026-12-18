package dev.llmgateway.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;

@TableName("upstream_channel")
public class UpstreamChannel {
    @TableId(type = IdType.AUTO)
    public Long id;
    public String name;
    public String provider;
    public String baseUrl;
    public String apiKey;
    public String models;
    public String status;
    public Integer weight;
    public Instant createdAt;
    public Instant updatedAt;
}
