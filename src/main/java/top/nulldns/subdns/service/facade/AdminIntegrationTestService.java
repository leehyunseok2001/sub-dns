package top.nulldns.subdns.service.facade;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.SubDNSScheduler;
import top.nulldns.subdns.common.vo.DomainLabel;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.dto.AdminIntegrationTestDto.LogEntry;
import top.nulldns.subdns.dto.AdminIntegrationTestDto.MetaResponse;
import top.nulldns.subdns.dto.AdminIntegrationTestDto.OrphanCleanupResponse;
import top.nulldns.subdns.dto.AdminIntegrationTestDto.RunRequest;
import top.nulldns.subdns.dto.AdminIntegrationTestDto.RunResult;
import top.nulldns.subdns.dto.AdminIntegrationTestDto.StepDefinition;
import top.nulldns.subdns.dto.AdminIntegrationTestDto.StepResult;
import top.nulldns.subdns.dto.AdminIntegrationTestDto.ZoneOption;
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

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
@Slf4j
public class AdminIntegrationTestService {

    public static final String TEST_PROVIDER = "test_provider";
    public static final String GLOBAL_LOCK_KEY = "integration-test:run";
    public static final Duration GLOBAL_LOCK_TTL = Duration.ofSeconds(180);
    public static final String RUN_STATE_KEY_PREFIX = "status:integration-test:run:";
    public static final String ACTIVE_RUN_ID_KEY = "status:integration-test:active-run-id";
    public static final Duration RUN_STATE_TTL = Duration.ofMinutes(30);

    // RFC 2606 .invalid TLD 기반 72자 라벨(총 81자): VARCHAR(255) 안전 + PowerDNS RFC 1035 100% 거부
    static final String INVALID_CNAME_TARGET =
            "label-exceeding-rfc1035-sixty-three-character-limit-for-pdns-reject-test.invalid";

    private static final String DEFAULT_PREFERRED_ZONE = "nulldns.top";
    private static final String SAFE_LABEL_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long DEFAULT_SCHEDULER_RETRY_DELAY_MS = 350L;
    private static final Set<Integer> STEPS_REQUIRING_TEST_USER = Set.of(1, 2, 3, 4, 5, 6, 7, 9, 11);

    private static final List<StepDefinition> STEP_DEFINITIONS = List.of(
            StepDefinition.builder()
                    .stepNumber(1).code("USER_SIGNUP")
                    .name("테스트 사용자 등록")
                    .description("임시 테스트 사용자(test_provider) 생성 및 ACTIVE 상태·최대 도메인 한도 확인")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(2).code("BULK_REGISTER")
                    .name("도메인 대량 등록 (최대 한도)")
                    .description("사용자 maxDomains 한도까지 A 레코드 일괄 등록 및 첫 도메인 만료일 동적 설정 검증")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(3).code("OVERFLOW_LIMIT")
                    .name("최대 도메인 수 초과 검증")
                    .description("한도 도달 상태에서 추가 등록 시 IllegalStateException(최대 도메인 수 초과) 차단 검증")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(4).code("DOMAIN_DELETE")
                    .name("도메인 삭제 기능 테스트")
                    .description("서브도메인 2건 삭제 후 PowerDNS 및 운영 DB(UserDomain·DomainRecord) 실제 제거 확인")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(5).code("RECORD_ROUNDTRIP")
                    .name("레코드 타입 왕복(Round-trip)")
                    .description("A/AAAA/CNAME/TXT 6쌍 양방향(12회) 전환 및 CNAME 끝점(.)·TXT 따옴표 포맷 DB 검증")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(6).code("SCHEDULER_BATCH")
                    .name("스케줄러(Scheduler) 통합 테스트")
                    .description("만료 도메인 자동 삭제 및 ADD/UPDATE/DELETE_PENDING 3종 배치 처리 검증 (실운영 배치 호출)")
                    .category("SCHEDULER_BATCH").categoryLabel("배치 호출")
                    .defaultChecked(false).safePreset(false)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(7).code("CNAME_EXCLUSIVE")
                    .name("CNAME 단독 존재 보장")
                    .description("A+CNAME 동시 요청 차단 및 CNAME 단독 전환 시 기존 A 레코드 자동 삭제·끝점 확인")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(8).code("CNAME_ROLLBACK")
                    .name("CNAME 실패 시 기존 레코드 원복")
                    .description("63자 초과 .invalid CNAME으로 PDNS 실패 유도 후 기존 A 레코드 재생성(id 변경)·ACTIVE 복원 검증")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(9).code("USER_CLEANUP")
                    .name("사용자 및 데이터 완전 삭제")
                    .description("임시 테스트 사용자 회원 탈퇴(deleteUserAndData) 및 소속 도메인·계정 완전 제거 확인")
                    .category("CLEANUP").categoryLabel("자동 정리")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(10).code("INFRA_PREFLIGHT")
                    .name("인프라 사전 진단 (Redis·PDNS·만료일)")
                    .description("Redis 분산 락 획득/중복차단/해제, StatusRegistry 임시 키 왕복, PDNS 허용 존 및 만료일 캐시 점검")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build(),
            StepDefinition.builder()
                    .stepNumber(11).code("MULTI_RECORD_DIFF")
                    .name("멀티 레코드 차분 동기화 (A+AAAA+TXT)")
                    .description("A+AAAA+TXT 동시 등록 후 부분 수정(A 변경·TXT 삭제·AAAA 유지) 차분 동기화 및 DB 일치 검증")
                    .category("SAFE").categoryLabel("안전")
                    .defaultChecked(true).safePreset(true)
                    .build()
    );

    private static final Map<Integer, StepDefinition> STEP_DEFINITION_MAP = buildStepDefinitionMap();

    private final UserService userService;
    private final UserRepository userRepository;
    private final PDNSService pdnsService;
    private final AuthService authService;
    private final SubDNSScheduler subDNSScheduler;
    private final UserDomainService userDomainService;
    private final DomainRecordService domainRecordService;
    private final ExpirationDomainDateService expirationDomainDateService;
    private final CheckAdminService checkAdminService;
    private final DailyMetricService dailyMetricService;
    private final LockService lockService;
    private final StatusRegistryService statusRegistryService;
    private final MaintenanceModeService maintenanceModeService;
    private final AdminAuditLogService adminAuditLogService;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final Executor taskExecutor;
    private final ExecutorService ownedExecutorService;
    private final long schedulerRetryDelayMs;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired
    public AdminIntegrationTestService(
            UserService userService,
            UserRepository userRepository,
            PDNSService pdnsService,
            AuthService authService,
            SubDNSScheduler subDNSScheduler,
            UserDomainService userDomainService,
            DomainRecordService domainRecordService,
            ExpirationDomainDateService expirationDomainDateService,
            CheckAdminService checkAdminService,
            DailyMetricService dailyMetricService,
            LockService lockService,
            StatusRegistryService statusRegistryService,
            MaintenanceModeService maintenanceModeService,
            AdminAuditLogService adminAuditLogService,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper
    ) {
        this(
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
                createDefaultExecutor(),
                true,
                DEFAULT_SCHEDULER_RETRY_DELAY_MS
        );
    }

