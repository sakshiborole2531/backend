package com.unichem.inventory.service;

import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.dto.EmailRequest;
import com.unichem.inventory.repo.EmailOutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessagePreparator;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EmailServiceTest {

    @Mock private EmailProducer emailProducer;
    @Mock private JavaMailSender javaMailSender;
    @Mock private EmailOutboxRepository outboxRepository;
    @Mock private ReportService reportService;
    @Mock private ExportService exportService;

    private EmailService emailService;

    @BeforeEach
    void setUp() {
        emailService = new EmailService(emailProducer, javaMailSender, outboxRepository, reportService, exportService,
                "sojal.gupta@unichemlabs.com");
    }

    private EmailOutbox outboxRow() {
        EmailOutbox row = new EmailOutbox();
        row.setId(7L);
        row.setToAddress("ops@unichemlabs.com");
        row.setSubject("Unichem Inventory notification");
        row.setBody("Body");
        row.setStatus("QUEUED");
        row.setRetryCount(0);
        return row;
    }

    @Test
    void queueEmailPersistsQueuedOutboxRowAndPublishesToRabbit() {
        when(outboxRepository.saveAndFlush(any(EmailOutbox.class))).thenAnswer(inv -> {
            EmailOutbox r = inv.getArgument(0);
            r.setId(7L);
            return r;
        });

        EmailOutbox result = emailService.queueEmail(
                new EmailRequest("ops@unichemlabs.com", null, null, "Subject", "Body",
                        "user.approved", null, null, null, List.of(), null),
                "user.approved", "user.approved", "User Approved", "admin");

        assertThat(result.getStatus()).isEqualTo("QUEUED");
        assertThat(result.getRetryCount()).isZero();
        assertThat(result.getId()).isEqualTo(7L);
        // Published payload must carry the persisted outbox id for EmailConsumer correlation.
        ArgumentCaptor<EmailRequest> payloadCap = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emailProducer).publish(payloadCap.capture());
        assertThat(payloadCap.getValue().outboxId()).isEqualTo(7L);
        assertThat(payloadCap.getValue().to()).isEqualTo("ops@unichemlabs.com");
    }

    @Test
    void queueEmailRefusesToPublishWithoutPersistedOutboxId() {
        when(outboxRepository.saveAndFlush(any(EmailOutbox.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> emailService.queueEmail(
                new EmailRequest("ops@unichemlabs.com", null, null, "Subject", "Body",
                        "user.approved", null, null, null, List.of(), null),
                "user.approved", "user.approved", "User Approved", "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("correlation id");
        verify(emailProducer, never()).publish(any(EmailRequest.class));
    }

    @Test
    void queueEmailDefersPublishUntilAfterCommitWhenTransactionActive() {
        when(outboxRepository.saveAndFlush(any(EmailOutbox.class))).thenAnswer(inv -> {
            EmailOutbox r = inv.getArgument(0);
            r.setId(11L);
            return r;
        });

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            EmailOutbox result = emailService.queueEmail(
                    new EmailRequest("ops@unichemlabs.com", null, null, "Subject", "Body",
                            "action.assigned", "ACT-0020", null, null, List.of(), null),
                    "action.assigned", "action.assigned", "Action Assigned", "admin");

            assertThat(result.getId()).isEqualTo(11L);
            assertThat(result.getStatus()).isEqualTo("QUEUED");
            verify(emailProducer, never()).publish(any(EmailRequest.class));

            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCommit());

            ArgumentCaptor<EmailRequest> payloadCap = ArgumentCaptor.forClass(EmailRequest.class);
            verify(emailProducer).publish(payloadCap.capture());
            assertThat(payloadCap.getValue().outboxId()).isEqualTo(11L);
            assertThat(payloadCap.getValue().referenceId()).isEqualTo("ACT-0020");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void queueEmailRequiresRecipient() {
        assertThatThrownBy(() -> emailService.queueEmail(
                new EmailRequest("", null, null, "Subject", "Body", "user.approved", null, null, null, List.of(), null),
                "user.approved", "user.approved", "User Approved", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("to");
    }

    @Test
    void queueEmailWithReportStagesAttachmentAndQueues() {
        when(outboxRepository.saveAndFlush(any(EmailOutbox.class))).thenAnswer(inv -> {
            EmailOutbox r = inv.getArgument(0);
            r.setId(8L);
            return r;
        });
        when(reportService.generatePdf(any())).thenReturn(new byte[] {1, 2, 3});

        EmailOutbox result = emailService.queueEmail(
                new EmailRequest("ops@unichemlabs.com", null, null, "Subject", "Body",
                        "inventory.report.generated", null, "inventory", "PDF", List.of(), null),
                "inventory.report.generated", "inventory.report.generated", "Inventory Report Generated", "admin");

        assertThat(result.getStatus()).isEqualTo("QUEUED");
        assertThat(result.getNotificationType()).isEqualTo("EMAIL_WITH_REPORT");
        assertThat(result.getAttachmentName()).isEqualTo("inventory.pdf");
        assertThat(result.getAttachmentPath()).isNotBlank();
        verify(reportService).generatePdf(any());
    }

    @Test
    void queueEmailWithExcelReportAttachesXlsx() {
        when(outboxRepository.saveAndFlush(any(EmailOutbox.class))).thenAnswer(inv -> {
            EmailOutbox r = inv.getArgument(0);
            r.setId(9L);
            return r;
        });
        when(exportService.inventory(any())).thenReturn(new byte[] {4, 5});

        EmailOutbox result = emailService.queueEmail(
                new EmailRequest("ops@unichemlabs.com", null, null, "Subject", "Body",
                        "inventory", null, "inventory", "EXCEL", List.of(), null),
                "inventory", "inventory", "Inventory Report", "admin");

        assertThat(result.getStatus()).isEqualTo("QUEUED");
        assertThat(result.getNotificationType()).isEqualTo("EMAIL_WITH_REPORT");
        assertThat(result.getAttachmentName()).isEqualTo("inventory.xlsx");
        verify(exportService).inventory(any());
    }

    @Test
    void sendMarksOutboxRowSentAndSaves() throws Exception {
        EmailOutbox row = outboxRow();
        when(outboxRepository.save(any(EmailOutbox.class))).thenAnswer(inv -> inv.getArgument(0));

        emailService.send(new EmailRequest("ops@unichemlabs.com", null, null, "Subject", "Body",
                "user.approved", null, null, null, List.of(), 7L), row);

        assertThat(row.getStatus()).isEqualTo("SENT");
        assertThat(row.getSentAt()).isNotNull();
        verify(outboxRepository).save(row);
    }

    @Test
    void sendPropagatesMailFailureWithoutMutatingSentState() throws Exception {
        EmailOutbox row = outboxRow();
        doThrow(new org.springframework.mail.MailSendException("SMTP unavailable")).when(javaMailSender).send(any(MimeMessagePreparator.class));

        assertThatThrownBy(() -> emailService.send(new EmailRequest("ops@unichemlabs.com", null, null, "Subject", "Body",
                "user.approved", null, null, null, List.of(), 7L), row))
                .isInstanceOf(org.springframework.mail.MailSendException.class);

        assertThat(row.getStatus()).isEqualTo("QUEUED");
    }
}