package com.unichem.inventory.service;

import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.dto.EmailRequest;
import com.unichem.inventory.repo.EmailOutboxRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EmailConsumerTest {

    @Mock private EmailService emailService;
    @Mock private EmailOutboxRepository outboxRepository;

    @InjectMocks private EmailConsumer emailConsumer;

    private EmailOutbox outboxRow() {
        EmailOutbox row = new EmailOutbox();
        row.setId(7L);
        row.setToAddress("ops@unichemlabs.com");
        row.setSubject("Unichem Inventory notification");
        row.setBody("Body");
        row.setStatus("QUEUED");
        row.setRetryCount(0);
        row.setUpdatedAt(OffsetDateTime.now());
        return row;
    }

    private EmailRequest request(Long outboxId) {
        return new EmailRequest("ops@unichemlabs.com", null, null, "Subject", "Body",
                "user.approved", null, null, null, List.of(), outboxId);
    }

    @Test
    void consumeMarksProcessingThenRetryingWhenSendFails() throws Exception {
        EmailOutbox row = outboxRow();
        when(outboxRepository.findById(7L)).thenReturn(Optional.of(row));
        doThrow(new RuntimeException("SMTP down")).when(emailService).send(any(EmailRequest.class), any(EmailOutbox.class));

        assertThatThrownBy(() -> emailConsumer.consume(request(7L)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retry");

        assertThat(row.getStatus()).isEqualTo("RETRYING");
        assertThat(row.getRetryCount()).isEqualTo(1);
        assertThat(row.getErrorMessage()).isEqualTo("SMTP down");
    }

    @Test
    void consumeMarksFailedWhenRetryLimitIsExceeded() throws Exception {
        EmailOutbox row = outboxRow();
        row.setRetryCount(3);
        when(outboxRepository.findById(7L)).thenReturn(Optional.of(row));
        doThrow(new RuntimeException("SMTP down")).when(emailService).send(any(EmailRequest.class), any(EmailOutbox.class));

        assertThatThrownBy(() -> emailConsumer.consume(request(7L)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);

        assertThat(row.getStatus()).isEqualTo("FAILED");
        assertThat(row.getRetryCount()).isEqualTo(4);
    }

    @Test
    void consumeRequiresOutboxCorrelationId() {
        assertThatThrownBy(() -> emailConsumer.consume(request(null)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }
}