    // 단위 테스트용 결정적 실행기·지연시간 주입 생성자
    AdminIntegrationTestService(
            UserService userService,
            UserRepository userRepository,
            PDNSService pdnsService,
            AuthService authService,
            SubDNSScheduler subDNSScheduler,
            UserDomainService userDomainService,
            DomainRecordService domainRecordService,
            ExpirationDomainDateService expirationDomainDateService,
            CheckAdminService checkAdminService,
            DailyMetricService dailyMetricService,
            LockService lockService,
            StatusRegistryService statusRegistryService,
            MaintenanceModeService maintenanceModeService,
            AdminAuditLogService adminAuditLogService,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            Executor taskExecutor,
            long schedulerRetryDelayMs
    ) {
        this(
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
                taskExecutor,
                false,
                schedulerRetryDelayMs
        );
    }

    private AdminIntegrationTestService(
            UserService userService,
            UserRepository userRepository,
            PDNSService pdnsService,
            AuthService authService,
            SubDNSScheduler subDNSScheduler,
            UserDomainService userDomainService,
            DomainRecordService domainRecordService,
            ExpirationDomainDateService expirationDomainDateService,
            CheckAdminService checkAdminService,
            DailyMetricService dailyMetricService,
            LockService lockService,
            StatusRegistryService statusRegistryService,
            MaintenanceModeService maintenanceModeService,
            AdminAuditLogService adminAuditLogService,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            Executor taskExecutor,
            boolean ownsExecutor,
            long schedulerRetryDelayMs
    ) {
        this.userService = userService;
        this.userRepository = userRepository;
        this.pdnsService = pdnsService;
        this.authService = authService;
        this.subDNSScheduler = subDNSScheduler;
        this.userDomainService = userDomainService;
        this.domainRecordService = domainRecordService;
        this.expirationDomainDateService = expirationDomainDateService;
        this.checkAdminService = checkAdminService;
        this.dailyMetricService = dailyMetricService;
        this.lockService = lockService;
        this.statusRegistryService = statusRegistryService;
        this.maintenanceModeService = maintenanceModeService;
        this.adminAuditLogService = adminAuditLogService;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.taskExecutor = taskExecutor;
        this.ownedExecutorService = (ownsExecutor && taskExecutor instanceof ExecutorService es) ? es : null;
        this.schedulerRetryDelayMs = Math.max(0L, schedulerRetryDelayMs);
    }

