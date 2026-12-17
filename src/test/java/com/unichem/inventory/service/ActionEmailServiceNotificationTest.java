package com.unichem.inventory.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unichem.inventory.domain.AppSetting;
import com.unichem.inventory.domain.EmailConfiguration;
import com.unichem.inventory.domain.EmailOutbox;
import com.unichem.inventory.dto.EmailRequest;
import com.unichem.inventory.repo.AppSettingRepository;
import com.unichem.inventory.repo.AppUserRepository;
import com.unichem.inventory.repo.EmailConfigurationRepository;
import com.unichem.inventory.repo.EmailOutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Action Assigned must resolve to exactly ONE notification: the latest active
 * configuration for actionKey=action.assigned (never one email per stale rule).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ActionEmailServiceNotificationTest {

    @Mock private AppSettingRepository settings;
    @Mock private EmailConfigurationRepository configurations;
    @Mock private EmailOutboxRepository outbox;
    @Mock private EmailService emailService;
    @Mock private CurrentUserService current;
    @Mock private AppUserRepository users;

    private ActionEmailService service;

    @BeforeEach
    void setUp() {
        AppSetting enabled = new AppSetting();
        enabled.setKey("emailNotificationSettings");
        enabled.setValue("{\"enabled\":true}");
        when(settings.findById(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return "emailNotificationSettings".equals(key) ? Optional.of(enabled) : Optional.empty();
        });
        when(current.username()).thenReturn(Optional.of("admin"));
        when(users.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.findLogin(anyString())).thenReturn(Optional.empty());

        EmailOutbox queued = new EmailOutbox();
        queued.setId(99L);
        queued.setActionKey("action.assigned");
        queued.setStatus("QUEUED");
        when(emailService.queueEmail(any(EmailRequest.class), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(queued);

        service = new ActionEmailService(settings, configurations, outbox, emailService, current,
                new ObjectMapper(), "sojal.gupta@unichemlabs.com", users);
    }

    private EmailConfiguration rule(long id, String to, String cc, OffsetDateTime updatedAt) {
        EmailConfiguration r = new EmailConfiguration();
        r.setId(id);
        r.setActionKey("action.assigned");
        r.setActionLabel("Action Assigned");
        r.setEmailType("NOTIFICATION_ONLY");
        r.setRecipientsTo(to);
        r.setRecipientsCc(cc);
        r.setRecipientsBcc("");
        r.setSubject("Action Assigned \u2013 ${action.material} \u2013 ${action.batch}");
        r.setBody("ActionID=${action.id} Material=${action.material} Code=${action.materialCode} "
                + "Batch=${action.batch} Plant=${action.plant} Value=${action.value} "
                + "Exception=${action.exception} Type=${action.actionType} Priority=${action.priority} "
                + "Function=${action.functionName} Person=${action.person} Plan=${action.actionPlan} "
                + "Target=${action.targetDate} Stage=${action.stage} StageMessage=${action.stageMessage} Remarks=${action.remarks} "
                + "CreatedBy=${action.createdBy} CreatedDate=${action.createdDate}");
        r.setActive(true);
        r.setCreatedAt(updatedAt);
        r.setUpdatedAt(updatedAt);
        return r;
    }

    private Map<String, String> actionContext() {
        Map<String, String> ctx = new LinkedHashMap<>();
        ctx.put("action.id", "ACT-0016");
        ctx.put("action.actionId", "ACT-0016");
        ctx.put("action.inventoryId", "15044");
        ctx.put("action.material", "Montelukast Sodium USP (MNL)");
        ctx.put("action.materialCode", "10001236");
        ctx.put("action.batch", "PLMP260005");
        ctx.put("action.plant", "PITHAMPUR-API");
        ctx.put("action.value", "123456.00");
        ctx.put("action.exception", "Blocked");
        ctx.put("action.actionType", "Other approved corrective action");
        ctx.put("action.priority", "P2");
        ctx.put("action.functionName", "Stores");
        ctx.put("action.responsibleFunction", "Stores");
        ctx.put("action.person", "Not Assigned");
        ctx.put("action.responsiblePerson", "Not Assigned");
        ctx.put("action.actionPlan", "hgvgjvjhb");
        ctx.put("action.targetCompletionDate", "2026-12-30");
        ctx.put("action.targetDate", "2026-12-30");
        ctx.put("action.stage", "Prioritized");
        ctx.put("action.stageMessage", "Prioritized - awaiting owner assignment");
        ctx.put("action.remarks", "");
        ctx.put("action.createdBy", "admin");
        ctx.put("action.createdDate", "2026-12-15T10:00:00Z");
        ctx.put("action.createdAt", "2026-12-15T10:00:00Z");
        return ctx;
    }

    @Test
    void multipleActiveRules_selectsLatestActiveAndQueuesExactlyOneEmail() {
        OffsetDateTime base = OffsetDateTime.now();
        List<EmailConfiguration> stale = List.of(
                rule(6L, "old6@unichemlabs.com", "", base.minusDays(5)),
                rule(7L, "old7@unichemlabs.com", "", base.minusDays(4)),
                rule(8L, "old8@unichemlabs.com", "", base.minusDays(3)),
                rule(9L, "old9@unichemlabs.com", "", base.minusDays(2)),
                rule(10L, "sojal.gupta@unichemlabs.com", "sojal.gupta@unichemlabs.com", base.minusDays(1)));
        // Old list lookup would return all five; deterministic latest-active lookup returns only id 10.
        when(configurations.findByActionKeyIgnoreCaseOrderByUpdatedAtDescIdDesc("action.assigned")).thenReturn(stale);
        when(configurations.findFirstByActionKeyIgnoreCaseAndActiveTrueOrderByUpdatedAtDescIdDesc("action.assigned"))
                .thenReturn(Optional.of(stale.get(4)));

        service.triggerAction("action.assigned", actionContext());

        verify(configurations).findFirstByActionKeyIgnoreCaseAndActiveTrueOrderByUpdatedAtDescIdDesc("action.assigned");
        verify(configurations, never()).findByActionKeyIgnoreCaseOrderByUpdatedAtDescIdDesc(anyString());

        ArgumentCaptor<EmailRequest> reqCap = ArgumentCaptor.forClass(EmailRequest.class);
        ArgumentCaptor<String> labelCap = ArgumentCaptor.forClass(String.class);
        verify(emailService, times(1)).queueEmail(reqCap.capture(), eq("action.assigned"), eq("action.assigned"),
                labelCap.capture(), eq("admin"));
        verify(outbox, never()).save(any());

        EmailRequest req = reqCap.getValue();
        // Recipients/subject/body come from the selected (latest) rule, not hardcoded and not stale rules.
        assertThat(req.to()).isEqualTo("sojal.gupta@unichemlabs.com");
        assertThat(req.cc()).isEqualTo("sojal.gupta@unichemlabs.com");
        assertThat(labelCap.getValue()).isEqualTo("Action Assigned");
        assertThat(req.subject()).isEqualTo("Action Assigned \u2013 Montelukast Sodium USP (MNL) \u2013 PLMP260005");
        // Dynamic persisted action values (person is null on the action -> Not Assigned, never null/undefined).
        assertThat(req.body())
                .contains("ACT-0016")
                .contains("Montelukast Sodium USP (MNL)")
                .contains("10001236")
                .contains("PLMP260005")
                .contains("PITHAMPUR-API")
                .contains("123456.00")
                .contains("Blocked")
                .contains("Other approved corrective action")
                .contains("P2")
                .contains("Stores")
                .contains("Not Assigned")
                .contains("hgvgjvjhb")
                .contains("2026-12-30")
                .contains("Prioritized")
                .contains("Prioritized - awaiting owner assignment")
                .contains("admin")
                .doesNotContain("null")
                .doesNotContain("undefined")
                .doesNotContain("${")
                .doesNotContain("old6@")
                .doesNotContain("old9@")
                .doesNotContain("ACTION DETAILS");
    }

    @Test
    void ruleBodyWithoutStagePlaceholder_prependsDynamicActionDetails() {
        EmailConfiguration latest = rule(10L, "sojal.gupta@unichemlabs.com", "", OffsetDateTime.now());
        latest.setBody("<p>Best Regards,</p><p>Signature only template</p>");
        when(configurations.findFirstByActionKeyIgnoreCaseAndActiveTrueOrderByUpdatedAtDescIdDesc("action.assigned"))
                .thenReturn(Optional.of(latest));

        service.triggerAction("action.assigned", actionContext());

        ArgumentCaptor<EmailRequest> reqCap = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emailService, times(1)).queueEmail(reqCap.capture(), anyString(), anyString(), anyString(), anyString());
        assertThat(reqCap.getValue().body())
                .contains("ACTION ASSIGNED")
                .contains("ACTION DETAILS")
                .contains("Montelukast Sodium USP (MNL)")
                .contains("10001236")
                .contains("PLMP260005")
                .contains("PITHAMPUR-API")
                .contains("Prioritized - awaiting owner assignment")
                .contains("Signature only template");
    }

    @Test
    void noActiveActionAssignedRule_queuesNoEmail() {
        when(configurations.findFirstByActionKeyIgnoreCaseAndActiveTrueOrderByUpdatedAtDescIdDesc("action.assigned"))
                .thenReturn(Optional.empty());

        service.triggerAction("action.assigned", actionContext());

        verify(emailService, never()).queueEmail(any(), anyString(), anyString(), anyString(), anyString());
        verify(outbox, never()).save(any());
    }

    @Test
    void globalEmailSettingsDisabled_queuesNoEmail() {
        AppSetting disabled = new AppSetting();
        disabled.setKey("emailNotificationSettings");
        disabled.setValue("{\"enabled\":false}");
        when(settings.findById("emailNotificationSettings")).thenReturn(Optional.of(disabled));

        service.triggerAction("action.assigned", actionContext());

        verify(emailService, never()).queueEmail(any(), anyString(), anyString(), anyString(), anyString());
        verify(outbox, never()).save(any());
    }

    @Test
    void secretsNeverLeakIntoQueuedEmail() {
        EmailConfiguration latest = rule(10L, "sojal.gupta@unichemlabs.com", "", OffsetDateTime.now());
        when(configurations.findFirstByActionKeyIgnoreCaseAndActiveTrueOrderByUpdatedAtDescIdDesc("action.assigned"))
                .thenReturn(Optional.of(latest));

        Map<String, String> ctx = actionContext();
        ctx.put("password", "secret-password-value");
        ctx.put("user.password", "secret-password-value");
        ctx.put("token", "eyJsecret-token-value");
        ctx.put("smtpPassword", "secret-smtp-value");

        service.triggerAction("action.assigned", ctx);

        ArgumentCaptor<EmailRequest> reqCap = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emailService, times(1)).queueEmail(reqCap.capture(), anyString(), anyString(), anyString(), anyString());
        EmailRequest req = reqCap.getValue();
        assertThat(req.to() + req.cc() + req.bcc() + req.subject() + req.body())
                .doesNotContain("secret-password-value")
                .doesNotContain("eyJsecret-token-value")
                .doesNotContain("secret-smtp-value")
                .doesNotContain("Bearer");
    }
}
