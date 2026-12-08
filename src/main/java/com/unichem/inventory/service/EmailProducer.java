package com.unichem.inventory.service;

import com.unichem.inventory.dto.EmailRequest;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

/**
 * Email producer: publishes validated email jobs to the backend RabbitMQ exchange/queue.
 */
@Service
public class EmailProducer {
    private final RabbitTemplate rabbitTemplate;

    public EmailProducer(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    public void publish(EmailRequest request) {
        rabbitTemplate.convertAndSend(EmailService.EXCHANGE, EmailService.ROUTING_KEY, request);
    }
}