    private static ExecutorService createDefaultExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "admin-it-runner");
            t.setDaemon(true);
            return t;
        });
    }

    private static Map<Integer, StepDefinition> buildStepDefinitionMap() {
        Map<Integer, StepDefinition> map = new LinkedHashMap<>();
        for (StepDefinition def : STEP_DEFINITIONS) {
            map.put(def.getStepNumber(), def);
        }
        return Map.copyOf(map);
    }

    @PreDestroy
    void shutdownExecutor() {
        if (ownedExecutorService != null) {
            ownedExecutorService.shutdown();
        }
    }

    /**
     * 통합 테스트 메타 정보(허용 존, 11개 시나리오 정의, 잔류 고아 계정 수, 실행 중 runId) 조회
     */
    public MetaResponse getMeta() {
        LocalDate today = LocalDate.now();
        Set<DomainZone> cachedZones = pdnsService.getCachedZones();
        List<DomainZone> sortedZones = (cachedZones == null ? List.<DomainZone>of() : cachedZones.stream()
                .sorted(Comparator.comparing(DomainZone::value))
                .toList());

        List<ZoneOption> zoneOptions = new ArrayList<>(sortedZones.size());
        String defaultZone = null;
        String firstSelectableZone = null;

        for (DomainZone zone : sortedZones) {
            boolean allowZone = pdnsService.isAllowZone(zone);
            LocalDate maxExpiry = resolveMaxExpiryOrNull(zone);
            boolean expiryConfigured = maxExpiry != null;
            boolean selectable = allowZone && expiryConfigured && !maxExpiry.isBefore(today);

            zoneOptions.add(ZoneOption.builder()
                    .name(zone.value())
                    .expiryConfigured(expiryConfigured)
                    .maxExpiryDate(expiryConfigured ? maxExpiry.toString() : null)
                    .selectable(selectable)
                    .build());

            if (selectable) {
                if (DEFAULT_PREFERRED_ZONE.equals(zone.value())) {
                    defaultZone = zone.value();
                }
                if (firstSelectableZone == null) {
                    firstSelectableZone = zone.value();
                }
            }
        }

        if (defaultZone == null) {
            defaultZone = firstSelectableZone != null
                    ? firstSelectableZone
                    : (zoneOptions.isEmpty() ? null : zoneOptions.get(0).getName());
        }

        long orphanCount = userRepository.countByProvider(TEST_PROVIDER);
        boolean maintenanceEnabled = maintenanceModeService != null && maintenanceModeService.isMaintenanceEnabled();
        String activeRunId = findActiveRunningRunId();

        return MetaResponse.builder()
                .zones(zoneOptions)
                .defaultZone(defaultZone)
                .steps(STEP_DEFINITIONS)
                .orphanTestUserCount(orphanCount)
                .maintenanceEnabled(maintenanceEnabled)
                .activeRunId(activeRunId)
                .build();
    }

    /**
     * 선택한 존·시나리오로 비동기 통합 테스트 시작 (전역 분산 락 180초 선점, Redis 상태 저장)
     */
    public RunResult startRun(RunRequest request, Long adminUserId, String adminLabel) {
        if (request == null) {
            throw new IllegalArgumentException("실행 요청 본문이 비어 있습니다.");
        }
        if (request.getZone() == null || request.getZone().isBlank()) {
            throw new IllegalArgumentException("테스트 대상 존(zone)을 선택해야 합니다.");
        }
        DomainZone targetZone = DomainZone.of(request.getZone());

        List<Integer> selectedSteps = validateAndNormalizeSteps(request.getSteps());
        LocalDate maxZoneExpiry = validateTargetZone(targetZone);

        String lockToken = lockService.lock(GLOBAL_LOCK_KEY, GLOBAL_LOCK_TTL);

        String runId = UUID.randomUUID().toString();
        String startedAt = LocalDateTime.now().format(TIME_FORMATTER);

        List<StepResult> initialStepResults = new ArrayList<>(selectedSteps.size());
        for (Integer stepNumber : selectedSteps) {
            StepDefinition def = STEP_DEFINITION_MAP.get(stepNumber);
            initialStepResults.add(StepResult.builder()
                    .stepNumber(stepNumber)
                    .title(formatStepTitle(def))
                    .status("PENDING")
                    .elapsedMs(0L)
                    .logs(new ArrayList<>())
                    .build());
        }

        RunResult initialResult = RunResult.builder()
                .runId(runId)
                .zone(targetZone.value())
                .status("RUNNING")
                .selectedSteps(selectedSteps)
                .currentStep(selectedSteps.get(0))
                .completedStepCount(0)
                .totalStepCount(selectedSteps.size())
                .progressPercent(0)
                .totalChecks(0)
                .passedChecks(0)
                .failedChecks(0)
                .startedAt(startedAt)
                .finishedAt(null)
                .elapsedMs(0L)
                .cleanupSucceeded(true)
                .cleanupWarnings(new ArrayList<>())
                .auditRecorded(false)
                .stepResults(initialStepResults)
                .build();

        try {
            saveRunResult(initialResult);
            saveActiveRunId(runId);

            RunContext context = new RunContext(
                    runId, targetZone, maxZoneExpiry, selectedSteps, adminUserId, adminLabel, lockToken
            );
            taskExecutor.execute(() -> executeRun(context, initialResult));
        } catch (RuntimeException e) {
            safeUnlockGlobal(lockToken);
            throw e;
        }

        return initialResult;
    }

    /**
     * 실행 중인(또는 최근 30분 내 완료된) 통합 테스트 상태·로그 조회
     */
    public RunResult getRunStatus(String runId) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId가 비어 있습니다.");
        }
        RunResult result = loadRunResult(runId.trim());
        if (result == null) {
            throw new NoSuchElementException("해당 실행 이력을 찾을 수 없습니다: " + runId);
        }
        return result;
    }

    /**
     * 장애 등으로 잔류한 test_provider 임시 계정 및 소속 도메인/레코드 일괄 정리
     */
    public OrphanCleanupResponse cleanupOrphanTestUsers() {
        String lockToken = lockService.lock(GLOBAL_LOCK_KEY, GLOBAL_LOCK_TTL);
        try (AutoCloseable ignoredMetricSuppression = dailyMetricService.suppressForCurrentThread()) {
            List<User> orphans = userRepository.findByProvider(TEST_PROVIDER);
            int found = orphans.size();
            int deleted = 0;
            List<String> errors = new ArrayList<>();

            for (User orphan : orphans) {
                try {
                    authService.deleteUserAndData(orphan.getId());
                    deleted++;
                } catch (Exception e) {
                    String msg = String.format("userId=%d(%s) 정리 실패: %s",
                            orphan.getId(), orphan.getProviderId(), e.getMessage());
                    log.error("잔류 테스트 계정 정리 실패 - {}", msg, e);
                    errors.add(msg);
                }
            }

            return OrphanCleanupResponse.builder()
                    .foundUsers(found)
                    .deletedUsers(deleted)
                    .errors(errors)
                    .build();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("잔류 테스트 계정 정리 중 오류가 발생했습니다.", e);
        } finally {
            safeUnlockGlobal(lockToken);
        }
    }

    // --- 비동기 본 실행 오케스트레이션 ---

    private void executeRun(RunContext ctx, RunResult state) {
        long runStartNanos = System.nanoTime();
        User testUser = null;
        Long testUserId = null;
        List<FullDomain> registeredDomains = new ArrayList<>();
        boolean fatalError = false;

        Map<Integer, StepResult> stepResultMap = new LinkedHashMap<>();
        for (StepResult sr : state.getStepResults()) {
            stepResultMap.put(sr.getStepNumber(), sr);
        }

        boolean needsTestUser = ctx.selectedSteps().stream().anyMatch(STEPS_REQUIRING_TEST_USER::contains);

        try (AutoCloseable ignoredMetricSuppression = dailyMetricService.suppressForCurrentThread()) {
            // 1번이 선택되지 않았더라도 2~7·9·11번 중 하나라도 포함되면 기초 testUser 선준비
            if (needsTestUser && !ctx.selectedSteps().contains(1)) {
                String providerId = "it-" + UUID.randomUUID();
                testUser = userService.signup(TEST_PROVIDER, providerId);
                testUserId = testUser.getId();
            }

            for (Integer stepNum : ctx.selectedSteps()) {
                StepResult stepResult = stepResultMap.get(stepNum);
                long stepStartNanos = System.nanoTime();
                state.setCurrentStep(stepNum);
                stepResult.setStatus("RUNNING");
                saveRunResult(state);

                try {
                    switch (stepNum) {
                        case 1 -> {
                            testUser = runStep1UserSignup(stepResult);
                            testUserId = (testUser != null) ? testUser.getId() : null;
                        }
                        case 2 -> runStep2BulkRegister(ctx, testUser, registeredDomains, stepResult);
                        case 3 -> runStep3OverflowLimit(ctx, testUser, registeredDomains, stepResult);
                        case 4 -> runStep4DomainDelete(ctx, testUser, registeredDomains, stepResult);
                        case 5 -> runStep5RecordRoundTrip(ctx, testUser, registeredDomains, stepResult);
                        case 6 -> runStep6SchedulerBatch(ctx, testUser, state, stepResult);
                        case 7 -> runStep7CnameExclusive(ctx, testUser, registeredDomains, stepResult);
                        case 8 -> runStep8CnameRollback(ctx, state, stepResult);
                        case 9 -> {
                            boolean deleted = runStep9UserCleanup(testUserId, stepResult);
                            if (deleted) {
                                testUserId = null;
                                testUser = null;
                                registeredDomains.clear();
                            }
                        }
                        case 10 -> runStep10InfraPreflight(ctx, stepResult);
                        case 11 -> runStep11MultiRecordDiff(ctx, testUser, registeredDomains, stepResult);
                        default -> addLog(stepResult, false, "지원하지 않는 시나리오 번호: " + stepNum);
                    }
                } catch (Exception e) {
                    log.error("통합 테스트 {}단계 실행 중 예기치 못한 오류 (runId={})", stepNum, ctx.runId(), e);
                    addLog(stepResult, false, "단계 실행 중 예기치 못한 오류: " + safeErrorMessage(e));
                }

                long stepElapsedMs = (System.nanoTime() - stepStartNanos) / 1_000_000L;
                stepResult.setElapsedMs(stepElapsedMs);

                boolean stepPassed = !stepResult.getLogs().isEmpty()
                        && stepResult.getLogs().stream().allMatch(LogEntry::isOk);
                stepResult.setStatus(stepPassed ? "PASSED" : "FAILED");

                recalculateSummary(state, runStartNanos);
                saveRunResult(state);
            }
        } catch (Exception e) {
            fatalError = true;
            log.error("통합 테스트 치명적 오류 (runId={})", ctx.runId(), e);
            state.getCleanupWarnings().add("치명적 실행 오류: " + safeErrorMessage(e));
        } finally {
            // 임시 test_provider 계정 강제 정리 (9단계 미선택·실패 시에도 고아 방지)
            if (testUserId != null) {
                try {
                    authService.deleteUserAndData(testUserId);
                } catch (Exception e) {
                    state.setCleanupSucceeded(false);
                    String warn = String.format("임시 계정(test_provider, userId=%d) 자동 정리 실패: %s",
                            testUserId, safeErrorMessage(e));
                    state.getCleanupWarnings().add(warn);
                    log.error("[통합테스트 정리실패] {}", warn, e);
                }
            }

            recalculateSummary(state, runStartNanos);
            state.setCurrentStep(null);
            state.setProgressPercent(100);
            state.setFinishedAt(LocalDateTime.now().format(TIME_FORMATTER));
            state.setStatus(fatalError ? "ERROR" : (state.getFailedChecks() == 0 ? "PASSED" : "FAILED"));

            // 감사 로그 1건 기록
            if (adminAuditLogService != null) {
                String detail = String.format("상태=%s, 시나리오=%s, 통과=%d/%d, 정리=%s",
                        state.getStatus(),
                        ctx.selectedSteps(),
                        state.getPassedChecks(),
                        state.getTotalChecks(),
                        state.isCleanupSucceeded() ? "성공" : "경고(" + state.getCleanupWarnings().size() + "건)");
                adminAuditLogService.record(ctx.adminUserId(), ctx.adminLabel(), "운영 통합 테스트", ctx.zone().value(), detail);
                state.setAuditRecorded(true);
            }

            saveRunResult(state);
            clearActiveRunIdIfMatches(ctx.runId());
            safeUnlockGlobal(ctx.lockToken());
        }
    }

    // --- 시나리오 1 ~ 11 구현 ---

    private User runStep1UserSignup(StepResult step) {
        String providerId = "it-" + UUID.randomUUID();
        User created = userService.signup(TEST_PROVIDER, providerId);
        if (created == null || created.getId() == null) {
            addLog(step, false, "임시 사용자 생성 실패 (반환 객체 또는 ID가 null)");
            return null;
        }
        boolean statusOk = created.getStatus() == UserStatus.ACTIVE;
        boolean maxDomainsOk = created.getMaxDomains() > 0;
        addLog(step, statusOk && maxDomainsOk,
                String.format("임시 사용자 등록 확인 (userId=%d, status=%s, maxDomains=%d)",
                        created.getId(), created.getStatus(), created.getMaxDomains()));
        return created;
    }

    private void runStep2BulkRegister(RunContext ctx, User testUser, List<FullDomain> registeredDomains, StepResult step) {
        if (testUser == null) {
            addLog(step, false, "임시 테스트 사용자가 준비되지 않아 대량 등록을 진행할 수 없습니다.");
            return;
        }
        int limit = testUser.getMaxDomains();
        if (limit <= 0) {
            addLog(step, false, "테스트 사용자 maxDomains가 0 이하입니다: " + limit);
            return;
        }

        LocalDate today = LocalDate.now();
        int succeeded = 0;

        for (int i = 0; i < limit; i++) {
            FullDomain fullDomain = FullDomain.of(generateSafeLabel("reg"), ctx.zone());
            String ip = "192.0.2." + ((i % 20) + 1);
            try {
                pdnsService.syncRecords(fullDomain, Map.of(RecordType.A, ip), testUser.getId());
                registeredDomains.add(fullDomain);
                succeeded++;
                addLog(step, true, String.format("도메인 등록 성공 (%d/%d): %s -> %s", succeeded, limit, fullDomain, ip));

                if (i == 0) {
                    UserDomain created = userDomainService.getUserDomain(testUser, fullDomain).orElse(null);
                    boolean expiryValid = created != null
                            && created.getExpiryDate() != null
                            && !created.getExpiryDate().isBefore(today)
                            && !created.getExpiryDate().isAfter(ctx.maxZoneExpiry());
                    addLog(step, expiryValid,
                            expiryValid
                                    ? "첫 도메인 만료일 동적 설정 검증 성공 (만료일: " + created.getExpiryDate() + ")"
                                    : "첫 도메인 만료일 동적 설정 검증 실패 (조회값: "
                                      + (created != null ? created.getExpiryDate() : "null") + ")");
                }
            } catch (Exception e) {
                addLog(step, false, String.format("도메인 등록 실패 (%s): %s", fullDomain, safeErrorMessage(e)));
            }
        }

        boolean allRegistered = succeeded == limit;
        addLog(step, allRegistered,
                String.format("대량 등록 최종 결과: %d/%d개 등록 완료", succeeded, limit));
    }

    private void runStep3OverflowLimit(RunContext ctx, User testUser, List<FullDomain> registeredDomains, StepResult step) {
        if (testUser == null) {
            addLog(step, false, "임시 테스트 사용자가 준비되지 않았습니다.");
            return;
        }
        int limit = testUser.getMaxDomains();
        int idx = 0;
        while (registeredDomains.size() < limit) {
            FullDomain fillDomain = FullDomain.of(generateSafeLabel("fill"), ctx.zone());
            String ip = "192.0.2." + (((idx++) % 20) + 1);
            try {
                pdnsService.syncRecords(fillDomain, Map.of(RecordType.A, ip), testUser.getId());
                registeredDomains.add(fillDomain);
            } catch (Exception e) {
                addLog(step, false, "한도 채우기용 기초 도메인 등록 실패 (" + fillDomain + "): " + safeErrorMessage(e));
                return;
            }
        }
        addLog(step, true, String.format("한도 포화 상태 준비 완료 (%d/%d개)", registeredDomains.size(), limit));

        FullDomain overflowDomain = FullDomain.of(generateSafeLabel("ovf"), ctx.zone());
        try {
            pdnsService.syncRecords(overflowDomain, Map.of(RecordType.A, "198.51.100.9"), testUser.getId());
            registeredDomains.add(overflowDomain);
            addLog(step, false, "최대 도메인 수 초과 시도가 차단되지 않고 성공했습니다 (버그 의심)");
        } catch (IllegalStateException e) {
            boolean expectedMessage = e.getMessage() != null && e.getMessage().contains("최대 도메인 수 초과");
            addLog(step, expectedMessage,
                    expectedMessage
                            ? "최대 도메인 수 초과 차단 확인 성공: " + e.getMessage()
                            : "IllegalStateException 발생했으나 예상 메시지 불일치: " + e.getMessage());
        } catch (Exception e) {
            addLog(step, false, "예상치 못한 예외 타입 발생: " + safeErrorMessage(e));
        }
    }

    private void runStep4DomainDelete(RunContext ctx, User testUser, List<FullDomain> registeredDomains, StepResult step) {
        if (testUser == null) {
            addLog(step, false, "임시 테스트 사용자가 준비되지 않았습니다.");
            return;
        }
        while (registeredDomains.size() < 2) {
            FullDomain delDomain = FullDomain.of(generateSafeLabel("del"), ctx.zone());
            try {
                pdnsService.syncRecords(delDomain, Map.of(RecordType.A, "192.0.2.2"), testUser.getId());
                registeredDomains.add(delDomain);
            } catch (Exception e) {
                addLog(step, false, "삭제 테스트용 도메인 보충 실패 (" + delDomain + "): " + safeErrorMessage(e));
                return;
            }
        }

        for (int i = 0; i < 2; i++) {
            FullDomain domainToDelete = registeredDomains.remove(0);
            try {
                pdnsService.deleteSubRecord(testUser, domainToDelete);
                boolean domainRemoved = userDomainService.getUserDomain(domainToDelete).isEmpty();
                boolean recordsRemoved = domainRecordService.getRecordsByDomain(domainToDelete).isEmpty();
                addLog(step, domainRemoved && recordsRemoved,
                        domainRemoved && recordsRemoved
                                ? "도메인 삭제 및 DB(UserDomain·DomainRecord) 제거 확인 성공: " + domainToDelete
                                : String.format("도메인 삭제 후 DB 잔존 감지 (%s): domainRemoved=%s, recordsRemoved=%s",
                                  domainToDelete, domainRemoved, recordsRemoved));
            } catch (Exception e) {
                addLog(step, false, "도메인 삭제 실패 (" + domainToDelete + "): " + safeErrorMessage(e));
            }
        }
    }

    private void runStep5RecordRoundTrip(RunContext ctx, User testUser, List<FullDomain> registeredDomains, StepResult step) {
        if (testUser == null) {
            addLog(step, false, "임시 테스트 사용자가 준비되지 않았습니다.");
            return;
        }
        if (!ensureDomainSlotAvailable(testUser, registeredDomains, step)) {
            return;
        }

        String cnameInput = "target." + ctx.zone().value();
        Map<RecordType, String> rawInputs = Map.of(
                RecordType.A, "198.51.100.1",
                RecordType.AAAA, "2001:db8::1",
                RecordType.CNAME, cnameInput,
                RecordType.TXT, "subdns-it-txt"
        );
        Map<RecordType, String> expectedStored = Map.of(
                RecordType.A, "198.51.100.1",
                RecordType.AAAA, "2001:db8::1",
                RecordType.CNAME, cnameInput + ".",
                RecordType.TXT, "\"subdns-it-txt\""
        );

        // 4개 타입의 6개 무방향 쌍 양방향(12회 전환) 왕복 검증
        List<RecordType[]> pairs = List.of(
                new RecordType[]{RecordType.A, RecordType.AAAA},
                new RecordType[]{RecordType.A, RecordType.CNAME},
                new RecordType[]{RecordType.A, RecordType.TXT},
                new RecordType[]{RecordType.AAAA, RecordType.CNAME},
                new RecordType[]{RecordType.AAAA, RecordType.TXT},
                new RecordType[]{RecordType.CNAME, RecordType.TXT}
        );

        for (RecordType[] pair : pairs) {
            RecordType from = pair[0];
            RecordType to = pair[1];
            FullDomain targetDomain = FullDomain.of(generateSafeLabel("rt"), ctx.zone());
            try {
                // 1) 초기 생성
                pdnsService.syncRecords(targetDomain, Map.of(from, rawInputs.get(from)), testUser.getId());
                if (!verifySingleRecordInDb(testUser, targetDomain, from, expectedStored.get(from), null)) {
                    addLog(step, false, String.format("[%s <-> %s] 초기 %s 레코드 DB 포맷 검증 실패", from, to, from));
                    continue;
                }

                // 2) from -> to 전환
                pdnsService.syncRecords(targetDomain, Map.of(to, rawInputs.get(to)), testUser.getId());
                boolean forwardOk = verifySingleRecordInDb(testUser, targetDomain, to, expectedStored.get(to), from);
                addLog(step, forwardOk,
                        forwardOk
                                ? String.format("왕복 전환 성공: %s -> %s (DB=%s)", from, to, expectedStored.get(to))
                                : String.format("왕복 전환 DB 불일치: %s -> %s (기대=%s)", from, to, expectedStored.get(to)));

                // 3) to -> from 복구
                pdnsService.syncRecords(targetDomain, Map.of(from, rawInputs.get(from)), testUser.getId());
                boolean backwardOk = verifySingleRecordInDb(testUser, targetDomain, from, expectedStored.get(from), to);
                addLog(step, backwardOk,
                        backwardOk
                                ? String.format("왕복 복구 성공: %s -> %s (DB=%s)", to, from, expectedStored.get(from))
                                : String.format("왕복 복구 DB 불일치: %s -> %s (기대=%s)", to, from, expectedStored.get(from)));
            } catch (Exception e) {
                addLog(step, false, String.format("왕복 테스트 실패 (%s <-> %s): %s", from, to, safeErrorMessage(e)));
            } finally {
                try {
                    pdnsService.deleteSubRecord(testUser, targetDomain);
                } catch (Exception ignored) {
                    // 임시 사용자 탈퇴 시 최종 정리됨
                }
            }
        }
    }

    private void runStep6SchedulerBatch(RunContext ctx, User testUser, RunResult state, StepResult step) {
        if (testUser == null) {
            addLog(step, false, "임시 테스트 사용자가 준비되지 않았습니다.");
            return;
        }

        // [6-1] 만료 도메인 자동 삭제 검증
        FullDomain expiredFullDomain = FullDomain.of(generateSafeLabel("exp"), ctx.zone());
        try {
            UserDomain expiredDomain = userDomainService.createUserDomain(
                    testUser, expiredFullDomain, LocalDate.now().minusDays(1), Status.ACTIVE
            );
            domainRecordService.createRecord(expiredDomain, RecordType.A, "198.51.100.2", 3600, Status.ACTIVE);
            addLog(step, true, "[6-1] 어제 만료 테스트 도메인 생성 완료: " + expiredFullDomain);

            boolean deleted = false;
            for (int attempt = 1; attempt <= 3; attempt++) {
                subDNSScheduler.deleteExpiryDomain();
                if (userDomainService.canAddSubDomain(expiredFullDomain)) {
                    deleted = true;
                    break;
                }
                sleepQuietly(schedulerRetryDelayMs);
            }
            addLog(step, deleted,
                    deleted ? "[6-1] 만료 도메인 자동 삭제 확인 성공" : "[6-1] 만료 도메인 자동 삭제 실패 (여전히 존재)");
        } catch (Exception e) {
            addLog(step, false, "[6-1] 만료 도메인 배치 검증 중 오류: " + safeErrorMessage(e));
        } finally {
            if (!userDomainService.canAddSubDomain(expiredFullDomain)) {
                try {
                    pdnsService.deleteSubRecord(testUser, expiredFullDomain);
                } catch (Exception e) {
                    state.setCleanupSucceeded(false);
                    state.getCleanupWarnings().add("6-1 만료 테스트 도메인 정리 실패(" + expiredFullDomain + "): " + safeErrorMessage(e));
                }
            }
        }

        // [6-2] Pending 3종(ADD, UPDATE, DELETE) 처리 검증 (락 경합 인지 재시도 + 조기 종료)
        Status[] pendingStatuses = {Status.ADD_PENDING, Status.UPDATE_PENDING, Status.DELETE_PENDING};
        List<FullDomain> pendingDomains = new ArrayList<>(3);
        try {
            for (Status st : pendingStatuses) {
                FullDomain pendingDomain = FullDomain.of(generateSafeLabel("pnd"), ctx.zone());
                UserDomain domain = userDomainService.createUserDomain(
                        testUser,
                        pendingDomain,
                        LocalDate.now().plusMonths(6),
                        st == Status.ADD_PENDING ? Status.ADD_PENDING : Status.ACTIVE
                );
                domainRecordService.createRecord(domain, RecordType.A, "198.51.100.3", 3600, st);
                pendingDomains.add(pendingDomain);
            }
            addLog(step, true, "[6-2] Pending 3종(ADD/UPDATE/DELETE) 테스트 데이터 생성 완료");

            int attemptsUsed = 0;
            for (int attempt = 1; attempt <= 8; attempt++) {
                attemptsUsed = attempt;
                subDNSScheduler.pendingDomain();
                if (allPendingTargetsReached(testUser, pendingStatuses, pendingDomains)) {
                    break;
                }
                sleepQuietly(schedulerRetryDelayMs);
            }
            addLog(step, true, String.format("[6-2] pendingDomain() 스케줄러 실행 완료 (%d회 호출)", attemptsUsed));

            for (int i = 0; i < pendingStatuses.length; i++) {
                Status originalStatus = pendingStatuses[i];
                FullDomain pendingDomain = pendingDomains.get(i);
                if (originalStatus == Status.DELETE_PENDING) {
                    boolean removed = domainRecordService.getRecordsByDomain(pendingDomain).isEmpty();
                    addLog(step, removed,
                            removed ? "[6-2] DELETE_PENDING 처리 확인 성공 (삭제됨)"
                                    : "[6-2] DELETE_PENDING 처리 실패 (레코드 잔존)");
                } else {
                    DomainRecord check = domainRecordService.getRecord(testUser, pendingDomain, RecordType.A).orElse(null);
                    boolean active = check != null && check.getStatus() == Status.ACTIVE;
                    addLog(step, active,
                            active ? "[6-2] " + originalStatus.name() + " -> ACTIVE 전환 확인 성공"
                                   : "[6-2] " + originalStatus.name() + " -> ACTIVE 전환 실패");
                }
            }
        } catch (Exception e) {
            addLog(step, false, "[6-2] Pending 배치 검증 중 오류: " + safeErrorMessage(e));
        } finally {
            for (FullDomain pendingDomain : pendingDomains) {
                try {
                    pdnsService.deleteSubRecord(testUser, pendingDomain);
                } catch (Exception ignored) {
                    // 이미 삭제된 DELETE_PENDING이거나 임시 계정 삭제 시 정리
                }
            }
        }
    }

    private void runStep7CnameExclusive(RunContext ctx, User testUser, List<FullDomain> registeredDomains, StepResult step) {
        if (testUser == null) {
            addLog(step, false, "임시 테스트 사용자가 준비되지 않았습니다.");
            return;
        }
        if (!ensureDomainSlotAvailable(testUser, registeredDomains, step)) {
            return;
        }

        FullDomain coexistDomain = FullDomain.of(generateSafeLabel("cn"), ctx.zone());
        String cnameTarget = "cname-target." + ctx.zone().value();
        try {
            pdnsService.syncRecords(coexistDomain, Map.of(RecordType.A, "203.0.113.1"), testUser.getId());
            addLog(step, true, "기준 A 레코드(203.0.113.1) 등록 성공");

            boolean blocked = false;
            try {
                pdnsService.syncRecords(
                        coexistDomain,
                        Map.of(RecordType.A, "203.0.113.1", RecordType.CNAME, cnameTarget),
                        testUser.getId()
                );
            } catch (IllegalArgumentException e) {
                blocked = true;
            }
            addLog(step, blocked,
                    blocked ? "A + CNAME 동시 요청 차단 확인 성공" : "A + CNAME 동시 요청이 차단되지 않음 (실패)");

            pdnsService.syncRecords(coexistDomain, Map.of(RecordType.CNAME, cnameTarget), testUser.getId());
            boolean aDeleted = domainRecordService.getRecord(testUser, coexistDomain, RecordType.A).isEmpty();
            DomainRecord activeCname = domainRecordService.getRecord(testUser, coexistDomain, RecordType.CNAME).orElse(null);
            boolean cnameValid = activeCname != null
                    && activeCname.getStatus() == Status.ACTIVE
                    && (cnameTarget + ".").equals(activeCname.getContent());

            addLog(step, aDeleted && cnameValid,
                    aDeleted && cnameValid
                            ? "CNAME 단독 전환 시 기존 A 자동 삭제 및 끝점(.) 저장 확인 성공 (" + activeCname.getContent() + ")"
                            : String.format("CNAME 단독 보장 실패 (aDeleted=%s, cnameValid=%s)", aDeleted, cnameValid));
        } catch (Exception e) {
            addLog(step, false, "CNAME 단독 존재 테스트 중 오류: " + safeErrorMessage(e));
        } finally {
            try {
                pdnsService.deleteSubRecord(testUser, coexistDomain);
            } catch (Exception ignored) {
                // 임시 계정 삭제 시 정리
            }
        }
    }

    private void runStep8CnameRollback(RunContext ctx, RunResult state, StepResult step) {
        if (ctx.adminUserId() == null || !checkAdminService.isAdmin(ctx.adminUserId())) {
            addLog(step, false, "관리자 세션(adminUserId) 확인 실패 또는 관리자 권한 없음");
            return;
        }

        User adminUser = userService.getUserById(ctx.adminUserId());
        FullDomain rollbackDomain = FullDomain.of(generateSafeLabel("rb"), ctx.zone());
        boolean createdBaseline = false;

        try {
            pdnsService.syncRecords(rollbackDomain, Map.of(RecordType.A, "203.0.113.8"), ctx.adminUserId());
            createdBaseline = true;
            DomainRecord originalA = domainRecordService.getRecord(adminUser, rollbackDomain, RecordType.A).orElse(null);
            Long originalRecordId = (originalA != null) ? originalA.getId() : null;
            addLog(step, originalA != null,
                    originalA != null
                            ? String.format("기준 A 레코드(203.0.113.8, id=%s) 등록 성공", originalRecordId)
                            : "기준 A 레코드 DB 조회 실패");

            boolean pdnsFailureObserved = false;
            try {
                pdnsService.syncRecords(rollbackDomain, Map.of(RecordType.CNAME, INVALID_CNAME_TARGET), ctx.adminUserId());
                addLog(step, false, "63자 초과 CNAME이 거부되지 않고 성공했습니다 (버그 의심)");
            } catch (IllegalArgumentException e) {
                // 위양성 방지: 사전 검증 차단은 PowerDNS 원복 경로가 실행되지 않은 것임
                addLog(step, false, "사전 검증(IllegalArgumentException)에서 차단되어 PDNS 원복 경로 미실행: " + e.getMessage());
            } catch (RuntimeException e) {
                pdnsFailureObserved = true;
                addLog(step, true, "PowerDNS 반영 실패 예외 정상 감지: " + safeErrorMessage(e));
            }

            if (!pdnsFailureObserved) {
                return;
            }

            DomainRecord restoredA = domainRecordService.getRecord(adminUser, rollbackDomain, RecordType.A).orElse(null);
            DomainRecord failedCname = domainRecordService.getRecord(adminUser, rollbackDomain, RecordType.CNAME).orElse(null);

            boolean contentAndStatusOk = restoredA != null
                    && restoredA.getStatus() == Status.ACTIVE
                    && "203.0.113.8".equals(restoredA.getContent());
            boolean recreatedProof = restoredA != null
                    && (originalRecordId == null || !originalRecordId.equals(restoredA.getId()));
            boolean cnameRemoved = failedCname == null;

            boolean restoredOk = contentAndStatusOk && recreatedProof && cnameRemoved;
            addLog(step, restoredOk,
                    restoredOk
                            ? String.format("기존 A 레코드 원복 확인 성공 (oldId=%s -> newId=%s, ACTIVE, CNAME 제거)",
                              originalRecordId, restoredA.getId())
                            : String.format("원복 검증 실패 (contentAndStatusOk=%s, recreatedProof=%s, cnameRemoved=%s)",
                              contentAndStatusOk, recreatedProof, cnameRemoved));
        } catch (Exception e) {
            addLog(step, false, "원복 테스트 실행 중 예기치 못한 오류: " + safeErrorMessage(e));
        } finally {
            if (createdBaseline) {
                try {
                    pdnsService.deleteSubRecord(adminUser, rollbackDomain);
                } catch (Exception e) {
                    state.setCleanupSucceeded(false);
                    String warn = String.format("8단계 관리자 테스트 도메인(%s) 정리 실패: %s",
                            rollbackDomain, safeErrorMessage(e));
                    state.getCleanupWarnings().add(warn);
                    log.error("[통합테스트 정리실패] {}", warn, e);
                }
            }
        }
    }

    private boolean runStep9UserCleanup(Long testUserId, StepResult step) {
        if (testUserId == null) {
            addLog(step, false, "삭제할 임시 테스트 사용자가 없습니다.");
            return false;
        }
        authService.deleteUserAndData(testUserId);
        boolean userRemoved = false;
        try {
            userService.getUserById(testUserId);
        } catch (NoSuchElementException e) {
            userRemoved = true;
        }
        boolean domainsRemoved = userDomainService.getUserDomains(testUserId).isEmpty();
        boolean ok = userRemoved && domainsRemoved;
        addLog(step, ok,
                ok ? "임시 사용자 및 모든 소속 도메인/레코드 완전 삭제 확인 성공"
                   : String.format("임시 사용자 삭제 검증 실패 (userRemoved=%s, domainsRemoved=%s)", userRemoved, domainsRemoved));
        return ok;
    }

    private void runStep10InfraPreflight(RunContext ctx, StepResult step) {
        // 1) Redis 분산 락 획득 -> 중복 차단 -> 해제 왕복
        String diagLockKey = "integration-test:diag:" + UUID.randomUUID();
        String diagToken = null;
        try {
            diagToken = lockService.lock(diagLockKey, Duration.ofSeconds(15));
            boolean duplicateBlocked = false;
            try {
                lockService.lock(diagLockKey, Duration.ofSeconds(15));
            } catch (ConcurrencyFailureException expected) {
                duplicateBlocked = true;
            }
            addLog(step, duplicateBlocked,
                    duplicateBlocked ? "Redis 분산 락 획득 및 중복 점유 차단 확인 성공"
                                     : "Redis 분산 락 중복 점유가 차단되지 않음 (실패)");
        } catch (Exception e) {
            addLog(step, false, "Redis 분산 락 진단 실패: " + safeErrorMessage(e));
        } finally {
            if (diagToken != null) {
                try {
                    lockService.unlock(diagLockKey, diagToken);
                } catch (Exception e) {
                    addLog(step, false, "Redis 진단 락 해제 실패: " + safeErrorMessage(e));
                }
            }
        }

        // 2) StatusRegistry 임시 키 쓰기/읽기/삭제 왕복
        String diagStatusKey = "integration-test:diag:" + UUID.randomUUID();
        String diagVal = "ok-" + System.currentTimeMillis();
        try {
            statusRegistryService.setStatus(diagStatusKey, diagVal);
            String readBack = statusRegistryService.getStatus(diagStatusKey);
            boolean matched = diagVal.equals(readBack);
            addLog(step, matched,
                    matched ? "Redis StatusRegistry 쓰기/읽기 왕복 확인 성공"
                            : "Redis StatusRegistry 읽기 불일치 (기대=" + diagVal + ", 실제=" + readBack + ")");
        } catch (Exception e) {
            addLog(step, false, "Redis StatusRegistry 진단 실패: " + safeErrorMessage(e));
        } finally {
            try {
                stringRedisTemplate.delete("status:" + diagStatusKey);
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }

        // 3) PowerDNS 허용 존 및 OCI domains.json 만료일 캐시 점검
        boolean zoneAllowed = pdnsService.isAllowZone(ctx.zone());
        LocalDate maxExpiry = resolveMaxExpiryOrNull(ctx.zone());
        boolean expiryOk = maxExpiry != null && !maxExpiry.isBefore(LocalDate.now());
        addLog(step, zoneAllowed && expiryOk,
                zoneAllowed && expiryOk
                        ? String.format("PowerDNS 허용 존 및 만료일 캐시 확인 성공 (%s, 최대 만료일=%s)", ctx.zone(), maxExpiry)
                        : String.format("PowerDNS 존/만료일 캐시 이상 (zoneAllowed=%s, maxExpiry=%s)", zoneAllowed, maxExpiry));
    }

    private void runStep11MultiRecordDiff(RunContext ctx, User testUser, List<FullDomain> registeredDomains, StepResult step) {
        if (testUser == null) {
            addLog(step, false, "임시 테스트 사용자가 준비되지 않았습니다.");
            return;
        }
        if (!ensureDomainSlotAvailable(testUser, registeredDomains, step)) {
            return;
        }

        FullDomain multiDomain = FullDomain.of(generateSafeLabel("multi"), ctx.zone());
        try {
            // 1) A + AAAA + TXT 동시 등록
            Map<RecordType, String> initial = new LinkedHashMap<>();
            initial.put(RecordType.A, "203.0.113.10");
            initial.put(RecordType.AAAA, "2001:db8::10");
            initial.put(RecordType.TXT, "multi-init");
            pdnsService.syncRecords(multiDomain, initial, testUser.getId());

            boolean initA = isRecordActiveWithContent(testUser, multiDomain, RecordType.A, "203.0.113.10");
            boolean initAaaa = isRecordActiveWithContent(testUser, multiDomain, RecordType.AAAA, "2001:db8::10");
            boolean initTxt = isRecordActiveWithContent(testUser, multiDomain, RecordType.TXT, "\"multi-init\"");
            addLog(step, initA && initAaaa && initTxt,
                    initA && initAaaa && initTxt
                            ? "멀티 레코드(A + AAAA + TXT) 동시 등록 및 DB 3종 일치 확인 성공"
                            : String.format("멀티 레코드 초기 등록 불일치 (A=%s, AAAA=%s, TXT=%s)", initA, initAaaa, initTxt));

            // 2) 차분 동기화: A 값 수정 + AAAA 유지 + TXT 삭제
            Map<RecordType, String> diff = new LinkedHashMap<>();
            diff.put(RecordType.A, "203.0.113.20");
            diff.put(RecordType.AAAA, "2001:db8::10");
            pdnsService.syncRecords(multiDomain, diff, testUser.getId());

            boolean diffA = isRecordActiveWithContent(testUser, multiDomain, RecordType.A, "203.0.113.20");
            boolean diffAaaa = isRecordActiveWithContent(testUser, multiDomain, RecordType.AAAA, "2001:db8::10");
            boolean diffTxtRemoved = domainRecordService.getRecord(testUser, multiDomain, RecordType.TXT).isEmpty();
            addLog(step, diffA && diffAaaa && diffTxtRemoved,
                    diffA && diffAaaa && diffTxtRemoved
                            ? "멀티 레코드 차분 동기화(A 변경·AAAA 유지·TXT 삭제) 확인 성공"
                            : String.format("차분 동기화 불일치 (A=%s, AAAA=%s, TXT삭제=%s)", diffA, diffAaaa, diffTxtRemoved));
        } catch (Exception e) {
            addLog(step, false, "멀티 레코드 차분 동기화 테스트 중 오류: " + safeErrorMessage(e));
        } finally {
            try {
                pdnsService.deleteSubRecord(testUser, multiDomain);
            } catch (Exception ignored) {
                // 임시 계정 삭제 시 정리
            }
        }
    }

    // --- 공통 헬퍼 ---

    private boolean ensureDomainSlotAvailable(User testUser, List<FullDomain> registeredDomains, StepResult step) {
        if (registeredDomains.size() < testUser.getMaxDomains()) {
            return true;
        }
        FullDomain slotDomain = registeredDomains.remove(0);
        try {
            pdnsService.deleteSubRecord(testUser, slotDomain);
            return true;
        } catch (Exception e) {
            addLog(step, false, "신규 테스트 슬롯 확보용 도메인 삭제 실패 (" + slotDomain + "): " + safeErrorMessage(e));
            return false;
        }
    }

    private boolean verifySingleRecordInDb(
            User user,
            FullDomain domain,
            RecordType expectedType,
            String expectedContent,
            RecordType removedType
    ) {
        boolean activeMatch = isRecordActiveWithContent(user, domain, expectedType, expectedContent);
        boolean oldRemoved = (removedType == null)
                || domainRecordService.getRecord(user, domain, removedType).isEmpty();
        return activeMatch && oldRemoved;
    }

    private boolean isRecordActiveWithContent(User user, FullDomain domain, RecordType type, String expectedContent) {
        Optional<DomainRecord> recordOpt = domainRecordService.getRecord(user, domain, type);
        return recordOpt.isPresent()
                && recordOpt.get().getStatus() == Status.ACTIVE
                && expectedContent.equals(recordOpt.get().getContent());
    }

    private boolean allPendingTargetsReached(User testUser, Status[] statuses, List<FullDomain> domains) {
        for (int i = 0; i < statuses.length; i++) {
            if (statuses[i] == Status.DELETE_PENDING) {
                if (!domainRecordService.getRecordsByDomain(domains.get(i)).isEmpty()) {
                    return false;
                }
            } else {
                DomainRecord rec = domainRecordService.getRecord(testUser, domains.get(i), RecordType.A).orElse(null);
                if (rec == null || rec.getStatus() != Status.ACTIVE) {
                    return false;
                }
            }
        }
        return true;
    }

    private DomainLabel generateSafeLabel(String tag) {
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder sb = new StringBuilder("it-").append(tag).append('-');
            for (int i = 0; i < 5; i++) {
                sb.append(SAFE_LABEL_CHARS.charAt(secureRandom.nextInt(SAFE_LABEL_CHARS.length())));
            }
            DomainLabel candidate = DomainLabel.of(sb.toString());
            if (PDNSRecordValidator.isValidLabel(candidate)) {
                return candidate;
            }
        }
        return DomainLabel.of("it-" + tag + "-99999");
    }

    private List<Integer> validateAndNormalizeSteps(List<Integer> rawSteps) {
        if (rawSteps == null || rawSteps.isEmpty()) {
            throw new IllegalArgumentException("최소 1개 이상의 테스트 시나리오를 선택해야 합니다.");
        }
        TreeSet<Integer> normalized = new TreeSet<>();
        for (Integer step : rawSteps) {
            if (step == null || !STEP_DEFINITION_MAP.containsKey(step)) {
                throw new IllegalArgumentException("유효하지 않은 시나리오 번호입니다: " + step);
            }
            normalized.add(step);
        }
        List<Integer> ordered = new ArrayList<>(normalized);
        // 9번(임시 사용자 완전 삭제)은 testUser를 사용하는 11번 등 후속 스텝 이후 맨 마지막에 실행
        if (ordered.remove(Integer.valueOf(9))) {
            ordered.add(9);
        }
        return ordered;
    }

    private LocalDate validateTargetZone(DomainZone zone) {
        if (!pdnsService.isAllowZone(zone)) {
            throw new IllegalArgumentException("허용되지 않은 테스트 존입니다: " + zone.value());
        }
        LocalDate maxExpiry = resolveMaxExpiryOrNull(zone);
        if (maxExpiry == null || maxExpiry.isBefore(LocalDate.now())) {
            throw new IllegalArgumentException("domains.json 만료일 캐시가 유효하지 않은 존입니다: " + zone.value());
        }
        return maxExpiry;
    }

    private LocalDate resolveMaxExpiryOrNull(DomainZone zone) {
        try {
            return expirationDomainDateService.getDomainExpiryDate(zone);
        } catch (Exception e) {
            return null;
        }
    }

    private String formatStepTitle(StepDefinition def) {
        return String.format("%02d. %s", def.getStepNumber(), def.getName());
    }

    private void addLog(StepResult step, boolean ok, String message) {
        step.getLogs().add(LogEntry.builder().ok(ok).message(message).build());
    }

    private void recalculateSummary(RunResult state, long runStartNanos) {
        int completed = 0;
        int totalChecks = 0;
        int passedChecks = 0;
        int failedChecks = 0;

        for (StepResult sr : state.getStepResults()) {
            if ("PASSED".equals(sr.getStatus()) || "FAILED".equals(sr.getStatus())) {
                completed++;
            }
            for (LogEntry entry : sr.getLogs()) {
                totalChecks++;
                if (entry.isOk()) {
                    passedChecks++;
                } else {
                    failedChecks++;
                }
            }
        }

        int totalSteps = Math.max(1, state.getTotalStepCount());
        state.setCompletedStepCount(completed);
        state.setProgressPercent((int) Math.round((completed * 100.0) / totalSteps));
        state.setTotalChecks(totalChecks);
        state.setPassedChecks(passedChecks);
        state.setFailedChecks(failedChecks);
        state.setElapsedMs((System.nanoTime() - runStartNanos) / 1_000_000L);
    }

    private void saveRunResult(RunResult result) {
        try {
            ValueOperations<String, String> ops = (stringRedisTemplate != null) ? stringRedisTemplate.opsForValue() : null;
            if (ops == null) {
                return;
            }
            String json = objectMapper.writeValueAsString(result);
            ops.set(RUN_STATE_KEY_PREFIX + result.getRunId(), json, RUN_STATE_TTL);
        } catch (Exception e) {
            log.warn("통합 테스트 상태 Redis 저장 실패 (runId={}): {}", result.getRunId(), e.getMessage());
        }
    }

    private RunResult loadRunResult(String runId) {
        try {
            ValueOperations<String, String> ops = (stringRedisTemplate != null) ? stringRedisTemplate.opsForValue() : null;
            if (ops == null) {
                return null;
            }
            String json = ops.get(RUN_STATE_KEY_PREFIX + runId);
            if (json == null || json.isBlank()) {
                return null;
            }
            return objectMapper.readValue(json, RunResult.class);
        } catch (Exception e) {
            log.warn("통합 테스트 상태 Redis 조회 실패 (runId={}): {}", runId, e.getMessage());
            return null;
        }
    }

    private void saveActiveRunId(String runId) {
        try {
            ValueOperations<String, String> ops = (stringRedisTemplate != null) ? stringRedisTemplate.opsForValue() : null;
            if (ops != null) {
                ops.set(ACTIVE_RUN_ID_KEY, runId, RUN_STATE_TTL);
            }
        } catch (Exception e) {
            log.warn("activeRunId Redis 저장 실패: {}", e.getMessage());
        }
    }

    private String findActiveRunningRunId() {
        try {
            ValueOperations<String, String> ops = (stringRedisTemplate != null) ? stringRedisTemplate.opsForValue() : null;
            if (ops == null) {
                return null;
            }
            String activeId = ops.get(ACTIVE_RUN_ID_KEY);
            if (activeId == null || activeId.isBlank()) {
                return null;
            }
            RunResult result = loadRunResult(activeId);
            return (result != null && "RUNNING".equals(result.getStatus())) ? activeId : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void clearActiveRunIdIfMatches(String runId) {
        try {
            ValueOperations<String, String> ops = (stringRedisTemplate != null) ? stringRedisTemplate.opsForValue() : null;
            if (ops == null) {
                return;
            }
            String current = ops.get(ACTIVE_RUN_ID_KEY);
            if (runId.equals(current)) {
                stringRedisTemplate.delete(ACTIVE_RUN_ID_KEY);
            }
        } catch (Exception e) {
            log.debug("activeRunId 정리 생략: {}", e.getMessage());
        }
    }

    private void safeUnlockGlobal(String lockToken) {
        try {
            lockService.unlock(GLOBAL_LOCK_KEY, lockToken);
        } catch (Exception e) {
            log.error("통합 테스트 전역 락 해제 실패: {}", e.getMessage());
        }
    }

    private void sleepQuietly(long millis) {
        if (millis <= 0L) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private String safeErrorMessage(Exception e) {
        return (e.getMessage() != null && !e.getMessage().isBlank())
                ? e.getClass().getSimpleName() + ": " + e.getMessage()
                : e.getClass().getSimpleName();
    }

    private record RunContext(
            String runId,
            DomainZone zone,
            LocalDate maxZoneExpiry,
            List<Integer> selectedSteps,
            Long adminUserId,
            String adminLabel,
            String lockToken
    ) {}
}
