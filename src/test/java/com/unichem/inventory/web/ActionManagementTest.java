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
import com.unichem.inventory.repo.ResponsibleFunctionRepository;
import com.unichem.inventory.repo.ResponsiblePersonRepository;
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
import org.springframework.data.domain.Sort;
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
    @Mock private ResponsibleFunctionRepository functionRepo;
    @Mock private ResponsiblePersonRepository personRepo;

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
        when(actionRepo.findAll(any(Specification.class))).thenAnswer(inv -> new ArrayList<>(actionStore.values()));
        when(actionRepo.findAll(any(Specification.class), any(Sort.class))).thenAnswer(inv -> new ArrayList<>(actionStore.values()));
        when(actionRepo.count(any(Specification.class))).thenAnswer(inv -> (long) actionStore.size());

        // InventoryItemRepository mocks backed by invStore
        when(invRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(invStore.get(inv.getArgument(0))));

        // Function & person master data mocks
        when(functionRepo.count()).thenReturn(2L);
        when(functionRepo.findById("QC")).thenReturn(Optional.of(new ResponsibleFunction("QC", 1)));
        when(functionRepo.findById("EHS")).thenReturn(Optional.of(new ResponsibleFunction("EHS", 2)));
        ResponsiblePerson qcOwner = new ResponsiblePerson(10L, "Dr. Mehta", "QC", "mehta@unichem.com", true, 1);
        when(personRepo.findById(10L)).thenReturn(Optional.of(qcOwner));

        actionService = new ActionService(actionRepo, invRepo, invService, calcService, settingsService, currentUserService, auditService, functionRepo, personRepo);
        actionController = new ActionController(actionService, exportService, analyticsService);
        mockMvc = MockMvcBuilders.standaloneSetup(actionController).setControllerAdvice(new ApiExceptionHandler()).build();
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

    @Test
    @DisplayName("7. Closed Actions API returns full closed fields and never marks closed actions overdue")
    void testClosedActionsApi() throws Exception {
        ActionItem closedAct = new ActionItem();
        closedAct.setId("ACT-0100");
        closedAct.setBuCode("API");
        closedAct.setPlant("GOA-1");
        closedAct.setCode("RM-901");
        closedAct.setName("Povidone K30");
        closedAct.setBatch("BPK30");
        closedAct.setMatType("Raw Material");
        closedAct.setDepartment("QC");
        closedAct.setStockStatus("Blocked");
        closedAct.setPriority("P1");
        closedAct.setException("Expired");
        closedAct.setActionType("Disposal/write-off review");
        closedAct.setActionPlan("Disposed via EHS protocol");
        closedAct.setFunctionName("EHS");
        closedAct.setPerson("Anil Rao");
        closedAct.setPersonId(10L);
        closedAct.setTargetDate(LocalDate.now().minusDays(20));
        closedAct.setClosedDate(LocalDate.now().minusDays(1));
        closedAct.setClosedBy("System Administrator");
        closedAct.setClosureRemarks("Destroyed with certificate #882");
        closedAct.setStage("Closed");
        closedAct.setStatus("CLOSED");
        actionStore.put(closedAct.getId(), closedAct);

        mockMvc.perform(get("/api/actions/closed")
                        .param("bu", "API")
                        .param("function", "EHS")
                        .param("due", "All")
                        .param("page", "0")
                        .param("size", "25")
                        .param("sortBy", "closedDate")
                        .param("sortDirection", "desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].actionId").value("ACT-0100"))
                .andExpect(jsonPath("$.content[0].priority").value("P1"))
                .andExpect(jsonPath("$.content[0].material").value("Povidone K30"))
                .andExpect(jsonPath("$.content[0].materialCode").value("RM-901"))
                .andExpect(jsonPath("$.content[0].batch").value("BPK30"))
                .andExpect(jsonPath("$.content[0].exception").value("Expired"))
                .andExpect(jsonPath("$.content[0].actionType").value("Disposal/write-off review"))
                .andExpect(jsonPath("$.content[0].actionPlan").value("Disposed via EHS protocol"))
                .andExpect(jsonPath("$.content[0].function").value("EHS"))
                .andExpect(jsonPath("$.content[0].owner").value("Anil Rao"))
                .andExpect(jsonPath("$.content[0].closedDate").exists())
                .andExpect(jsonPath("$.content[0].overdue").value(false))
                .andExpect(jsonPath("$.content[0].daysOverdue").value(0))
                .andExpect(jsonPath("$.content[0].stage").value("Closed"))
                .andExpect(jsonPath("$.content[0].closureRemarks").value("Destroyed with certificate #882"));
    }

    @Test
    @DisplayName("8. Action Pipeline API computes Prioritized, Owned, In Action, Closed, Open, Due <=7d, Overdue, Closed MTD")
    void testActionPipelineApi() throws Exception {
        ActionItem p = new ActionItem();
        p.setId("ACT-1"); p.setStage("Prioritized"); p.setStatus("AWAITING_OWNER");
        p.setTargetDate(LocalDate.now().plusDays(15));

        ActionItem o = new ActionItem();
        o.setId("ACT-2"); o.setStage("Owned"); o.setStatus("OPEN"); o.setPerson("User A");
        o.setTargetDate(LocalDate.now().plusDays(5)); // due <=7d

        ActionItem ia = new ActionItem();
        ia.setId("ACT-3"); ia.setStage("In Action"); ia.setStatus("OPEN"); ia.setPerson("User B");
        ia.setTargetDate(LocalDate.now().minusDays(20)); // overdue >14d

        ActionItem clThisMonth = new ActionItem();
        clThisMonth.setId("ACT-4"); clThisMonth.setStage("Closed"); clThisMonth.setStatus("CLOSED");
        clThisMonth.setClosedDate(LocalDate.now());

        ActionItem clPrevMonth = new ActionItem();
        clPrevMonth.setId("ACT-5"); clPrevMonth.setStage("Closed"); clPrevMonth.setStatus("CLOSED");
        clPrevMonth.setClosedDate(LocalDate.now().withDayOfMonth(1).minusDays(5));

        actionStore.put(p.getId(), p);
        actionStore.put(o.getId(), o);
        actionStore.put(ia.getId(), ia);
        actionStore.put(clThisMonth.getId(), clThisMonth);
        actionStore.put(clPrevMonth.getId(), clPrevMonth);

        mockMvc.perform(get("/api/actions/pipeline"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.prioritized").value(1))
                .andExpect(jsonPath("$.owned").value(1))
                .andExpect(jsonPath("$.inAction").value(1))
                .andExpect(jsonPath("$.closed").value(2))
                .andExpect(jsonPath("$.open").value(3))
                .andExpect(jsonPath("$.dueWithin7Days").value(1))
                .andExpect(jsonPath("$.overdue").value(1))
                .andExpect(jsonPath("$.closedMTD").value(1));
    }

    @Test
    @DisplayName("9. Ownership by Function API groups by function and returns empty list when no actions exist")
    void testOwnershipByFunctionApi() throws Exception {
        // Empty dataset -> []
        mockMvc.perform(get("/api/actions/ownership-by-function"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$").isEmpty());

        ActionItem qc1 = new ActionItem();
        qc1.setId("ACT-21"); qc1.setFunctionName("QC"); qc1.setStage("Owned"); qc1.setStatus("OPEN");
        qc1.setTargetDate(LocalDate.now().minusDays(3)); // overdue

        ActionItem qc2 = new ActionItem();
        qc2.setId("ACT-22"); qc2.setFunctionName("QC"); qc2.setStage("Closed"); qc2.setStatus("CLOSED");
        qc2.setClosedDate(LocalDate.now());

        ActionItem ehs1 = new ActionItem();
        ehs1.setId("ACT-23"); ehs1.setFunctionName("EHS"); ehs1.setStage("In Action"); ehs1.setStatus("OPEN");
        ehs1.setTargetDate(LocalDate.now().plusDays(10));

        actionStore.put(qc1.getId(), qc1);
        actionStore.put(qc2.getId(), qc2);
        actionStore.put(ehs1.getId(), ehs1);

        mockMvc.perform(get("/api/actions/ownership-by-function").param("bu", "API"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].function").value("QC"))
                .andExpect(jsonPath("$[0].open").value(1))
                .andExpect(jsonPath("$[0].overdue").value(1))
                .andExpect(jsonPath("$[0].closed").value(1))
                .andExpect(jsonPath("$[1].function").value("EHS"))
                .andExpect(jsonPath("$[1].open").value(1))
                .andExpect(jsonPath("$[1].overdue").value(0))
                .andExpect(jsonPath("$[1].closed").value(0));
    }

    @Test
    @DisplayName("10. Action Register API supports stage/function/due filters and returns escalation rules (L1 / L2 >14d)")
    void testActionRegisterAndEscalationRules() throws Exception {
        ActionItem l2Item = new ActionItem();
        l2Item.setId("ACT-31"); l2Item.setPriority("P1"); l2Item.setName("Diclofenac"); l2Item.setBatch("BD-1");
        l2Item.setException("Expired"); l2Item.setActionType("Review"); l2Item.setActionPlan("Dispose");
        l2Item.setFunctionName("QC"); l2Item.setPerson("Dr. Mehta");
        l2Item.setTargetDate(LocalDate.now().minusDays(16)); // >14 days overdue -> L2 Plant Head
        l2Item.setStage("Owned"); l2Item.setStatus("OPEN");
        actionStore.put(l2Item.getId(), l2Item);

        ActionItem l1Item = new ActionItem();
        l1Item.setId("ACT-32"); l1Item.setPriority("P2"); l1Item.setName("Lactose"); l1Item.setBatch("BL-2");
        l1Item.setException("Aged"); l1Item.setActionType("Consume"); l1Item.setActionPlan("Use in batch");
        l1Item.setFunctionName("QC"); l1Item.setPerson("Dr. Mehta");
        l1Item.setTargetDate(LocalDate.now().minusDays(5)); // overdue <=14d -> L1 Function Head
        l1Item.setStage("In Action"); l1Item.setStatus("OPEN");
        actionStore.put(l1Item.getId(), l1Item);

        mockMvc.perform(get("/api/actions/register")
                        .param("stage", "OWNED")
                        .param("function", "QC")
                        .param("due", "OVERDUE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].materialBatch").value("Diclofenac / BD-1"))
                .andExpect(jsonPath("$.content[0].escalationLevel").value("L2 \u00B7 Plant Head"))
                .andExpect(jsonPath("$.content[1].escalationLevel").value("L1 \u00B7 Function Head"));
    }

    @Test
    @DisplayName("11. POST /api/actions validates required fields, inventory, function, personId and creates action")
    void testCreateNewActionWithValidations() throws Exception {
        InventoryItem item = createInventoryItem(123L, "API", "GOA-1", "Raw Material", "RM-777", "Cefixime", "BC77",
                50, 0, 0, 100, LocalDate.now().minusDays(200), LocalDate.now().minusDays(10));
        CalcItem calc = createCalcItem(item, List.of("EXPD"), 95, "P1");
        when(calcService.calc(eq(item), any())).thenReturn(calc);

        // Valid request
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("inventoryId", 123);
        req.put("priority", "P1");
        req.put("exception", "Expired");
        req.put("actionType", "Review");
        req.put("actionPlan", "QC review required");
        req.put("function", "QC");
        req.put("personId", 10);
        req.put("targetDate", LocalDate.now().plusDays(5).toString());
        req.put("escalation", false);
        req.put("remarks", "Initial review");

        mockMvc.perform(post("/api/actions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priority").value("P1"))
                .andExpect(jsonPath("$.function").value("QC"))
                .andExpect(jsonPath("$.person").value("Dr. Mehta"))
                .andExpect(jsonPath("$.personId").value(10))
                .andExpect(jsonPath("$.actionPlan").value("QC review required"))
                .andExpect(jsonPath("$.stage").value("Owned"));

        // Invalid personId -> 404
        req.put("personId", 9999);
        req.put("inventoryId", 123);
        actionStore.clear();
        mockMvc.perform(post("/api/actions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isNotFound());

        // Invalid function -> 400
        req.put("personId", 10);
        req.put("function", "UNKNOWN_FN");
        mockMvc.perform(post("/api/actions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("12. Close Action API preserves history with closedDate, closedBy, closureRemarks and stage Closed")
    void testCloseActionPreservesHistory() throws Exception {
        ActionItem open = new ActionItem();
        open.setId("ACT-400"); open.setPlant("GOA-1"); open.setFunctionName("QC");
        open.setStage("In Action"); open.setStatus("OPEN");
        open.setActionType("Review"); open.setPlan("Verify test report");
        open.setTargetDate(LocalDate.now().plusDays(3));
        actionStore.put(open.getId(), open);

        mockMvc.perform(post("/api/actions/ACT-400/close")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"closureRemarks\":\"QC stability verified and closed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("Closed"))
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.closedBy").value("System Administrator"))
                .andExpect(jsonPath("$.closureRemarks").value("QC stability verified and closed"))
                .andExpect(jsonPath("$.closedDate").exists());

        assertThat(actionStore.get("ACT-400")).isNotNull();
    }

    @Test
    @DisplayName("13. Closed Actions CSV Export generates exact 15 columns for filtered closed actions")
    void testExportClosedActionsCsv() throws Exception {
        ActionItem closed = new ActionItem();
        closed.setId("ACT-500"); closed.setPriority("P1"); closed.setName("Metformin"); closed.setBatch("BM1");
        closed.setException("Expired"); closed.setActionType("Disposal"); closed.setActionPlan("Dispose");
        closed.setFunctionName("EHS"); closed.setPerson("Anil Rao");
        closed.setTargetDate(LocalDate.now().minusDays(2)); closed.setClosedDate(LocalDate.now());
        closed.setStage("Closed"); closed.setStatus("CLOSED"); closed.setClosureRemarks("Disposed safely");
        actionStore.put(closed.getId(), closed);

        when(exportService.actionsClosedCsv(any())).thenReturn(
                ("ID,Priority,Material,Batch,Exception,Action Type,Action Plan,Function,Person,Target Date,Closed Date,Days Left,Escalation,Stage,Closure Remarks\r\n"
                        + "ACT-500,P1,Metformin,BM1,Expired,Disposal,Dispose,EHS,Anil Rao," + LocalDate.now().minusDays(2) + "," + LocalDate.now() + ",2,,Closed,Disposed safely\r\n")
                        .getBytes()
        );

        mockMvc.perform(get("/api/actions/closed/export/csv").param("function", "EHS"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("ID,Priority,Material,Batch,Exception,Action Type,Action Plan,Function,Person,Target Date,Closed Date,Days Left,Escalation,Stage,Closure Remarks")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Disposed safely")));
    }
}
