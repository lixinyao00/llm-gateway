package dev.llmgateway.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.llmgateway.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
public class AuditRelay {
    private static final Logger log = LoggerFactory.getLogger(AuditRelay.class);
    private final QuotaService quota;
    private final AuditStore store;
    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final AppProperties settings;

    public AuditRelay(QuotaService quota, AuditStore store, RabbitTemplate rabbit,
                      ObjectMapper json, AppProperties settings) {
        this.quota = quota;
        this.store = store;
        this.rabbit = rabbit;
        this.json = json;
        this.settings = settings;
    }

    public long settle(AuditEvent event) {
        long charge = quota.settle(event);
        if (settings.baseline()) {
            // Both paths retain an outbox record until the corresponding transport succeeds.
            try {
                AuditEvent billed = quota.outbox(event.requestId());
                if (billed != null) {
                    store.record(billed);
                    quota.delivered(event.requestId());
                }
            } catch (RuntimeException failure) {
                log.warn("Synchronous audit failed for {}", event.requestId());
                throw failure;
            }
        }
        return charge;
    }

    @Scheduled(fixedDelay = 75)
    void relay() {
        if (!settings.relayEnabled()) {
            return;
        }
        try {
            quota.recoverExpired();
            List<CorrelationData> batch = new ArrayList<>();
            for (String id : quota.ready()) {
                AuditEvent event = quota.outbox(id);
                if (event == null) {
                    continue;
                }
                CorrelationData delivery = new CorrelationData(id);
                var message = MessageBuilder.withBody(json.writeValueAsBytes(event))
                        .setContentType("application/json").setMessageId(id)
                        .setDeliveryMode(MessageDeliveryMode.PERSISTENT).build();
                rabbit.send("", AuditConfig.AUDIT, message, delivery);
                batch.add(delivery);
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            for (CorrelationData delivery : batch) {
                var confirm = delivery.getFuture().get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (confirm.isAck() && delivery.getReturned() == null) {
                    quota.delivered(delivery.getId());
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            log.warn("Audit relay will retry ({})", unavailable.getClass().getSimpleName());
        }
    }
}
