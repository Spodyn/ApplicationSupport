package com.unifiedsupportinbox.push.internal;

import java.util.UUID;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** DEC-WEB-PUSH-001: Case lifecycle events from the outbox feed the push projector. */
@Configuration(proxyBeanMethods = false)
class PushRabbitConfiguration {

    static final String QUEUE = "usi.push.events";
    static final String DEAD_LETTER_EXCHANGE = "usi.push.events.dlx";
    static final String DEAD_LETTER_QUEUE = "usi.push.events.dlq";
    static final String DEAD_LETTER_ROUTING_KEY = "push.events.dead";

    @Bean
    Declarables pushEventTopology(TopicExchange usiOutboxExchange) {
        Queue queue = QueueBuilder.durable(QUEUE).deadLetterExchange(DEAD_LETTER_EXCHANGE).deadLetterRoutingKey(DEAD_LETTER_ROUTING_KEY).build();
        DirectExchange deadLetters = new DirectExchange(DEAD_LETTER_EXCHANGE, true, false);
        Queue deadLetterQueue = QueueBuilder.durable(DEAD_LETTER_QUEUE).build();
        return new Declarables(queue, deadLetters, deadLetterQueue,
                BindingBuilder.bind(queue).to(usiOutboxExchange).with("case.created"),
                BindingBuilder.bind(queue).to(usiOutboxExchange).with("case.updated"),
                BindingBuilder.bind(queue).to(usiOutboxExchange).with("message.created"),
                (Binding) BindingBuilder.bind(deadLetterQueue).to(deadLetters).with(DEAD_LETTER_ROUTING_KEY));
    }
}

@Component
@ConditionalOnProperty(prefix = "usi.push.event-worker", name = "enabled", havingValue = "true")
class PushEventRabbitListener {

    private final PushEventProjector projector;
    private final PushProperties properties;
    private final ObjectMapper json;

    PushEventRabbitListener(PushEventProjector projector, PushProperties properties, ObjectMapper json) {
        this.projector = projector;
        this.properties = properties;
        this.json = json;
    }

    @RabbitListener(queues = PushRabbitConfiguration.QUEUE)
    void onEvent(Message message) {
        if (!properties.configured()) return;
        String routingKey = message.getMessageProperties().getReceivedRoutingKey();
        JsonNode root = read(message);
        switch (routingKey == null ? "" : routingKey) {
            case "case.created" -> projector.caseCreated(id(root, "caseId"));
            case "case.updated" -> projector.caseUpdated(id(root, "caseId"));
            case "message.created" -> projector.messageCreated(id(root, "messageId"));
            default -> { }
        }
    }

    private JsonNode read(Message message) {
        try {
            JsonNode root = json.readTree(message.getBody());
            if (root == null || !root.isObject()) throw new IllegalArgumentException("object expected");
            return root;
        } catch (JacksonException | IllegalArgumentException malformed) {
            throw new AmqpRejectAndDontRequeueException("Malformed push event.", malformed);
        }
    }

    private static UUID id(JsonNode root, String field) {
        JsonNode node = root.get(field);
        try {
            if (node == null || !node.isString()) throw new IllegalArgumentException(field + " is required");
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException malformed) {
            throw new AmqpRejectAndDontRequeueException("Malformed push event.", malformed);
        }
    }
}
