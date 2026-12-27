package top.nulldns.subdns.service.facade;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import top.nulldns.subdns.SubDNSScheduler;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.dto.AdminIntegrationTestDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.UserRepository;
import top.nulldns.subdns.service.domain.AdminAuditLogService;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.DailyMetricService;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.LockService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;
import top.nulldns.subdns.service.infra.StatusRegistryService;
import top.nulldns.subdns.util.PDNSRecordValidator;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AdminIntegrationTestServiceTest {

    @Mock private UserService userService;
    @Mock private UserRepository userRepository;
    @Mock private PDNSService pdnsService;
    @Mock private AuthService authService;
    @Mock private SubDNSScheduler subDNSScheduler;
    @Mock private UserDomainService userDomainService;
    @Mock private DomainRecordService domainRecordService;
    @Mock private ExpirationDomainDateService expirationDomainDateService;
    @Mock private CheckAdminService checkAdminService;
    @Mock private DailyMetricService dailyMetricService;
    @Mock private LockService lockService;
    @Mock private StatusRegistryService statusRegistryService;
    @Mock private MaintenanceModeService maintenanceModeService;
    @Mock private AdminAuditLogService adminAuditLogService;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private ValueOperations<String, String> valueOperations;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, String> redisStore = new ConcurrentHashMap<>();
    private AdminIntegrationTestService service;

    @BeforeEach
    void setUp() {
        redisStore.clear();
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().doAnswer(inv -> {
            redisStore.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOperations).set(anyString(), anyString(), any(Duration.class));
        lenient().when(valueOperations.get(anyString())).thenAnswer(inv -> redisStore.get(inv.getArgument(0)));
        lenient().when(stringRedisTemplate.delete(anyString())).thenAnswer(inv -> redisStore.remove(inv.getArgument(0)) != null);

        lenient().when(dailyMetricService.suppressForCurrentThread()).thenReturn(() -> {});

        // 테스트에서는 동기 실행기 + 0ms 딜레이로 결정적 실행
        service = new AdminIntegrationTestService(
                userService,
                userRepository,
                pdnsService,
                authService,
                subDNSScheduler,
                userDomainService,
                domainRecordService,
                expirationDomainDateService,
                checkAdminService,
                dailyMetricService,
                lockService,
                statusRegistryService,
                maintenanceModeService,
                adminAuditLogService,
                stringRedisTemplate,
                objectMapper,
                Runnable::run,
                0L
        );
    }

    @Test
    @DisplayName("getMeta: 11개 시나리오 정의(6번만 defaultChecked/safePreset=false), 존별 만료일 캐시 여부, 고아 계정 수, activeRunId 반환")
    void getMeta_ReturnsZones11StepsOrphanCountAndActiveRunId() throws Exception {
        DomainZone validZone = DomainZone.of("nulldns.top");
        DomainZone unconfiguredZone = DomainZone.of("extra.top");
        given(pdnsService.getCachedZones()).willReturn(Set.of(validZone, unconfiguredZone));
        given(pdnsService.isAllowZone(validZone)).willReturn(true);
        given(pdnsService.isAllowZone(unconfiguredZone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(validZone)).willReturn(LocalDate.now().plusYears(1));
        given(expirationDomainDateService.getDomainExpiryDate(unconfiguredZone))
                .willThrow(new IllegalArgumentException("Invalid domain: extra.top"));
        given(userRepository.countByProvider("test_provider")).willReturn(2L);
        given(maintenanceModeService.isMaintenanceEnabled()).willReturn(true);

        // 실행 중인 activeRunId 시뮬레이션
        redisStore.put("status:integration-test:active-run-id", "run-123");
        AdminIntegrationTestDto.RunResult running = AdminIntegrationTestDto.RunResult.builder()
                .runId("run-123")
                .status("RUNNING")
                .build();
        redisStore.put("status:integration-test:run:run-123", objectMapper.writeValueAsString(running));

        AdminIntegrationTestDto.MetaResponse meta = service.getMeta();

        assertThat(meta.getDefaultZone()).isEqualTo("nulldns.top");
        assertThat(meta.getOrphanTestUserCount()).isEqualTo(2L);
        assertThat(meta.isMaintenanceEnabled()).isTrue();
        assertThat(meta.getActiveRunId()).isEqualTo("run-123");

        assertThat(meta.getZones()).hasSize(2);
        AdminIntegrationTestDto.ZoneOption nullDnsOpt = meta.getZones().stream()
                .filter(z -> z.getName().equals("nulldns.top")).findFirst().orElseThrow();
        assertThat(nullDnsOpt.isExpiryConfigured()).isTrue();
        assertThat(nullDnsOpt.isSelectable()).isTrue();

        AdminIntegrationTestDto.ZoneOption extraOpt = meta.getZones().stream()
                .filter(z -> z.getName().equals("extra.top")).findFirst().orElseThrow();
        assertThat(extraOpt.isExpiryConfigured()).isFalse();
        assertThat(extraOpt.isSelectable()).isFalse();

        assertThat(meta.getSteps()).hasSize(11);
        assertThat(meta.getSteps()).extracting(AdminIntegrationTestDto.StepDefinition::getStepNumber)
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);

        AdminIntegrationTestDto.StepDefinition step6 = meta.getSteps().get(5);
        assertThat(step6.isDefaultChecked()).isFalse();
        assertThat(step6.isSafePreset()).isFalse();
        assertThat(meta.getSteps().stream().filter(s -> s.getStepNumber() != 6))
                .allSatisfy(s -> {
                    assertThat(s.isDefaultChecked()).isTrue();
                    assertThat(s.isSafePreset()).isTrue();
                });
    }

    @Test
    @DisplayName("startRun 사전 검증: 빈 스텝, 범위 밖 스텝, 미허용 존, 만료일 미등록 존은 IllegalArgumentException(400) 발생")
    void startRun_ValidationErrors_ThrowIllegalArgument() {
        DomainZone zone = DomainZone.of("nulldns.top");
        lenient().when(pdnsService.isAllowZone(zone)).thenReturn(true);
        lenient().when(expirationDomainDateService.getDomainExpiryDate(zone)).thenReturn(LocalDate.now().plusYears(1));

        // 빈 스텝
        assertThatThrownBy(() -> service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("nulldns.top").steps(List.of()).build(),
                1L, "admin"))
                .isInstanceOf(IllegalArgumentException.class);

        // 범위 밖 스텝 (12)
        assertThatThrownBy(() -> service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("nulldns.top").steps(List.of(1, 12)).build(),
                1L, "admin"))
                .isInstanceOf(IllegalArgumentException.class);

        // 미허용 존
        DomainZone forbiddenZone = DomainZone.of("notallowed.top");
        given(pdnsService.isAllowZone(forbiddenZone)).willReturn(false);
        assertThatThrownBy(() -> service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("notallowed.top").steps(List.of(1)).build(),
                1L, "admin"))
                .isInstanceOf(IllegalArgumentException.class);

        // domains.json 미등록 존
        DomainZone noExpiryZone = DomainZone.of("noexpiry.top");
        given(pdnsService.isAllowZone(noExpiryZone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(noExpiryZone))
                .willThrow(new IllegalArgumentException("Invalid domain"));
        assertThatThrownBy(() -> service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("noexpiry.top").steps(List.of(1)).build(),
                1L, "admin"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("startRun: 전역 분산 락(180초) 이미 점유 중이면 ConcurrencyFailureException(409) 발생")
    void startRun_WhenLockBusy_ThrowsConcurrencyFailure() {
        DomainZone zone = DomainZone.of("nulldns.top");
        given(pdnsService.isAllowZone(zone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(zone)).willReturn(LocalDate.now().plusYears(1));
        given(lockService.lock("integration-test:run", Duration.ofSeconds(180)))
                .willThrow(new ConcurrencyFailureException("locked"));

        assertThatThrownBy(() -> service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("nulldns.top").steps(List.of(1)).build(),
                1L, "admin"))
                .isInstanceOf(ConcurrencyFailureException.class);
    }

    @Test
    @DisplayName("getRunStatus: Redis 미존재 runId 조회 시 NoSuchElementException(404) 발생")
    void getRunStatus_NotFound_ThrowsNoSuchElement() {
        assertThatThrownBy(() -> service.getRunStatus("missing-id"))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    @DisplayName("cleanupOrphanTestUsers: test_provider 계정 일괄 삭제, 부분 실패 시 에러 수집 후 나머지 계속 처리")
    void cleanupOrphanTestUsers_DeletesAllAndCollectsPartialErrors() {
        User u1 = User.builder().id(101L).provider("test_provider").providerId("it-1").status(UserStatus.ACTIVE).build();
        User u2 = User.builder().id(102L).provider("test_provider").providerId("it-2").status(UserStatus.ACTIVE).build();
        given(lockService.lock("integration-test:run", Duration.ofSeconds(180))).willReturn("tok-clean");
        given(userRepository.findByProvider("test_provider")).willReturn(List.of(u1, u2));
        doNothing().when(authService).deleteUserAndData(101L);
        doThrow(new RuntimeException("PDNS error")).when(authService).deleteUserAndData(102L);

        AdminIntegrationTestDto.OrphanCleanupResponse res = service.cleanupOrphanTestUsers();

        assertThat(res.getFoundUsers()).isEqualTo(2);
        assertThat(res.getDeletedUsers()).isEqualTo(1);
        assertThat(res.getErrors()).hasSize(1);
        verify(authService).deleteUserAndData(101L);
        verify(authService).deleteUserAndData(102L);
        verify(lockService).unlock("integration-test:run", "tok-clean");
    }

    @Test
    @DisplayName("시나리오 1·2·3·4·9: maxDomains 동적 반영, 2단계 부분 실패 시 FAIL, 3단계 초과 차단, 4단계 삭제 DB 확인, finally 정리 및 감사 로그")
    void runSteps12349_ChecksAndCleanup() {
        DomainZone zone = DomainZone.of("nulldns.top");
        given(pdnsService.isAllowZone(zone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(zone)).willReturn(LocalDate.now().plusYears(1));
        given(lockService.lock("integration-test:run", Duration.ofSeconds(180))).willReturn("tok-1");

        User testUser = User.builder().id(500L).provider("test_provider").providerId("it-u")
                .status(UserStatus.ACTIVE).maxDomains(3).build();
        given(userService.signup(eq("test_provider"), anyString())).willReturn(testUser);

        List<FullDomain> activeDomains = new ArrayList<>();
        doAnswer(inv -> {
            FullDomain fd = inv.getArgument(0);
            if (!activeDomains.contains(fd)) {
                if (activeDomains.size() >= testUser.getMaxDomains()) {
                    throw new IllegalStateException("최대 도메인 수 초과");
                }
                activeDomains.add(fd);
            }
            return null;
        }).when(pdnsService).syncRecords(any(FullDomain.class), anyMap(), eq(500L));

        doAnswer(inv -> {
            FullDomain fd = inv.getArgument(1);
            activeDomains.remove(fd);
            return null;
        }).when(pdnsService).deleteSubRecord(eq(testUser), any(FullDomain.class));

        given(userDomainService.getUserDomain(eq(testUser), any(FullDomain.class))).willAnswer(inv -> {
            FullDomain fd = inv.getArgument(1);
            if (!activeDomains.contains(fd)) return Optional.empty();
            return Optional.of(UserDomain.builder()
                    .user(testUser).label(fd.labelValue()).zone(fd.zoneValue())
                    .expiryDate(LocalDate.now().plusMonths(6)).status(Status.ACTIVE).build());
        });
        given(userDomainService.getUserDomain(any(FullDomain.class))).willAnswer(inv -> {
            FullDomain fd = inv.getArgument(0);
            if (!activeDomains.contains(fd)) return Optional.empty();
            return Optional.of(UserDomain.builder()
                    .user(testUser).label(fd.labelValue()).zone(fd.zoneValue())
                    .expiryDate(LocalDate.now().plusMonths(6)).status(Status.ACTIVE).build());
        });
        given(domainRecordService.getRecordsByDomain(any(FullDomain.class))).willReturn(List.of());
        given(userService.getUserById(500L)).willThrow(new NoSuchElementException("deleted"));
        given(userDomainService.getUserDomains(500L)).willReturn(List.of());

        AdminIntegrationTestDto.RunResult started = service.startRun(
                AdminIntegrationTestDto.RunRequest.builder()
                        .zone("nulldns.top")
                        .steps(List.of(1, 2, 3, 4, 9))
                        .build(),
                1L, "admin (ID:1)"
        );

        AdminIntegrationTestDto.RunResult finalResult = service.getRunStatus(started.getRunId());
        assertThat(finalResult.getStatus()).isEqualTo("PASSED");
        assertThat(finalResult.getProgressPercent()).isEqualTo(100);
        assertThat(finalResult.getFailedChecks()).isZero();
        assertThat(finalResult.isCleanupSucceeded()).isTrue();
        assertThat(finalResult.isAuditRecorded()).isTrue();
        verify(dailyMetricService).suppressForCurrentThread();
        verify(adminAuditLogService).record(eq(1L), eq("admin (ID:1)"), anyString(), eq("nulldns.top"), anyString());
        verify(lockService).unlock("integration-test:run", "tok-1");
    }

    @Test
    @DisplayName("시나리오 2 회귀: 대량 등록이 일부 실패하면 2단계 최종 결과는 반드시 FAIL이어야 한다")
    void step2_PartialFailure_MarksStepFailed() {
        DomainZone zone = DomainZone.of("nulldns.top");
        given(pdnsService.isAllowZone(zone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(zone)).willReturn(LocalDate.now().plusYears(1));
        given(lockService.lock("integration-test:run", Duration.ofSeconds(180))).willReturn("tok-2");

        User testUser = User.builder().id(501L).provider("test_provider").providerId("it-u")
                .status(UserStatus.ACTIVE).maxDomains(2).build();
        given(userService.signup(eq("test_provider"), anyString())).willReturn(testUser);
        doThrow(new RuntimeException("PDNS fail")).when(pdnsService).syncRecords(any(), anyMap(), eq(501L));

        AdminIntegrationTestDto.RunResult started = service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("nulldns.top").steps(List.of(2)).build(),
                1L, "admin"
        );
        AdminIntegrationTestDto.RunResult result = service.getRunStatus(started.getRunId());

        assertThat(result.getStatus()).isEqualTo("FAILED");
        assertThat(result.getStepResults().get(0).getStatus()).isEqualTo("FAILED");
        // 9단계 미선택 시에도 finally에서 임시 사용자 강제 삭제
        verify(authService).deleteUserAndData(501L);
    }

    @Test
    @DisplayName("시나리오 5 & 7 & 11: 6쌍 양방향(12회) 왕복 + CNAME 끝점(.)/TXT 따옴표 포맷 검증 + 2단계 직후 7단계 슬롯 확보 + 멀티 레코드 차분 동기화")
    void steps5And7And11_RoundTripCnameExclusiveAndMultiDiff() {
        DomainZone zone = DomainZone.of("nulldns.top");
        given(pdnsService.isAllowZone(zone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(zone)).willReturn(LocalDate.now().plusYears(1));
        given(lockService.lock("integration-test:run", Duration.ofSeconds(180))).willReturn("tok-5711");

        User testUser = User.builder().id(502L).provider("test_provider").providerId("it-u")
                .status(UserStatus.ACTIVE).maxDomains(2).build();
        given(userService.signup(eq("test_provider"), anyString())).willReturn(testUser);

        // 간이 인메모리 레코드 저장소 시뮬레이션
        Map<FullDomain, Map<RecordType, DomainRecord>> store = new HashMap<>();
        AtomicLong recSeq = new AtomicLong(1L);

        doAnswer(inv -> {
            FullDomain fd = inv.getArgument(0);
            Map<RecordType, String> desired = inv.getArgument(1);
            if (desired.containsKey(RecordType.CNAME) && desired.size() > 1) {
                throw new IllegalArgumentException("CNAME 레코드는 다른 타입과 공존할 수 없습니다.");
            }
            if (!store.containsKey(fd) && store.size() >= testUser.getMaxDomains()) {
                throw new IllegalStateException("최대 도메인 수 초과");
            }
            Map<RecordType, DomainRecord> recMap = new EnumMap<>(RecordType.class);
            for (Map.Entry<RecordType, String> e : desired.entrySet()) {
                String formatted = PDNSRecordValidator.formatContentByType(e.getKey(), e.getValue().trim());
                recMap.put(e.getKey(), DomainRecord.builder()
                        .id(recSeq.getAndIncrement())
                        .recordType(e.getKey())
                        .content(formatted)
                        .status(Status.ACTIVE)
                        .build());
            }
            store.put(fd, recMap);
            return null;
        }).when(pdnsService).syncRecords(any(FullDomain.class), anyMap(), eq(502L));

        doAnswer(inv -> {
            FullDomain fd = inv.getArgument(1);
            store.remove(fd);
            return null;
        }).when(pdnsService).deleteSubRecord(eq(testUser), any(FullDomain.class));

        given(domainRecordService.getRecord(eq(testUser), any(FullDomain.class), any(RecordType.class)))
                .willAnswer(inv -> {
                    FullDomain fd = inv.getArgument(1);
                    RecordType rt = inv.getArgument(2);
                    Map<RecordType, DomainRecord> recMap = store.get(fd);
                    return recMap == null ? Optional.empty() : Optional.ofNullable(recMap.get(rt));
                });
        given(userDomainService.getUserDomain(eq(testUser), any(FullDomain.class)))
                .willAnswer(inv -> {
                    FullDomain fd = inv.getArgument(1);
                    if (!store.containsKey(fd)) return Optional.empty();
                    return Optional.of(UserDomain.builder()
                            .user(testUser).label(fd.labelValue()).zone(fd.zoneValue())
                            .expiryDate(LocalDate.now().plusMonths(6)).status(Status.ACTIVE).build());
                });

        // 2단계(포화) -> 4단계 생략 -> 5, 7, 11단계 연속 실행 시 슬롯 확보로 모두 통과
        AdminIntegrationTestDto.RunResult started = service.startRun(
                AdminIntegrationTestDto.RunRequest.builder()
                        .zone("nulldns.top")
                        .steps(List.of(2, 5, 7, 11))
                        .build(),
                1L, "admin"
        );
        AdminIntegrationTestDto.RunResult result = service.getRunStatus(started.getRunId());

        assertThat(result.getStatus()).isEqualTo("PASSED");
        assertThat(result.getFailedChecks()).isZero();
        assertThat(result.getStepResults()).allSatisfy(s -> assertThat(s.getStatus()).isEqualTo("PASSED"));
    }

    @Test
    @DisplayName("시나리오 6: 만료 도메인 삭제 확인 및 Pending 3종 조기 종료 재시도 검증")
    void step6_SchedulerExpiryAndPendingEarlyExit() {
        DomainZone zone = DomainZone.of("nulldns.top");
        given(pdnsService.isAllowZone(zone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(zone)).willReturn(LocalDate.now().plusYears(1));
        given(lockService.lock("integration-test:run", Duration.ofSeconds(180))).willReturn("tok-6");

        User testUser = User.builder().id(503L).provider("test_provider").providerId("it-u")
                .status(UserStatus.ACTIVE).maxDomains(5).build();
        given(userService.signup(eq("test_provider"), anyString())).willReturn(testUser);

        given(userDomainService.createUserDomain(eq(testUser), any(FullDomain.class), any(LocalDate.class), any(Status.class)))
                .willAnswer(inv -> {
                    FullDomain fd = inv.getArgument(1);
                    return UserDomain.builder().user(testUser).label(fd.labelValue()).zone(fd.zoneValue())
                            .expiryDate(inv.getArgument(2)).status(inv.getArgument(3)).build();
                });

        // 만료 도메인: deleteExpiryDomain 1회 호출 후 canAddSubDomain=true
        given(userDomainService.canAddSubDomain(any(FullDomain.class))).willReturn(true);

        // pendingDomain 2회차에 3종 모두 완료되어 조기 종료 검증
        AtomicInteger pendingCalls = new AtomicInteger(0);
        doAnswer(inv -> {
            pendingCalls.incrementAndGet();
            return null;
        }).when(subDNSScheduler).pendingDomain();

        given(domainRecordService.getRecordsByDomain(any(FullDomain.class))).willAnswer(inv -> {
            if (pendingCalls.get() >= 2) {
                return List.of();
            }
            return List.of(DomainRecord.builder().status(Status.DELETE_PENDING).build());
        });
        given(domainRecordService.getRecord(eq(testUser), any(FullDomain.class), eq(RecordType.A)))
                .willAnswer(inv -> Optional.of(DomainRecord.builder()
                        .status(pendingCalls.get() >= 2 ? Status.ACTIVE : Status.ADD_PENDING)
                        .content("198.51.100.3")
                        .build()));

        AdminIntegrationTestDto.RunResult started = service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("nulldns.top").steps(List.of(6)).build(),
                1L, "admin"
        );
        AdminIntegrationTestDto.RunResult result = service.getRunStatus(started.getRunId());

        assertThat(result.getStatus()).isEqualTo("PASSED");
        assertThat(pendingCalls.get()).isEqualTo(2); // 8회 다 돌지 않고 2회차에 조기 종료
    }

    @Test
    @DisplayName("시나리오 8: IllegalArgumentException(사전 검증 차단)은 위양성 방지 FAIL, PDNS 실패 후 새 ID로 ACTIVE 원복 시 PASS")
    void step8_RollbackFalsePositivePreventionAndRealRestorePass() {
        DomainZone zone = DomainZone.of("nulldns.top");
        given(pdnsService.isAllowZone(zone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(zone)).willReturn(LocalDate.now().plusYears(1));
        given(lockService.lock("integration-test:run", Duration.ofSeconds(180))).willReturn("tok-8a", "tok-8b");

        User adminUser = User.builder().id(1L).provider("github").providerId("adm").status(UserStatus.ACTIVE).build();
        given(checkAdminService.isAdmin(1L)).willReturn(true);
        given(userService.getUserById(1L)).willReturn(adminUser);

        // Case A: IllegalArgumentException 발생 -> 위양성 방지 FAIL
        doAnswer(inv -> {
            Map<RecordType, String> desired = inv.getArgument(1);
            if (desired.containsKey(RecordType.CNAME)) {
                throw new IllegalArgumentException("옳바르지 않은 파라미터: CNAME");
            }
            return null;
        }).when(pdnsService).syncRecords(any(FullDomain.class), anyMap(), eq(1L));

        DomainRecord originalA = DomainRecord.builder().id(10L).recordType(RecordType.A)
                .content("203.0.113.8").status(Status.ACTIVE).build();
        given(domainRecordService.getRecord(eq(adminUser), any(FullDomain.class), eq(RecordType.A)))
                .willReturn(Optional.of(originalA));
        given(domainRecordService.getRecord(eq(adminUser), any(FullDomain.class), eq(RecordType.CNAME)))
                .willReturn(Optional.empty());

        AdminIntegrationTestDto.RunResult runA = service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("nulldns.top").steps(List.of(8)).build(),
                1L, "admin"
        );
        assertThat(service.getRunStatus(runA.getRunId()).getStatus()).isEqualTo("FAILED");

        // Case B: RuntimeException(PDNS 실패) + restoredA.id != originalA.id -> PASS
        doAnswer(inv -> {
            Map<RecordType, String> desired = inv.getArgument(1);
            if (desired.containsKey(RecordType.CNAME)) {
                throw new RuntimeException("PowerDNS 레코드 반영에 실패했습니다.");
            }
            return null;
        }).when(pdnsService).syncRecords(any(FullDomain.class), anyMap(), eq(1L));

        DomainRecord restoredA = DomainRecord.builder().id(11L).recordType(RecordType.A)
                .content("203.0.113.8").status(Status.ACTIVE).build();
        given(domainRecordService.getRecord(eq(adminUser), any(FullDomain.class), eq(RecordType.A)))
                .willReturn(Optional.of(originalA))
                .willReturn(Optional.of(restoredA));

        AdminIntegrationTestDto.RunResult runB = service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("nulldns.top").steps(List.of(8)).build(),
                1L, "admin"
        );
        AdminIntegrationTestDto.RunResult resultB = service.getRunStatus(runB.getRunId());
        assertThat(resultB.getStatus()).isEqualTo("PASSED");
        assertThat(resultB.getFailedChecks()).isZero();
    }

    @Test
    @DisplayName("시나리오 10: 인프라 사전 진단(Redis 락 획득/중복차단/해제, StatusRegistry 왕복, PDNS 허용 존·만료일 캐시) 검증")
    void step10_InfraPreflight_VerifiesRedisLockStatusAndPdnsZoneExpiry() {
        DomainZone zone = DomainZone.of("nulldns.top");
        given(pdnsService.isAllowZone(zone)).willReturn(true);
        given(expirationDomainDateService.getDomainExpiryDate(zone)).willReturn(LocalDate.now().plusYears(1));
        given(lockService.lock("integration-test:run", Duration.ofSeconds(180))).willReturn("tok-10");

        // 진단용 락 키: 1회차 성공, 2회차 ConcurrencyFailureException
        given(lockService.lock(anyString(), eq(Duration.ofSeconds(15))))
                .willReturn("diag-tok")
                .willThrow(new ConcurrencyFailureException("busy"));

        // StatusRegistry 진단 키 왕복
        Map<String, String> statusMap = new HashMap<>();
        doAnswer(inv -> {
            statusMap.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(statusRegistryService).setStatus(anyString(), anyString());
        given(statusRegistryService.getStatus(anyString())).willAnswer(inv -> statusMap.get(inv.getArgument(0)));

        AdminIntegrationTestDto.RunResult started = service.startRun(
                AdminIntegrationTestDto.RunRequest.builder().zone("nulldns.top").steps(List.of(10)).build(),
                1L, "admin"
        );
        AdminIntegrationTestDto.RunResult result = service.getRunStatus(started.getRunId());

        assertThat(result.getStatus()).isEqualTo("PASSED");
        assertThat(result.getFailedChecks()).isZero();
        verify(lockService, times(1)).unlock(anyString(), eq("diag-tok"));
        // 10단계 단독 실행 시 임시 사용자 생성 불필요
        verify(userService, never()).signup(anyString(), anyString());
    }
}
