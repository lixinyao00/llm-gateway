package dev.llmgateway.billing;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AuditConfig {
    static final String AUDIT = "gateway.audit";
    static final String DEAD = "gateway.audit.dlq";

    @Bean
    Declarables auditQueues() {
        return new Declarables(QueueBuilder.durable(AUDIT)
                .deadLetterExchange("").deadLetterRoutingKey(DEAD).build(), QueueBuilder.durable(DEAD).build());
    }

    @Bean
    MessageRecoverer rejectAfterRetries() {
        return (message, failure) -> {
            throw new AmqpRejectAndDontRequeueException("Audit retries exhausted", true, failure);
        };
    }
}
