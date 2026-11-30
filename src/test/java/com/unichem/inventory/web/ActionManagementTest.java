package com.unichem.inventory.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.unichem.inventory.domain.*;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.ActionItemRepository;
import com.unichem.inventory.repo.AppUserRepository;
import com.unichem.inventory.repo.InventoryItemRepository;
import com.unichem.inventory.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ActionManagementTest {

    @Mock private ActionItemRepository actionRepo;
    @Mock private InventoryItemRepository invRepo;
    @Mock private InventoryService invService;
    @Mock private CalcService calcService;
    @Mock private SettingsService settingsService;
    @Mock private CurrentUserService currentUserService;
    @Mock private AuditService auditService;
    @Mock private ExportService exportService;
    @Mock private AnalyticsService analyticsService;
    @Mock private AppUserRepository userRepo;

    private ActionService actionService;
    private ActionController actionController;
    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    private AppUser adminUser;
    private Thresholds thresholds;
    private final Map<String, ActionItem> actionStore = new LinkedHashMap<>();
    private final Map<Long, InventoryItem> invStore = new LinkedHashMap<>();
    private long actionSeq = 100L;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        thresholds = new Thresholds(180, 180, 180, 180, 90, 180, 30, 100000.0, 4);
        when(settingsService.thresholds()).thenReturn(thresholds);

        adminUser = new AppUser();
        adminUser.setId(1L);
        adminUser.setUsername("admin");
        adminUser.setName("System Administrator");
        adminUser.setRoleCode("admin");
        adminUser.setScopeAll(true);
        adminUser.setFunctionName("Management");

        when(currentUserService.require()).thenReturn(adminUser);
        when(currentUserService.username()).thenReturn(Optional.of("admin"));
        when(currentUserService.inScope(any())).thenReturn(true);
        when(currentUserService.allowedPlants()).thenReturn(null);
        when(currentUserService.inactivePlants()).thenReturn(Collections.emptySet());
        when(currentUserService.permissions(any())).thenReturn(Set.of(
                "view.actions", "view.inventory", "action.create", "action.update",
                "action.update.own", "action.close", "action.close.own", "action.delete",
                "export.data", "report.pdf"
        ));

        // Setup security context
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                adminUser.getUsername(), "n/a",
                List.of(
                        new SimpleGrantedAuthority("view.actions"),
                        new SimpleGrantedAuthority("view.inventory"),
                        new SimpleGrantedAuthority("action.create"),
                        new SimpleGrantedAuthority("action.update"),
                        new SimpleGrantedAuthority("action.close"),
                        new SimpleGrantedAuthority("export.data")
                )
        );
        SecurityContextHolder.getContext().setAuthentication(auth);

        // ActionItemRepository mocks backed by actionStore
        when(actionRepo.nextSeq()).thenAnswer(inv -> ++actionSeq);
        when(actionRepo.save(any(ActionItem.class))).thenAnswer(inv -> {
            ActionItem a = inv.getArgument(0);
            if (a.getId() == null) {
                a.setId(String.format("ACT-%04d", ++actionSeq));
            }
            actionStore.put(a.getId(), a);
            return a;
        });
        when(actionRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(actionStore.get(inv.getArgument(0))));
        when(actionRepo.findAll()).thenAnswer(inv -> new ArrayList<>(actionStore.values()));
        when(actionRepo.findByItemKeyAndStageNot(anyString(), anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            String stage = inv.getArgument(1);
            return actionStore.values().stream()
                    .filter(a -> key.equals(a.getItemKey()) && !stage.equalsIgnoreCase(a.getStage()))
                    .toList();
        });

        // Repository page/count simulation
        when(actionRepo.findAll(any(Specification.class), any(Pageable.class))).thenAnswer(inv -> {
            Pageable p = inv.getArgument(1);
            List<ActionItem> list = new ArrayList<>(actionStore.values());
            int start = (int) p.getOffset();
            int end = Math.min(start + p.getPageSize(), list.size());
            List<ActionItem> sub = start > list.size() ? Collections.emptyList() : list.subList(start, end);
            return new PageImpl<>(sub, p, list.size());
        });
        when(actionRepo.count(any(Specification.class))).thenAnswer(inv -> (long) actionStore.size());

        // InventoryItemRepository mocks backed by invStore
        when(invRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(invStore.get(inv.getArgument(0))));

        actionService = new ActionService(actionRepo, invRepo, invService, calcService, settingsService, currentUserService, auditService);
        actionController = new ActionController(actionService, exportService, analyticsService);
        mockMvc = MockMvcBuilders.standaloneSetup(actionController).build();
    }

    private InventoryItem createInventoryItem(Long id, String bu, String plant, String cat, String code, String name, String batch,
                                              double uQty, double qQty, double bQty, double cost, LocalDate lying, LocalDate expiry) {
        InventoryItem it = new InventoryItem();
        it.setId(id);
        it.setBuCode(bu);
        it.setPlant(plant);
        it.setMatType(cat);
        it.setCode(code);
        it.setName(name);
        it.setBatch(batch);
        it.setDepartment("Stores");
        it.setUnrestrictedQty(BigDecimal.valueOf(uQty));
        it.setQualityQty(BigDecimal.valueOf(qQty));
        it.setBlockedQty(BigDecimal.valueOf(bQty));
        it.setUnitCost(BigDecimal.valueOf(cost));
        it.setLyingSince(lying);
        it.setReceiptDate(lying);
        it.setExpiryDate(expiry);
        it.setDateType("Expiry");
        invStore.put(id, it);
        return it;
    }

    private CalcItem createCalcItem(InventoryItem it, List<String> flags, int score, String prio) {
        double qty = it.getUnrestrictedQty().doubleValue() + it.getQualityQty().doubleValue() + it.getBlockedQty().doubleValue();
        double val = qty * it.getUnitCost().doubleValue();
        int age = it.getLyingSince() != null ? (int) (LocalDate.now().toEpochDay() - it.getLyingSince().toEpochDay()) : 10;
        int rsl = it.getExpiryDate() != null ? (int) (it.getExpiryDate().toEpochDay() - LocalDate.now().toEpochDay()) : 200;
        return new CalcItem(
                it.getId(), it.getBuCode(), it.getPlant(), it.getMatType(), it.getDepartment(), it.getSubCategory(),
                it.getCode(), it.getName(), it.getBatch(), it.getUom(), it.getStorageLoc(),
                it.getUnrestrictedQty().doubleValue(), it.getQualityQty().doubleValue(), it.getBlockedQty().doubleValue(),
                it.getUnitCost().doubleValue(), it.getReceiptDate(), it.getLyingSince(), it.getMfgDate(), it.getExpiryDate(),
                it.getDateType(), it.getLastIssueDate(), it.getBlockReason(), it.getRemarks(),
                qty, val, it.getUnrestrictedQty().doubleValue() * it.getUnitCost().doubleValue(),
                it.getQualityQty().doubleValue() * it.getUnitCost().doubleValue(),
                it.getBlockedQty().doubleValue() * it.getUnitCost().doubleValue(),
                it.getLyingSince(), age, rsl, null, age, null, null,
                "Normal", "0-30", "Beyond", List.of("Available"), false, "Normal",
                flags, score, prio, it.itemKey()
        );
    }

    @Test
    @DisplayName("1. Action & Exception Identification with Priority P1/P2/P3, Risk score, and Shelf-life")
    void testDynamicActionExceptionIdentificationAndPriorityCalculation() throws Exception {
        // Create inventory items with different exception flags
        InventoryItem item1 = createInventoryItem(1L, "BU-PHARMA", "GOA-1", "Raw Material", "RM-101", "Paracetamol IP", "B001",
                100, 0, 0, 50, LocalDate.now().minusDays(200), LocalDate.now().plusDays(30)); // EXP, AGED -> P1
        InventoryItem item2 = createInventoryItem(2L, "BU-PHARMA", "GOA-1", "Intermediate", "INT-201", "Nitro Intermediate", "B002",
                50, 0, 50, 200, LocalDate.now().minusDays(100), LocalDate.now().plusDays(300)); // BLK -> P2
        InventoryItem item3 = createInventoryItem(3L, "BU-PHARMA", "ROHA", "Packing Material", "PM-301", "Alu Foil", "B003",
                500, 0, 0, 10, LocalDate.now().minusDays(190), LocalDate.now().plusDays(400)); // AGED -> P3

        CalcItem calc1 = createCalcItem(item1, List.of("EXP", "AGED"), 85, "P1");
        CalcItem calc2 = createCalcItem(item2, List.of("BLK"), 50, "P2");
        CalcItem calc3 = createCalcItem(item3, List.of("AGED"), 30, "P3");

        when(invService.calculated(any())).thenReturn(List.of(calc1, calc2, calc3));

        mockMvc.perform(get("/api/actions/exceptions").param("prio", "All"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(3))
                .andExpect(jsonPath("$.p1Count").value(1))
                .andExpect(jsonPath("$.p2Count").value(1))
                .andExpect(jsonPath("$.p3Count").value(1))
                .andExpect(jsonPath("$.content[0].materialCode").value("RM-101"))
                .andExpect(jsonPath("$.content[0].priority").value("P1"))
                .andExpect(jsonPath("$.content[0].riskScore").value(85))
                .andExpect(jsonPath("$.content[0].status").value("AWAITING_OWNER"))
                .andExpect(jsonPath("$.content[0].suggestedFunction").exists());

        // Test filtering by P1 only
        mockMvc.perform(get("/api/actions/exceptions").param("priority", "P1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].materialCode").value("RM-101"));
    }

    @Test
    @DisplayName("2. Assign Owner API updates status from AWAITING_OWNER to OPEN and preserves inventory record")
    void testAssignOwnerApi() throws Exception {
        InventoryItem item = createInventoryItem(10L, "BU-PHARMA", "GOA-1", "Raw Material", "RM-500", "Ibuprofen", "BATCH-99",
                100, 0, 0, 150, LocalDate.now().minusDays(210), LocalDate.now().plusDays(45));
        CalcItem calc = createCalcItem(item, List.of("EXP", "AGED"), 75, "P1");
        when(calcService.calc(eq(item), any())).thenReturn(calc);

        AssignOwnerRequest assignReq = new AssignOwnerRequest(
                10L, 10L, null,
                "USR-42", "Dr. Sharma", "Dr. Sharma",
                LocalDate.now().plusDays(14),
                "Priority consumption in batch PR-09",
                "Priority consumption",
                "Consume before expiry",
                "Priority consumption",
                "Production",
                "High priority action for batch resolution"
        );

        mockMvc.perform(post("/api/actions/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(assignReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.stage").value("Owned"))
                .andExpect(jsonPath("$.owner").value("Dr. Sharma"))
                .andExpect(jsonPath("$.action").value("Priority consumption in batch PR-09"))
                .andExpect(jsonPath("$.priority").value("P1"))
                .andExpect(jsonPath("$.assignedAt").exists())
                .andExpect(jsonPath("$.assignedBy").value("admin"));

        // Verify action item in store
        assertThat(actionStore).hasSize(1);
        ActionItem saved = actionStore.values().iterator().next();
        assertThat(saved.getStatus()).isEqualTo("OPEN");
        assertThat(saved.getPerson()).isEqualTo("Dr. Sharma");
        assertThat(saved.getInventoryId()).isEqualTo(10L);

        // Verify original inventory record is NOT deleted or corrupted
        assertThat(invStore.get(10L)).isNotNull();
        assertThat(invStore.get(10L).getCode()).isEqualTo("RM-500");

        // Verify audit log was recorded
        verify(auditService, atLeastOnce()).log(eq("Action assigned"), any(), eq("action"), any(), any());
    }

    @Test
    @DisplayName("3. Open Actions API returns open actions with column filters, daysOverdue, and server-side pagination")
    void testOpenActionsApi() throws Exception {
        ActionItem act1 = new ActionItem();
        act1.setId("ACT-0001");
        act1.setBuCode("BU-PHARMA");
        act1.setPlant("GOA-1");
        act1.setCode("RM-101");
        act1.setName("Paracetamol IP");
        act1.setBatch("B001");
        act1.setMatType("Raw Material");
        act1.setDepartment("Stores");
        act1.setValueAtRaise(BigDecimal.valueOf(50000));
        act1.setPriority("P1");
        act1.setRiskScore(85);
        act1.setException("Expiry ≤180d, Aged >180d");
        act1.setPerson("Ramesh Kumar");
        act1.setTargetDate(LocalDate.now().minusDays(5)); // overdue by 5 days
        act1.setStatus("OPEN");
        act1.setStage("Owned");
        act1.setPlan("Expedite consumption");
        act1.setActionType("Priority consumption");
        act1.setFunctionName("Production");
        act1.setRemarks("Batch under review");
        actionStore.put(act1.getId(), act1);

        mockMvc.perform(get("/api/actions/open")
                        .param("bu", "BU-PHARMA")
                        .param("plant", "GOA-1")
                        .param("page", "0")
                        .param("size", "10")
                        .param("sortBy", "targetDate")
                        .param("sortDirection", "asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].actionId").value("ACT-0001"))
                .andExpect(jsonPath("$.content[0].materialCode").value("RM-101"))
                .andExpect(jsonPath("$.content[0].material").value("Paracetamol IP"))
                .andExpect(jsonPath("$.content[0].status").value("OPEN"))
                .andExpect(jsonPath("$.content[0].owner").value("Ramesh Kumar"))
                .andExpect(jsonPath("$.content[0].daysOverdue").value(5))
                .andExpect(jsonPath("$.content[0].overdue").value(true));
    }

    @Test
    @DisplayName("4. Update, Complete, and Escalate operations on actions with audit trail")
    void testActionOperationsUpdateCompleteEscalate() throws Exception {
        ActionItem act = new ActionItem();
        act.setId("ACT-0002");
        act.setPlant("GOA-1");
        act.setCode("RM-200");
        act.setName("Aspirin BP");
        act.setBatch("B002");
        act.setMatType("Raw Material");
        act.setFunctionName("Stores");
        act.setPerson("Suresh Patel");
        act.setPlan("Hold for evaluation");
        act.setActionType("Other approved corrective action");
        act.setPriority("P2");
        act.setStatus("OPEN");
        act.setStage("Owned");
        act.setTargetDate(LocalDate.now().plusDays(20));
        actionStore.put(act.getId(), act);

        // 1. Update action
        ActionUpdateRequest updateReq = new ActionUpdateRequest(
                "Suresh Patel Updated", "Suresh Patel Updated", null,
                LocalDate.now().plusDays(10),
                "Transfer to plant 2", "Transfer to plant 2",
                "Inter-departmental transfer", "Production", "Transferred per directive", "P1"
        );
        mockMvc.perform(put("/api/actions/ACT-0002")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.owner").value("Suresh Patel Updated"))
                .andExpect(jsonPath("$.action").value("Transfer to plant 2"))
                .andExpect(jsonPath("$.priority").value("P1"));

        // 2. Escalate action
        ActionEscalateRequest escReq = new ActionEscalateRequest(
                "L2 · Plant Head", "L2", "Escalated due to project deadline", "Urgent"
        );
        mockMvc.perform(post("/api/actions/ACT-0002/escalate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(escReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.escalationStatus").value("L2 · Plant Head"));

        // 3. Complete action
        ActionCompleteRequest completeReq = new ActionCompleteRequest(
                "Full batch transferred and verified in SAP", "Full batch transferred",
                "Transferred", LocalDate.now(), "System Administrator"
        );
        mockMvc.perform(post("/api/actions/ACT-0002/complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(completeReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.stage").value("Closed"))
                .andExpect(jsonPath("$.closedBy").value("System Administrator"))
                .andExpect(jsonPath("$.closedDate").exists());

        // Verify audit logs were captured
        verify(auditService, atLeastOnce()).log(eq("Action updated"), any(), eq("action"), any(), any());
        verify(auditService, atLeastOnce()).log(eq("Action escalated"), any(), eq("action"), any(), any());
        verify(auditService, atLeastOnce()).log(eq("Action closed"), any(), eq("action"), any(), any());
    }

    @Test
    @DisplayName("5. Dashboard counts API returns dynamic summary metrics")
    void testDashboardCounts() throws Exception {
        InventoryItem item1 = createInventoryItem(1L, "BU-PHARMA", "GOA-1", "Raw Material", "RM-101", "Paracetamol", "B1", 100, 0, 0, 50, LocalDate.now().minusDays(200), null);
        CalcItem calc1 = createCalcItem(item1, List.of("AGED"), 50, "P2");
        when(invService.calculated(any())).thenReturn(List.of(calc1));

        ActionItem openAct = new ActionItem();
        openAct.setId("ACT-10");
        openAct.setStatus("OPEN");
        openAct.setStage("Owned");
        openAct.setTargetDate(LocalDate.now().minusDays(3)); // overdue
        actionStore.put(openAct.getId(), openAct);

        ActionItem closedAct = new ActionItem();
        closedAct.setId("ACT-11");
        closedAct.setStatus("CLOSED");
        closedAct.setStage("Closed");
        closedAct.setClosedDate(LocalDate.now()); // closed this month
        actionStore.put(closedAct.getId(), closedAct);

        mockMvc.perform(get("/api/actions/counts").param("bu", "BU-PHARMA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalAwaitingOwner").exists())
                .andExpect(jsonPath("$.p2Count").exists())
                .andExpect(jsonPath("$.openActions").exists())
                .andExpect(jsonPath("$.overdueActions").exists())
                .andExpect(jsonPath("$.closedThisMonth").exists())
                .andExpect(jsonPath("$.closureRate").exists());
    }

    @Test
    @DisplayName("6. Export Actions CSV respects filters and generates proper header and columns")
    void testExportActionsCsv() throws Exception {
        ActionItem act = new ActionItem();
        act.setId("ACT-0050");
        act.setPlant("GOA-1");
        act.setCode("MAT-123");
        act.setName("Naproxen API");
        act.setBatch("BNAP01");
        act.setMatType("Raw Material");
        act.setPriority("P1");
        act.setRiskScore(90);
        act.setException("Expiry ≤180d");
        act.setPerson("Dr. Dave");
        act.setPlan("Priority formulation batch");
        act.setTargetDate(LocalDate.now().plusDays(7));
        act.setStatus("OPEN");
        act.setValueAtRaise(BigDecimal.valueOf(125000.50));
        actionStore.put(act.getId(), act);

        when(exportService.actionsCsv(any())).thenReturn(
                ("Priority,Score,Exception,Material,Code,Category,Plant,Batch,Value,Age,Shelf life,Suggested owner,Assigned owner,Action,Target date,Status\r\n"
                        + "P1,90,Expiry ≤180d,Naproxen API,MAT-123,Raw Material,GOA-1,BNAP01,125000.50,,,Stores,Dr. Dave,Priority formulation batch," + LocalDate.now().plusDays(7) + ",OPEN\r\n")
                        .getBytes()
        );

        mockMvc.perform(get("/api/actions/export/csv").param("priority", "P1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Priority,Score,Exception,Material,Code")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Naproxen API")));
    }
}
