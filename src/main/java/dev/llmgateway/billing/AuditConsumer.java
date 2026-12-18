package dev.llmgateway.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public class AuditConsumer {
    private final ObjectMapper json;
    private final AuditStore store;

    public AuditConsumer(ObjectMapper json, AuditStore store) {
        this.json = json;
        this.store = store;
    }

    @RabbitListener(queues = AuditConfig.AUDIT)
    public void receive(Message message, Channel channel) throws IOException {
        store.record(json.readValue(message.getBody(), AuditEvent.class));
        channel.basicAck(message.getMessageProperties().getDeliveryTag(), false);
    }
}
