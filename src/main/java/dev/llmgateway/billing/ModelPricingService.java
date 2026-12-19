package dev.llmgateway.billing;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.config.AppProperties;
import dev.llmgateway.gateway.ModelNames;
import dev.llmgateway.mapper.ModelPricingMapper;
import dev.llmgateway.model.ModelPricing;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigInteger;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class ModelPricingService {
    public static final long TOKENS_PER_MILLION = 1_000_000L;
    public static final long DEFAULT_MICROS_PER_MILLION = 1_000_000L;
    public static final long MAX_PRICE_MICROS_PER_MILLION = 1_000_000_000_000L;
    public static final PriceRate DEFAULT_RATE = new PriceRate(
            DEFAULT_MICROS_PER_MILLION, DEFAULT_MICROS_PER_MILLION, DEFAULT_MICROS_PER_MILLION, false, null);

    private static final BigInteger MILLION = BigInteger.valueOf(TOKENS_PER_MILLION);
    private static final BigInteger ROUND_UP = BigInteger.valueOf(TOKENS_PER_MILLION - 1L);
    private static final BigInteger MAX_QUOTA = BigInteger.valueOf(AppProperties.MAX_QUOTA);

    private final ModelPricingMapper pricing;
    private final AtomicLong cacheRevision = new AtomicLong();
    private Map<String, PriceRate> cached = Map.of();
    private long loadedRevision = -1;
    private long refreshedAt;

    public ModelPricingService(ModelPricingMapper pricing) {
        this.pricing = pricing;
    }

    public synchronized Map<String, PriceRate> snapshot() {
        long revision = cacheRevision.get();
        long now = System.nanoTime();
        if (loadedRevision != revision || now - refreshedAt >= 2_000_000_000L) {
            var next = new TreeMap<String, PriceRate>();
            for (ModelPricing row : pricing.selectList(new QueryWrapper<ModelPricing>())) {
                next.put(row.model, new PriceRate(
                        row.inputMicrosPerMillion,
                        row.cachedInputMicrosPerMillion,
                        row.outputMicrosPerMillion,
                        true,
                        row.updatedAt));
            }
            cached = Collections.unmodifiableMap(next);
            loadedRevision = revision;
            refreshedAt = now;
        }
        return cached;
    }

    public PriceRate rateFor(String model) {
        return snapshot().getOrDefault(model, DEFAULT_RATE);
    }

    @Transactional
    public PriceRate save(String rawModel, long inputMicrosPerMillion, long cachedInputMicrosPerMillion,
                          long outputMicrosPerMillion) {
        String model = ModelNames.validate(rawModel);
        validatePrice("inputMicrosPerMillion", inputMicrosPerMillion);
        validatePrice("cachedInputMicrosPerMillion", cachedInputMicrosPerMillion);
        validatePrice("outputMicrosPerMillion", outputMicrosPerMillion);

        Instant now = Instant.now();
        ModelPricing existing = pricing.lockByModel(model);
        if (existing == null) {
            ModelPricing row = new ModelPricing();
            row.model = model;
            row.inputMicrosPerMillion = inputMicrosPerMillion;
            row.cachedInputMicrosPerMillion = cachedInputMicrosPerMillion;
            row.outputMicrosPerMillion = outputMicrosPerMillion;
            row.updatedAt = now;
            try {
                pricing.insert(row);
            } catch (DuplicateKeyException race) {
                ModelPricing locked = pricing.lockByModel(model);
                if (locked == null) {
                    throw race;
                }
                locked.inputMicrosPerMillion = inputMicrosPerMillion;
                locked.cachedInputMicrosPerMillion = cachedInputMicrosPerMillion;
                locked.outputMicrosPerMillion = outputMicrosPerMillion;
                locked.updatedAt = now;
                pricing.updateById(locked);
            }
        } else {
            existing.inputMicrosPerMillion = inputMicrosPerMillion;
            existing.cachedInputMicrosPerMillion = cachedInputMicrosPerMillion;
            existing.outputMicrosPerMillion = outputMicrosPerMillion;
            existing.updatedAt = now;
            pricing.updateById(existing);
        }
        invalidateAfterCommit();
        return new PriceRate(inputMicrosPerMillion, cachedInputMicrosPerMillion, outputMicrosPerMillion, true, now);
    }

    @Transactional
    public void delete(String rawModel) {
        String model = ModelNames.validate(rawModel);
        pricing.delete(new QueryWrapper<ModelPricing>().eq("model", model));
        invalidateAfterCommit();
    }

    private void invalidateAfterCommit() {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // Keep the commit callback nonblocking, matching ChannelCatalog.
                cacheRevision.incrementAndGet();
            }
        });
    }

    private static void validatePrice(String field, long value) {
        if (value < 0 || value > MAX_PRICE_MICROS_PER_MILLION) {
            throw ApiException.invalid(field + " must be an integer in [0, " + MAX_PRICE_MICROS_PER_MILLION + "]");
        }
    }

    public record PriceRate(long inputMicrosPerMillion, long cachedInputMicrosPerMillion,
                            long outputMicrosPerMillion, boolean custom, Instant updatedAt) {
        public long costMicros(long promptTokens, long cachedTokens, long completionTokens) {
            long safePrompt = Math.max(0L, promptTokens);
            long safeCached = Math.max(0L, Math.min(cachedTokens, safePrompt));
            long uncached = safePrompt - safeCached;
            long safeOutput = Math.max(0L, completionTokens);
            BigInteger scaled = BigInteger.valueOf(uncached).multiply(BigInteger.valueOf(inputMicrosPerMillion))
                    .add(BigInteger.valueOf(safeCached).multiply(BigInteger.valueOf(cachedInputMicrosPerMillion)))
                    .add(BigInteger.valueOf(safeOutput).multiply(BigInteger.valueOf(outputMicrosPerMillion)));
            return ceilMicros(scaled);
        }

        public long estimateReserveMicros(long estimatedPromptTokens, long estimatedCompletionTokens) {
            long worstInput = Math.max(inputMicrosPerMillion, cachedInputMicrosPerMillion);
            BigInteger scaled = BigInteger.valueOf(Math.max(0L, estimatedPromptTokens))
                    .multiply(BigInteger.valueOf(worstInput))
                    .add(BigInteger.valueOf(Math.max(0L, estimatedCompletionTokens))
                            .multiply(BigInteger.valueOf(outputMicrosPerMillion)));
            return ceilMicros(scaled);
        }

        private static long ceilMicros(BigInteger scaled) {
            if (scaled.signum() <= 0) {
                return 0L;
            }
            BigInteger micros = scaled.add(ROUND_UP).divide(MILLION);
            return micros.compareTo(MAX_QUOTA) > 0 ? AppProperties.MAX_QUOTA : micros.longValueExact();
        }
    }
}
