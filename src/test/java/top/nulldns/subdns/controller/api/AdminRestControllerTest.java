package top.nulldns.subdns.controller.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.dto.AdminIntegrationTestDto;
import top.nulldns.subdns.dto.AdminSystemDto;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.service.facade.AdminIntegrationTestService;
import top.nulldns.subdns.service.facade.AdminService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;
import top.nulldns.subdns.service.infra.RedisBrowserAdminService;
import top.nulldns.subdns.service.infra.RedisSessionAdminService;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminRestControllerTest {

    private MockMvc mockMvc;

    @Mock
    private AdminService adminService;

    @Mock
    private top.nulldns.subdns.service.domain.AdminAuditLogService adminAuditLogService;

    @Mock
    private MaintenanceModeService maintenanceModeService;

    @Mock
    private RedisSessionAdminService redisSessionAdminService;

    @Mock
    private RedisBrowserAdminService redisBrowserAdminService;

    @Mock
    private AdminIntegrationTestService adminIntegrationTestService;

    @InjectMocks
    private AdminRestController adminRestController;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(adminRestController).build();
    }

    @Test
    @DisplayName("getZones: 프론트엔드 계약대로 [{name: ...}] JSON을 반환한다")
    void getZones_ReturnsZoneNameJson() throws Exception {
        given(adminService.getZones()).willReturn(Set.of(
                PDNSDto.ZoneName.builder().name("nulldns.top").build()
        ));

        mockMvc.perform(get("/admin/zones"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("nulldns.top"));
    }

    @Test
    @DisplayName("addZone: 정상 존 입력 시 정규화된 DomainZone으로 서비스 호출 후 200 반환")
    void addZone_ValidZone_ReturnsOk() throws Exception {
        mockMvc.perform(post("/admin/zones").param("zone", " NullDNS.Top. "))
                .andExpect(status().isOk());

        verify(adminService).addZone(DomainZone.of("nulldns.top"));
    }

    @Test
    @DisplayName("addZone: 단일 라벨·하이픈 시작/끝·언더스코어 존도 200으로 허용한다")
    void addZone_ProtocolAllowedAdminZones_ReturnsOk() throws Exception {
        mockMvc.perform(post("/admin/zones").param("zone", "localhost"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/admin/zones").param("zone", "-test.top"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/admin/zones").param("zone", "_sub.nulldns.top"))
                .andExpect(status().isOk());

        verify(adminService).addZone(DomainZone.of("localhost"));
        verify(adminService).addZone(DomainZone.of("-test.top"));
        verify(adminService).addZone(DomainZone.of("_sub.nulldns.top"));
    }

    @Test
    @DisplayName("addZone: 유효하지 않은 존이면 400과 message JSON 반환")
    void addZone_InvalidZone_ReturnsBadRequestWithMessage() throws Exception {
        mockMvc.perform(post("/admin/zones").param("zone", "bad@zone"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        verifyNoInteractions(adminService);
    }

    @Test
    @DisplayName("addZone: 서비스가 메시지 없는 IllegalArgumentException을 던져도 400과 기본 message 반환")
    void addZone_NullMessageIllegalArgument_ReturnsBadRequestWithFallbackMessage() throws Exception {
        willThrow(new IllegalArgumentException()).given(adminService).addZone(DomainZone.of("nulldns.top"));

        mockMvc.perform(post("/admin/zones").param("zone", "nulldns.top"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("유효하지 않은 요청입니다."));
    }

    @Test
    @DisplayName("deleteZone: 정상 존과 DELETE 코드 시 200 반환")
    void deleteZone_ValidZoneAndCode_ReturnsOk() throws Exception {
        given(adminService.deleteEndsWithZone(DomainZone.of("nulldns.top"))).willReturn(true);

        mockMvc.perform(post("/admin/deleteZone/NullDNS.Top./DELETE"))
                .andExpect(status().isOk());

        verify(adminService).deleteEndsWithZone(DomainZone.of("nulldns.top"));
    }

    @Test
    @DisplayName("deleteZone: 확인 코드가 DELETE가 아니면 400 반환")
    void deleteZone_InvalidCode_ReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/admin/deleteZone/nulldns.top/WRONG"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(adminService);
    }

    @Test
    @DisplayName("deleteZone: 유효하지 않은 존이면 500이 아닌 400과 message JSON 반환")
    void deleteZone_InvalidZone_ReturnsBadRequestWithMessage() throws Exception {
        mockMvc.perform(post("/admin/deleteZone/bad@zone/DELETE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        verifyNoInteractions(adminService);
    }

    @Test
    @DisplayName("updateMaxDomains: /admin/users/{userId}/maxDomains 정상 호출 시 200 반환")
    void updateMaxDomains_Valid_ReturnsOk() throws Exception {
        mockMvc.perform(post("/admin/users/1/maxDomains").param("maxDomains", "15"))
                .andExpect(status().isOk());

        verify(adminService).updateUserMaxDomains(1L, 15);
    }

    @Test
    @DisplayName("updateExpiry: 잘못된 날짜 형식이면 400과 message JSON 반환")
    void updateExpiry_InvalidDate_ReturnsBadRequest() throws Exception {
        mockMvc.perform(post("/admin/domains/10/expiry").param("expiryDate", "not-a-date"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("날짜 형식이 올바르지 않습니다 (YYYY-MM-DD)."));

        verifyNoInteractions(adminService);
    }

    @Test
    @DisplayName("예외 매핑: NoSuchElementException은 404, IllegalStateException·ConcurrencyFailureException은 409로 반환")
    void exceptionHandlers_Map404And409() throws Exception {
        willThrow(new NoSuchElementException("존재하지 않는 도메인입니다."))
                .given(adminService).transferDomainOwnership(999L, 2L);
        willThrow(new IllegalStateException("관리자 계정은 정지할 수 없습니다."))
                .given(adminService).setUserBanned(1L, true);
        willThrow(new ConcurrencyFailureException("해당 LOCK은 이미 작업중 ..."))
                .given(adminService).deleteDomainForce(10L);

        mockMvc.perform(post("/admin/domains/999/transfer").param("newUserId", "2"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("존재하지 않는 도메인입니다."));

        mockMvc.perform(post("/admin/users/1/ban").param("banned", "true"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("관리자 계정은 정지할 수 없습니다."));

        mockMvc.perform(delete("/admin/domains/10"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("해당 LOCK은 이미 작업중 ..."));
    }

    @Test
    @DisplayName("GET /admin/stats/overview & /admin/audit-logs: 기간별 통계 및 감사 로그 반환 검증")
    void getStatsOverviewAndAuditLogs_ReturnsJson() throws Exception {
        top.nulldns.subdns.dto.AdminStatsOverviewDto overview = new top.nulldns.subdns.dto.AdminStatsOverviewDto(
                "monthly",
                "월간 접속자 및 도메인 등록 추이 (최근 6개월)",
                java.util.List.of(new top.nulldns.subdns.dto.AdminStatsOverviewDto.KpiItem("월간 접속자", "100", "+10%", false)),
                java.util.List.of(),
                java.util.List.of(),
                java.util.List.of()
        );
        given(adminService.getStatsOverview("monthly")).willReturn(overview);

        mockMvc.perform(get("/admin/stats/overview").param("period", "monthly"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.period").value("monthly"))
                .andExpect(jsonPath("$.kpis[0].label").value("월간 접속자"));

        top.nulldns.subdns.dto.AdminAuditLogDto logDto = new top.nulldns.subdns.dto.AdminAuditLogDto(
                1L, java.time.LocalDateTime.now(), 1L, "githubadmin (ID:1)", "TTL 수정", "domain:10/record:100", "TTL → 300초"
        );
        given(adminAuditLogService.getRecentLogs(20)).willReturn(java.util.List.of(logDto));

        mockMvc.perform(get("/admin/audit-logs").param("limit", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].actionType").value("TTL 수정"))
                .andExpect(jsonPath("$[0].adminUserId").value(1));
    }

    @Test
    @DisplayName("GET /admin/users: Page<AdminUserDto> 직렬화 시 isAdmin과 ownedDomainCount 필드가 정상 포함된다")
    void getUsers_ReturnsPagedAdminUserDtoWithIsAdmin() throws Exception {
        top.nulldns.subdns.dto.AdminUserDto userDto = new top.nulldns.subdns.dto.AdminUserDto(
                1L, "github", "admin_01", 50, false,
                top.nulldns.subdns.config.finalconfig.UserStatus.ACTIVE,
                true, 4L, java.time.LocalDateTime.now(), java.time.LocalDateTime.now()
        );
        org.springframework.data.domain.Page<top.nulldns.subdns.dto.AdminUserDto> page =
                new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(userDto),
                        org.springframework.data.domain.PageRequest.of(0, 10),
                        1
                );
        given(adminService.searchUsersPaged("adm", "ACTIVE", "github", "ADMIN", 0, 10, "domainCount,desc"))
                .willReturn(page);

        mockMvc.perform(get("/admin/users")
                        .param("query", "adm")
                        .param("status", "ACTIVE")
                        .param("provider", "github")
                        .param("role", "ADMIN")
                        .param("page", "0")
                        .param("size", "10")
                        .param("sort", "domainCount,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(1))
                .andExpect(jsonPath("$.content[0].isAdmin").value(true))
                .andExpect(jsonPath("$.content[0].ownedDomainCount").value(4));
    }

    @Test
    @DisplayName("GET /admin/domains & /admin/domains/counts: 필터·정렬·카운트 API 계약 검증")
    void getDomainsAndCounts_ReturnsExpectedJson() throws Exception {
        top.nulldns.subdns.dto.AdminDomainDto.AdminRecordItemDto recItem =
                new top.nulldns.subdns.dto.AdminDomainDto.AdminRecordItemDto(
                        101L, "A", "203.0.113.10", 300, top.nulldns.subdns.config.finalconfig.Status.ACTIVE
                );
        top.nulldns.subdns.dto.AdminDomainDto domainDto = new top.nulldns.subdns.dto.AdminDomainDto(
                10L, 1L, "github", "dev_01",
                top.nulldns.subdns.config.finalconfig.UserStatus.ACTIVE,
                2L, "app.nulldns.top", "nulldns.top", "A", "203.0.113.10",
                java.time.LocalDate.of(2027, 1, 10), java.time.LocalDateTime.now(),
                top.nulldns.subdns.config.finalconfig.Status.ACTIVE,
                java.util.List.of(recItem)
        );
        given(adminService.searchDomainsPaged("app", "SOON30", "nulldns.top", "A", 1L, 0, 8, "expiryDate,desc"))
                .willReturn(new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(domainDto),
                        org.springframework.data.domain.PageRequest.of(0, 8),
                        1
                ));
        given(adminService.getDomainCounts(1L)).willReturn(java.util.Map.of(
                "all", 5L, "active", 3L, "soon30", 1L, "pending", 1L, "expired", 1L
        ));

        mockMvc.perform(get("/admin/domains")
                        .param("query", "app")
                        .param("quick", "SOON30")
                        .param("zone", "nulldns.top")
                        .param("recordType", "A")
                        .param("ownerId", "1")
                        .param("page", "0")
                        .param("size", "8")
                        .param("sort", "expiryDate,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].fullDomain").value("app.nulldns.top"))
                .andExpect(jsonPath("$.content[0].provider").value("github"))
                .andExpect(jsonPath("$.content[0].ownerDomainCount").value(2))
                .andExpect(jsonPath("$.content[0].records[0].ttl").value(300));

        mockMvc.perform(get("/admin/domains/counts").param("ownerId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.all").value(5))
                .andExpect(jsonPath("$.soon30").value(1));
    }

    @Test
    @DisplayName("POST /admin/domains/{domainId}/records/{recordId}/ttl: 성공 시 200 및 세션 기반 감사 로그 기록, 실패 시 400 반환")
    void updateRecordTtl_RecordsAuditLogAndHandlesValidation() throws Exception {
        mockMvc.perform(post("/admin/domains/10/records/101/ttl")
                        .param("ttl", "300")
                        .sessionAttr("userId", 7L)
                        .sessionAttr("id", "githubadmin"))
                .andExpect(status().isOk());

        verify(adminService).updateRecordTtl(10L, 101L, 300);
        verify(adminAuditLogService).record(
                org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq("githubadmin (ID:7)"),
                org.mockito.ArgumentMatchers.eq("TTL 수정"),
                org.mockito.ArgumentMatchers.contains("101"),
                org.mockito.ArgumentMatchers.contains("300")
        );

        willThrow(new IllegalArgumentException("TTL은 60초 이상 86400초 이하로 입력해야 합니다."))
                .given(adminService).updateRecordTtl(10L, 101L, 30);

        mockMvc.perform(post("/admin/domains/10/records/101/ttl").param("ttl", "30"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("TTL은 60초 이상 86400초 이하로 입력해야 합니다."));
    }

    @Test
    @DisplayName("GET/POST /admin/system/maintenance: 점검 상태 조회 및 활성화(+타 세션 초기화)·감사 로그 기록")
    void systemMaintenance_GetAndPost() throws Exception {
        given(maintenanceModeService.getState())
                .willReturn(new MaintenanceModeService.MaintenanceState(false, "기본 문구", ""));

        mockMvc.perform(get("/admin/system/maintenance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.message").value("기본 문구"));

        given(maintenanceModeService.updateMaintenance(true, "점검 안내", "2026-12-27T04:00"))
                .willReturn(new MaintenanceModeService.MaintenanceState(true, "점검 안내", "2026-12-27T04:00"));
        MockHttpSession session = new MockHttpSession(null, "admin-sess-1");
        session.setAttribute("userId", 1L);
        session.setAttribute("id", "admin01");
        given(redisSessionAdminService.clearSessions(true, "admin-sess-1"))
                .willReturn(AdminSystemDto.SessionClearResult.builder()
                        .deletedSessions(3L).deletedKeys(6L).excludedCurrent(true).build());

        mockMvc.perform(post("/admin/system/maintenance")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"message\":\"점검 안내\",\"expectedEnd\":\"2026-12-27T04:00\",\"clearOtherSessions\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.clearedSessions").value(3));

        verify(adminAuditLogService).record(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("admin01 (ID:1)"),
                org.mockito.ArgumentMatchers.eq("점검 모드 활성화"),
                org.mockito.ArgumentMatchers.eq("system:maintenance"),
                org.mockito.ArgumentMatchers.contains("세션 3건")
        );
    }

    @Test
    @DisplayName("GET/POST /admin/system/sessions/*: 세션 수 조회 및 확인 코드 검증 후 초기화")
    void systemSessions_CountAndClear() throws Exception {
        MockHttpSession session = new MockHttpSession(null, "admin-sess-2");
        given(redisSessionAdminService.countActiveSessions()).willReturn(5L);

        mockMvc.perform(get("/admin/system/sessions/count").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeSessions").value(5))
                .andExpect(jsonPath("$.currentSessionIncluded").value(true));

        mockMvc.perform(post("/admin/system/sessions/clear")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"excludeCurrent\":true,\"confirmCode\":\"WRONG\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        given(redisSessionAdminService.clearSessions(true, "admin-sess-2"))
                .willReturn(AdminSystemDto.SessionClearResult.builder()
                        .deletedSessions(4L).deletedKeys(8L).excludedCurrent(true).build());

        mockMvc.perform(post("/admin/system/sessions/clear")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"excludeCurrent\":true,\"confirmCode\":\"CLEAR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedSessions").value(4))
                .andExpect(jsonPath("$.deletedKeys").value(8))
                .andExpect(jsonPath("$.excludedCurrent").value(true));
    }

    @Test
    @DisplayName("GET/POST/PUT /admin/redis/*: 요약·SCAN·상세·수정·TTL·RENAMENX·삭제 계약 검증")
    void redisBrowserEndpoints_ContractVerification() throws Exception {
        given(redisBrowserAdminService.getSummary()).willReturn(
                AdminSystemDto.RedisSummaryResponse.builder()
                        .dbSize(12L).usedMemoryHuman("1.5M").maxMemoryHuman("1.0G").maxMemoryPolicy("noeviction")
                        .rdbSave("900 1").aofEnabled("yes").build()
        );
        mockMvc.perform(get("/admin/redis/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dbSize").value(12))
                .andExpect(jsonPath("$.aofEnabled").value("yes"));

        given(redisBrowserAdminService.scanKeys("system:*", "0", 50)).willReturn(
                AdminSystemDto.RedisScanResponse.builder()
                        .pattern("system:*").cursor("0").nextCursor("0").finished(true)
                        .items(List.of(AdminSystemDto.RedisKeyItem.builder()
                                .key("system:maintenance").type("HASH").ttl(-1L).namespace("system")
                                .protectedKey(true).readOnly(false).preview("3개 필드").build()))
                        .build()
        );
        mockMvc.perform(get("/admin/redis/keys")
                        .param("pattern", "system:*")
                        .param("cursor", "0")
                        .param("count", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].key").value("system:maintenance"))
                .andExpect(jsonPath("$.finished").value(true));

        given(redisBrowserAdminService.getKeyDetail("app:k/1:2")).willReturn(
                AdminSystemDto.RedisKeyDetailResponse.builder()
                        .key("app:k/1:2").type("STRING").ttl(300L).memoryBytes(64L).stringValue("v1").build()
        );
        mockMvc.perform(get("/admin/redis/key").param("key", "app:k/1:2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("app:k/1:2"))
                .andExpect(jsonPath("$.stringValue").value("v1"));

        mockMvc.perform(put("/admin/redis/key/string")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"app:k/1:2\",\"value\":\"v2\"}"))
                .andExpect(status().isOk());
        verify(redisBrowserAdminService).updateString("app:k/1:2", "v2");

        given(redisBrowserAdminService.deleteHashField("app:h", "f1"))
                .willReturn(AdminSystemDto.KeyDeletedResponse.builder().keyDeleted(true).build());
        mockMvc.perform(post("/admin/redis/key/hash/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"app:h\",\"field\":\"f1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keyDeleted").value(true));

        given(redisBrowserAdminService.renameKey("app:old", "app:new"))
                .willReturn(AdminSystemDto.RenameKeyResponse.builder().key("app:new").build());
        mockMvc.perform(put("/admin/redis/key/rename")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"app:old\",\"newKey\":\"app:new\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("app:new"));

        given(redisBrowserAdminService.deleteKey("app:new"))
                .willReturn(AdminSystemDto.DeleteKeyResponse.builder().deleted(true).build());
        mockMvc.perform(post("/admin/redis/key/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"app:new\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));
    }

    @Test
    @DisplayName("integration-tests: meta 조회(200), 비동기 실행 시작(202/400/405/409), 상태 폴링(200/404), 고아 정리(200+감사로그) 검증")
    void integrationTestEndpoints_ContractAndExceptionHandling() throws Exception {
        // 1) GET /admin/integration-tests/meta
        given(adminIntegrationTestService.getMeta()).willReturn(
                AdminIntegrationTestDto.MetaResponse.builder()
                        .defaultZone("nulldns.top")
                        .orphanTestUserCount(1L)
                        .maintenanceEnabled(false)
                        .activeRunId(null)
                        .zones(List.of(AdminIntegrationTestDto.ZoneOption.builder()
                                .name("nulldns.top").expiryConfigured(true).maxExpiryDate("2027-12-31").selectable(true).build()))
                        .steps(List.of(AdminIntegrationTestDto.StepDefinition.builder()
                                .stepNumber(1).code("USER_SIGNUP").name("테스트 사용자 등록").defaultChecked(true).safePreset(true).build()))
                        .build()
        );
        mockMvc.perform(get("/admin/integration-tests/meta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultZone").value("nulldns.top"))
                .andExpect(jsonPath("$.orphanTestUserCount").value(1))
                .andExpect(jsonPath("$.steps[0].stepNumber").value(1));

        // 2) POST /admin/integration-tests/runs -> 202 Accepted
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("userId", 7L);
        session.setAttribute("id", "rootAdmin");

        AdminIntegrationTestDto.RunRequest validReq = AdminIntegrationTestDto.RunRequest.builder()
                .zone("nulldns.top").steps(List.of(1, 2)).build();
        given(adminIntegrationTestService.startRun(validReq, 7L, "rootAdmin (ID:7)")).willReturn(
                AdminIntegrationTestDto.RunResult.builder()
                        .runId("run-abc").zone("nulldns.top").status("RUNNING").progressPercent(0).build()
        );
        mockMvc.perform(post("/admin/integration-tests/runs")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zone\":\"nulldns.top\",\"steps\":[1,2]}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").value("run-abc"))
                .andExpect(jsonPath("$.status").value("RUNNING"));

        // 3) GET /admin/integration-tests/runs -> 405 Method Not Allowed
        mockMvc.perform(get("/admin/integration-tests/runs"))
                .andExpect(status().isMethodNotAllowed());

        // 4) 잘못된 요청 -> 400 Bad Request
        AdminIntegrationTestDto.RunRequest badReq = AdminIntegrationTestDto.RunRequest.builder()
                .zone("bad.top").steps(List.of()).build();
        given(adminIntegrationTestService.startRun(badReq, 7L, "rootAdmin (ID:7)"))
                .willThrow(new IllegalArgumentException("최소 1개 이상의 테스트 시나리오를 선택해야 합니다."));
        mockMvc.perform(post("/admin/integration-tests/runs")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zone\":\"bad.top\",\"steps\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("최소 1개 이상의 테스트 시나리오를 선택해야 합니다."));

        // 5) 락 경합 -> 409 Conflict
        AdminIntegrationTestDto.RunRequest conflictReq = AdminIntegrationTestDto.RunRequest.builder()
                .zone("nulldns.top").steps(List.of(10)).build();
        given(adminIntegrationTestService.startRun(conflictReq, 7L, "rootAdmin (ID:7)"))
                .willThrow(new ConcurrencyFailureException("이미 통합 테스트가 실행 중입니다."));
        mockMvc.perform(post("/admin/integration-tests/runs")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zone\":\"nulldns.top\",\"steps\":[10]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이미 통합 테스트가 실행 중입니다."));

        // 6) GET /admin/integration-tests/runs/{runId} -> 200 OK & 404 Not Found
        given(adminIntegrationTestService.getRunStatus("run-abc")).willReturn(
                AdminIntegrationTestDto.RunResult.builder()
                        .runId("run-abc").status("PASSED").progressPercent(100).build()
        );
        mockMvc.perform(get("/admin/integration-tests/runs/run-abc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PASSED"))
                .andExpect(jsonPath("$.progressPercent").value(100));

        given(adminIntegrationTestService.getRunStatus("missing-run"))
                .willThrow(new NoSuchElementException("해당 실행 이력을 찾을 수 없습니다: missing-run"));
        mockMvc.perform(get("/admin/integration-tests/runs/missing-run"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("해당 실행 이력을 찾을 수 없습니다: missing-run"));

        // 7) POST /admin/integration-tests/cleanup-orphans -> 200 OK + 감사 로그 기록
        given(adminIntegrationTestService.cleanupOrphanTestUsers()).willReturn(
                AdminIntegrationTestDto.OrphanCleanupResponse.builder()
                        .foundUsers(2).deletedUsers(2).errors(List.of()).build()
        );
        mockMvc.perform(post("/admin/integration-tests/cleanup-orphans").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.foundUsers").value(2))
                .andExpect(jsonPath("$.deletedUsers").value(2));
        verify(adminAuditLogService).record(7L, "rootAdmin (ID:7)", "통합 테스트 잔류 정리", "test_provider", "대상 2건 중 2건 삭제");
    }
}
