package dev.llmgateway.console;

import java.util.List;

public class UsageTotals {
    public long callCount;
    public long totalTokens;
    public long totalCachedTokens;
    public long totalCostMicros;
    public double successRate;
    public double avgLatencyMs;
    public List<ModelUsage> byModel = List.of();

    public static class ModelUsage {
        public String model;
        public long callCount;
        public long promptTokens;
        public long cachedTokens;
        public long completionTokens;
        public long costMicros;
        public double avgLatencyMs;
    }
}
