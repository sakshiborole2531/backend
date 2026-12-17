package com.unichem.inventory.service;

import com.unichem.inventory.domain.*;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.ActionRequest;
import com.unichem.inventory.dto.Dtos.NewActionRequest;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ActionServiceEmailNotificationTest {

    @Mock private ActionItemRepository actionRepo;
    @Mock private InventoryItemRepository invRepo;
    @Mock private InventoryService invService;
    @Mock private CalcService calcService;
    @Mock private SettingsService settingsService;
    @Mock private CurrentUserService currentUserService;
    @Mock private AuditService auditService;
    @Mock private ResponsibleFunctionRepository functionRepo;
    @Mock private ResponsiblePersonRepository personRepo;
    @Mock private ActionEmailService actionEmailService;

    private ActionService actionService;
    private AppUser admin;
    private InventoryItem item;
    private CalcItem calc;

    @BeforeEach
    void setUp() {
        admin = new AppUser();
        admin.setId(1L); admin.setUsername("admin"); admin.setName("Admin User");
        admin.setEmail("admin@unichem.com"); admin.setDesignation("Manager");
        when(currentUserService.require()).thenReturn(admin);
        when(currentUserService.username()).thenReturn(Optional.of("admin"));
        when(settingsService.thresholds()).thenReturn(new Thresholds(180,180,180,180,90,180,30,100000.0,4));
        when(functionRepo.count()).thenReturn(1L);
        when(functionRepo.findById("Stores")).thenReturn(Optional.of(new ResponsibleFunction("Stores", 1)));
        when(functionRepo.findAll()).thenReturn(List.of(new ResponsibleFunction("Stores", 1)));
        when(actionRepo.nextSeq()).thenReturn(100L);
        when(actionRepo.save(any(ActionItem.class))).thenAnswer(i -> i.getArgument(0));

        item = new InventoryItem();
        item.setId(10L); item.setBuCode("API"); item.setPlant("PITHAMPUR-API");
        item.setMatType("Raw Material"); item.setCode("10000037");
        item.setName("Losartan Potassium USP (LSR) for US"); item.setBatch("PSPR260006");
        item.setDepartment("Stores");
        item.setUnrestrictedQty(new BigDecimal("100"));
        item.setQualityQty(BigDecimal.ZERO); item.setBlockedQty(BigDecimal.ZERO);
        item.setUnitCost(new BigDecimal("59700"));
        item.setLyingSince(LocalDate.now().minusDays(200));
        item.setExpiryDate(LocalDate.now().plusDays(200));
        when(invRepo.findById(10L)).thenReturn(Optional.of(item));
        when(actionRepo.findByItemKeyAndStageNot(anyString(), anyString())).thenReturn(Collections.emptyList());
        when(personRepo.findById(5L)).thenReturn(Optional.of(new ResponsiblePerson(5L, "John", "Stores", "john@unichemlabs.com", true, 1)));
        when(personRepo.findByNameIgnoreCase("John")).thenReturn(Optional.of(new ResponsiblePerson(5L, "John", "Stores", "john@unichemlabs.com", true, 1)));

        calc = new CalcItem(10L, "API", "PITHAMPUR-API", "Raw Material", "Stores", null,
                "10000037", "Losartan Potassium USP (LSR) for US", "PSPR260006", "KG", null,
                100, 0, 0, 59700, LocalDate.now().minusDays(200), LocalDate.now().minusDays(200), null, LocalDate.now().plusDays(200),
                "Expiry", null, null, null, 100, 5970000.0, 5970000.0, 0, 0,
                item.getLyingSince(), 200, 200, null, 200, null, null,
                "Normal", "0-30", "Beyond", List.of("Available"), false, "Normal",
                List.of("AGED"), 40, "P2", "API|PITHAMPUR-API|10000037|PSPR260006");
        when(calcService.calc(eq(item), any())).thenReturn(calc);

        actionService = new ActionService(actionRepo, invRepo, invService, calcService, settingsService,
                currentUserService, auditService, functionRepo, personRepo, actionEmailService);
    }

    @Test
    void successfulCreateActionQueuesActionAssignedNotificationWithDynamicData() {
        NewActionRequest req = new NewActionRequest(
                10L, "P2", "Slow-moving >90d, Aged >180d", "Other approved corrective action",
                "Review stock and initiate corrective action", "Review stock and initiate corrective action",
                "Stores", "Stores", 5L, "John",
                LocalDate.of(2026, 12, 30), false, null, "Under review");

        var dto = actionService.createAction(req);

        assertThat(dto).isNotNull();
        ArgumentCaptor<Map<String, String>> ctxCap = ArgumentCaptor.forClass(Map.class);
        verify(actionEmailService, times(1)).triggerAction(eq("action.assigned"), ctxCap.capture());
        Map<String, String> ctx = ctxCap.getValue();

        assertThat(ctx.get("action.id")).isNotBlank();
        assertThat(ctx.get("action.actionId")).isEqualTo(ctx.get("action.id"));
        assertThat(ctx.get("action.inventoryId")).isEqualTo("10");
        assertThat(ctx.get("action.person")).isEqualTo("John");
        assertThat(ctx.get("action.targetDate")).isEqualTo("2026-12-30");
        assertThat(ctx.get("action.createdAt")).isNotBlank();
        assertThat(ctx.get("action.material")).isEqualTo("Losartan Potassium USP (LSR) for US");
        assertThat(ctx.get("action.materialCode")).isEqualTo("10000037");
        assertThat(ctx.get("action.batch")).isEqualTo("PSPR260006");
        assertThat(ctx.get("action.plant")).isEqualTo("PITHAMPUR-API");
        assertThat(ctx.get("action.exception")).contains("Slow-moving");
        assertThat(ctx.get("action.actionType")).isEqualTo("Other approved corrective action");
        assertThat(ctx.get("action.priority")).isEqualTo("P2");
        assertThat(ctx.get("action.responsibleFunction")).isEqualTo("Stores");
        assertThat(ctx.get("action.responsiblePerson")).isEqualTo("John");
        assertThat(ctx.get("action.actionPlan")).isEqualTo("Review stock and initiate corrective action");
        assertThat(ctx.get("action.targetCompletionDate")).isEqualTo("2026-12-30");
        assertThat(ctx.get("action.stage")).isEqualTo("Owned");
        assertThat(ctx.get("action.stageMessage")).isEqualTo("Owned - responsible person assigned");
        assertThat(ctx.get("action.remarks")).isEqualTo("Under review");
        assertThat(ctx.get("action.createdBy")).isEqualTo("admin");
        assertThat(ctx.get("responsiblePerson.email")).isEqualTo("john@unichemlabs.com");
        assertThat(ctx.get("action.value")).isNotBlank();
    }

    @Test
    void failedActionCreationDoesNotTriggerEmail() {
        when(invRepo.findById(10L)).thenReturn(Optional.empty());
        NewActionRequest req = new NewActionRequest(
                10L, "P2", "Exception", "Type", "Plan", "Plan",
                "Stores", "Stores", 5L, "John", LocalDate.now().plusDays(5), false, null, "Remarks");

        assertThatThrownBy(() -> actionService.createAction(req)).isInstanceOf(RuntimeException.class);
        verify(actionEmailService, never()).triggerAction(anyString(), anyMap());
        verify(actionRepo, never()).save(any());
    }

    @Test
    void actionWithoutResponsiblePersonStillTriggersAssignedEmailWithNotAssigned() {
        // Real Assign Ownership & Action flow: person=null, stage=Prioritized (AWAITING_OWNER).
        // The configured fixed recipients must still receive Action Assigned exactly once,
        // with Responsible Person rendered as "Not Assigned" (never null/undefined).
        NewActionRequest req = new NewActionRequest(
                10L, "P2", "Slow-moving >90d", "Other approved corrective action",
                "Plan", "Plan", "Stores", "Stores", null, null,
                LocalDate.now().plusDays(5), false, null, "Remarks");

        var dto = actionService.createAction(req);

        assertThat(dto).isNotNull();
        ArgumentCaptor<Map<String, String>> ctxCap = ArgumentCaptor.forClass(Map.class);
        verify(actionEmailService, times(1)).triggerAction(eq("action.assigned"), ctxCap.capture());
        Map<String, String> ctx = ctxCap.getValue();
        assertThat(ctx.get("action.person")).isEqualTo("Not Assigned");
        assertThat(ctx.get("action.responsiblePerson")).isEqualTo("Not Assigned");
        assertThat(ctx.get("action.stage")).isEqualTo("Prioritized");
        assertThat(ctx.get("action.stageMessage")).isEqualTo("Prioritized - awaiting owner assignment");
        assertThat(ctx.get("responsiblePerson.email")).isNull();
    }

    @Test
    void createViaActionRequestWithoutPersonStillTriggersAssignedEmailOnce() {
        // UI payload shape (POST /api/actions -> ActionService.create(ActionRequest)):
        // person="" -> null, stage Prioritized/AWAITING_OWNER. Notification must still fire once.
        ActionRequest req = new ActionRequest(
                10L, "", "Blocked, Non-moving >180d, Aged >180d", "Other approved corrective action",
                "P1", "Stores", "", "Test",
                LocalDate.of(2026, 12, 30), "Prioritized", "");

        var saved = actionService.create(req);

        assertThat(saved).isNotNull();
        assertThat(saved.getStage()).isEqualTo("Prioritized");
        assertThat(saved.getPerson()).isNull();
        ArgumentCaptor<Map<String, String>> ctxCap = ArgumentCaptor.forClass(Map.class);
        verify(actionEmailService, times(1)).triggerAction(eq("action.assigned"), ctxCap.capture());
        Map<String, String> ctx = ctxCap.getValue();
        assertThat(ctx.get("action.id")).isEqualTo(saved.getId());
        assertThat(ctx.get("action.inventoryId")).isEqualTo("10");
        assertThat(ctx.get("action.material")).isEqualTo("Losartan Potassium USP (LSR) for US");
        assertThat(ctx.get("action.materialCode")).isEqualTo("10000037");
        assertThat(ctx.get("action.batch")).isEqualTo("PSPR260006");
        assertThat(ctx.get("action.plant")).isEqualTo("PITHAMPUR-API");
        assertThat(ctx.get("action.exception")).contains("Blocked");
        assertThat(ctx.get("action.priority")).isEqualTo("P1");
        assertThat(ctx.get("action.function")).isEqualTo("Stores");
        assertThat(ctx.get("action.functionName")).isEqualTo("Stores");
        assertThat(ctx.get("action.person")).isEqualTo("Not Assigned");
        assertThat(ctx.get("action.actionPlan")).isEqualTo("Test");
        assertThat(ctx.get("action.targetDate")).isEqualTo("2026-12-30");
        assertThat(ctx.get("action.stage")).isEqualTo("Prioritized");
        assertThat(ctx.get("action.stageMessage")).isEqualTo("Prioritized - awaiting owner assignment");
    }

    @Test
    void createInActionStageProducesDynamicStageMessage() {
        ActionRequest req = new ActionRequest(
                10L, "", "Blocked", "Other approved corrective action",
                "P2", "Stores", "John", "Start corrective work",
                LocalDate.of(2026, 12, 30), "In Action", "Started");

        var saved = actionService.create(req);

        assertThat(saved.getStage()).isEqualTo("In Action");
        ArgumentCaptor<Map<String, String>> ctxCap = ArgumentCaptor.forClass(Map.class);
        verify(actionEmailService, times(1)).triggerAction(eq("action.assigned"), ctxCap.capture());
        Map<String, String> ctx = ctxCap.getValue();
        assertThat(ctx.get("action.stage")).isEqualTo("In Action");
        assertThat(ctx.get("action.stageMessage")).isEqualTo("In Action - corrective work in progress");
    }
}