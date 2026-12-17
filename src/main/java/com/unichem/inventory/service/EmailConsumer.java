package com.unichem.inventory.service;

import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.dto.EmailRequest;
import com.unichem.inventory.repo.EmailOutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

/**
 * Email consumer: receives validated email jobs from the backend RabbitMQ queue and delivers
 * them through the Spring Mail JavaMailSender (Microsoft 365 SMTP).
 *
 * <p>Status flow: QUEUED → PROCESSING → SENT | RETRYING → (retry) PROCESSING → ... → FAILED.</p>
 */
@Component
public class EmailConsumer {
    private static final Logger log = LoggerFactory.getLogger(EmailConsumer.class);

    private final EmailService emailService;
    private final EmailOutboxRepository outboxRepository;

    public EmailConsumer(EmailService emailService, EmailOutboxRepository outboxRepository) {
        this.emailService = emailService;
        this.outboxRepository = outboxRepository;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        log.info("Email RabbitMQ listener starting");
        log.info("Email RabbitMQ listener ready");
    }

    @RabbitListener(queues = EmailService.QUEUE)
    public void consume(EmailRequest request) {
        log.info("EmailConsumer received message. outboxId={}", request == null ? null : request.outboxId());
        if (request == null || request.outboxId() == null) {
            throw new AmqpRejectAndDontRequeueException("Email message has no outbox correlation id", null);
        }
        log.info("Loading email outbox. id={}", request.outboxId());
        EmailOutbox row = outboxRepository.findById(request.outboxId()).orElseThrow(
                () -> new IllegalStateException("Email outbox history row not found: " + request.outboxId()));

        log.info("Processing email outbox. id={}", request.outboxId());
        row.setStatus(EmailService.STATUS_PROCESSING);
        row.setUpdatedAt(OffsetDateTime.now());
        outboxRepository.save(row);

        try {
            emailService.send(request, row);
            log.info("Email sent successfully. outboxId={}", request.outboxId());
            log.info("Email outbox marked SENT. outboxId={}", request.outboxId());
        } catch (Exception ex) {
            int retries = row.getRetryCount() == null ? 0 : row.getRetryCount();
            int nextRetry = retries + 1;
            row.setRetryCount(nextRetry);
            row.setErrorMessage(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            if (nextRetry > EmailService.MAX_RETRY_COUNT) {
                row.setStatus(EmailService.STATUS_FAILED);
                row.setUpdatedAt(OffsetDateTime.now());
                outboxRepository.save(row);
                throw new AmqpRejectAndDontRequeueException("Email delivery failed after retries", ex);
            }
            row.setStatus(EmailService.STATUS_RETRYING);
            row.setUpdatedAt(OffsetDateTime.now());
            outboxRepository.save(row);
            throw new IllegalStateException("Email delivery scheduled for retry", ex);
        }
    }
}
