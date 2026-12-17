package com.unichem.inventory.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unichem.inventory.dto.EmailRequest;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RabbitMQ round-trip for the email payload: the persisted outbox id set by
 * EmailService.queueEmail must survive JSON serialization so EmailConsumer
 * can correlate the message with its EmailOutbox row.
 */
class EmailRequestSerializationTest {

    private EmailRequest request(Long outboxId) {
        return new EmailRequest("ops@unichemlabs.com", "cc@unichemlabs.com", null, "Subject", "Body",
                "action.assigned", null, null, null, List.of(), outboxId);
    }

    @Test
    void outboxIdSurvivesJsonRoundTrip() {
        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(new ObjectMapper());

        Message message = converter.toMessage(request(7L), null);
        String json = new String(message.getBody(), StandardCharsets.UTF_8);
        assertThat(json).contains("\"outboxId\":7");

        Object restored = converter.fromMessage(message);
        assertThat(restored).isInstanceOf(EmailRequest.class);
        assertThat(((EmailRequest) restored).outboxId()).isEqualTo(7L);
        assertThat(((EmailRequest) restored).to()).isEqualTo("ops@unichemlabs.com");
    }
}
