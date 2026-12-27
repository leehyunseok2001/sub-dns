package top.nulldns.subdns.controller.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.dto.AdminAuditLogDto;
import top.nulldns.subdns.dto.AdminDomainDto;
import top.nulldns.subdns.dto.AdminIntegrationTestDto;
import top.nulldns.subdns.dto.AdminStatsOverviewDto;
import top.nulldns.subdns.dto.AdminSyncDto;
import top.nulldns.subdns.dto.AdminSystemDto;
import top.nulldns.subdns.dto.AdminUserDto;
import top.nulldns.subdns.service.domain.AdminAuditLogService;
import top.nulldns.subdns.service.facade.AdminIntegrationTestService;
import top.nulldns.subdns.service.facade.AdminService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;
import top.nulldns.subdns.service.infra.RedisBrowserAdminService;
import top.nulldns.subdns.service.infra.RedisSessionAdminService;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

@Slf4j
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminRestController {
    private final AdminService adminService;
    private final AdminAuditLogService adminAuditLogService;
    private final MaintenanceModeService maintenanceModeService;
    private final RedisSessionAdminService redisSessionAdminService;
    private final RedisBrowserAdminService redisBrowserAdminService;
    private final AdminIntegrationTestService adminIntegrationTestService;

    /**
     * 잘못된 요청 인자 예외 시 400 응답 반환
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException e) {
        String message = (e.getMessage() != null && !e.getMessage().isBlank())
                ? e.getMessage()
                : "유효하지 않은 요청입니다.";
        return ResponseEntity.badRequest().body(Map.of("message", message));
    }

    /**
     * 날짜 파싱 실패 시 400 응답 반환
     */
    @ExceptionHandler(DateTimeParseException.class)
    public ResponseEntity<Map<String, String>> handleDateTimeParse(DateTimeParseException e) {
        return ResponseEntity.badRequest().body(Map.of("message", "날짜 형식이 올바르지 않습니다 (YYYY-MM-DD)."));
    }

    /**
     * 미존재 리소스 조회/수정 시 404 응답 반환
     */
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> handleNoSuchElement(NoSuchElementException e) {
        String message = (e.getMessage() != null && !e.getMessage().isBlank())
                ? e.getMessage()
                : "요청한 대상을 찾을 수 없습니다.";
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", message));
    }

    /**
     * 상태 충돌(정지 불가·한도 초과·락 경합 등) 시 409 응답 반환
     */
    @ExceptionHandler({IllegalStateException.class, ConcurrencyFailureException.class})
    public ResponseEntity<Map<String, String>> handleConflict(RuntimeException e) {
        String message = (e.getMessage() != null && !e.getMessage().isBlank())
                ? e.getMessage()
                : "현재 상태에서는 요청을 처리할 수 없습니다.";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", message));
    }

    // --- 통계 및 감사 로그 ---

    /**
     * 관리자 대시보드 기본 통계 조회
     */
    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getStats() {
        return ResponseEntity.ok(adminService.getStatistics());
    }

    /**
     * 기간별 서비스 통계 및 존·레코드 분포 조회
     */
    @GetMapping("/stats/overview")
    public ResponseEntity<AdminStatsOverviewDto> getStatsOverview(
            @RequestParam(defaultValue = "daily") String period) {
        return ResponseEntity.ok(adminService.getStatsOverview(period));
    }

    /**
     * 최근 관리자 작업 이력 조회
     */
    @GetMapping("/audit-logs")
    public ResponseEntity<List<AdminAuditLogDto>> getAuditLogs(
            @RequestParam(defaultValue = "20") int limit) {
        return ResponseEntity.ok(adminAuditLogService.getRecentLogs(limit));
    }

    // --- 유저 관리 ---

    /**
     * 조건별 유저 목록 페이징 조회
     */
    @GetMapping("/users")
    public ResponseEntity<Page<AdminUserDto>> getUsers(
            @RequestParam(required = false) String query,
            @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(defaultValue = "ALL") String provider,
            @RequestParam(defaultValue = "ALL") String role,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "createdAt,desc") String sort) {
        return ResponseEntity.ok(adminService.searchUsersPaged(query, status, provider, role, page, size, sort));
    }

    /**
     * 특정 유저의 보유 도메인 목록 조회
     */
    @GetMapping("/users/{userId}/domains")
    public ResponseEntity<List<AdminDomainDto>> getUserDomains(@PathVariable Long userId) {
        return ResponseEntity.ok(adminService.getDomainsByUser(userId));
    }

    /**
     * 유저 정지/해제 처리 및 작업 이력 기록
     * @param banned true면 정지, false면 해제
     */
    @PostMapping("/users/{userId}/ban")
    public ResponseEntity<Void> banUser(
            @PathVariable Long userId,
            @RequestParam boolean banned,
            HttpServletRequest request) {
        adminService.setUserBanned(userId, banned);
        recordAudit(request, banned ? "유저 정지" : "정지 해제", "user:" + userId, banned ? "BANNED" : "ACTIVE");
        return ResponseEntity.ok().build();
    }

    /**
     * 유저 최대 도메인 등록 한도 수정 및 작업 이력 기록
     */
    @PostMapping("/users/{userId}/maxDomains")
    public ResponseEntity<Void> updateMaxDomains(
            @PathVariable Long userId,
            @RequestParam int maxDomains,
            HttpServletRequest request) {
        adminService.updateUserMaxDomains(userId, maxDomains);
        recordAudit(request, "한도 변경", "user:" + userId, "최대 도메인 한도 → " + maxDomains);
        return ResponseEntity.ok().build();
    }

    // --- 도메인 관리 ---

    /**
     * 조건별 도메인 목록 페이징 조회
     */
    @GetMapping("/domains")
    public ResponseEntity<Page<AdminDomainDto>> getDomains(
            @RequestParam(required = false) String query,
            @RequestParam(defaultValue = "ALL") String quick,
            @RequestParam(defaultValue = "ALL") String zone,
            @RequestParam(defaultValue = "ALL") String recordType,
            @RequestParam(required = false) Long ownerId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "8") int size,
            @RequestParam(defaultValue = "expiryDate,asc") String sort) {
        return ResponseEntity.ok(adminService.searchDomainsPaged(
                query, quick, zone, recordType, ownerId, page, size, sort
        ));
    }

    /**
     * 도메인 빠른 상태 탭별 건수 조회
     */
    @GetMapping("/domains/counts")
    public ResponseEntity<Map<String, Long>> getDomainCounts(
            @RequestParam(required = false) Long ownerId) {
        return ResponseEntity.ok(adminService.getDomainCounts(ownerId));
    }

    /**
     * 관리자 단건 레코드 TTL 수정 및 작업 이력 기록
     */
    @PostMapping("/domains/{domainId}/records/{recordId}/ttl")
    public ResponseEntity<Void> updateRecordTtl(
            @PathVariable Long domainId,
            @PathVariable Long recordId,
            @RequestParam int ttl,
            HttpServletRequest request) {
        adminService.updateRecordTtl(domainId, recordId, ttl);
        recordAudit(request, "TTL 수정", "domain:" + domainId + "/record:" + recordId, "TTL → " + ttl + "초");
        return ResponseEntity.ok().build();
    }

    /**
     * 도메인 만료일 수정 및 작업 이력 기록
     * @param expiryDate YYYY-MM-DD 형식
     */
    @PostMapping("/domains/{domainId}/expiry")
    public ResponseEntity<Void> updateExpiry(
            @PathVariable Long domainId,
            @RequestParam String expiryDate,
            HttpServletRequest request) {
        LocalDate parsedDate = LocalDate.parse(expiryDate);
        adminService.updateExpiryDate(domainId, parsedDate);
        recordAudit(request, "만료일 수정", "domain:" + domainId, "만료일 → " + parsedDate);
        return ResponseEntity.ok().build();
    }

    /**
     * 도메인 소유권 이전 및 작업 이력 기록
     */
    @PostMapping("/domains/{domainId}/transfer")
    public ResponseEntity<Void> transferDomain(
            @PathVariable Long domainId,
            @RequestParam Long newUserId,
            HttpServletRequest request) {
        adminService.transferDomainOwnership(domainId, newUserId);
        recordAudit(request, "소유권 이전", "domain:" + domainId, "새 소유자 ID:" + newUserId);
        return ResponseEntity.ok().build();
    }

    /**
     * 관리자 도메인 강제 삭제 및 작업 이력 기록
     */
    @DeleteMapping("/domains/{domainId}")
    public ResponseEntity<Void> deleteDomain(
            @PathVariable Long domainId,
            HttpServletRequest request) {
        adminService.deleteDomainForce(domainId);
        recordAudit(request, "도메인 강제 삭제", "domain:" + domainId, "관리자 강제 삭제");
        return ResponseEntity.ok().build();
    }

    // --- 존 관리 ---

    /**
     * PowerDNS 등록 존 목록 조회
     */
    @GetMapping("/zones")
    public ResponseEntity<Set<top.nulldns.subdns.dto.PDNSDto.ZoneName>> getZones() {
        return ResponseEntity.ok(adminService.getZones());
    }

    /**
     * PowerDNS 신규 존 추가 및 작업 이력 기록
     */
    @PostMapping("/zones")
    public ResponseEntity<Void> addZone(@RequestParam String zone, HttpServletRequest request) {
        DomainZone domainZone = DomainZone.of(zone);
        adminService.addZone(domainZone);
        recordAudit(request, "존 추가", domainZone.value(), "PowerDNS 존 생성");
        return ResponseEntity.ok().build();
    }

    /**
     * 존 및 소속 도메인 일괄 삭제 및 작업 이력 기록
     * @param code 삭제 확인 코드 (DELETE만 허용)
     */
    @PostMapping("/deleteZone/{zone}/{code}")
    public ResponseEntity<Void> deleteZone(
            @PathVariable String zone,
            @PathVariable String code,
            HttpServletRequest request) {
        if (!"DELETE".equals(code)) return ResponseEntity.badRequest().build();

        DomainZone domainZone = DomainZone.of(zone);

        try {
            if (adminService.deleteEndsWithZone(domainZone)) {
                recordAudit(request, "존 삭제", domainZone.value(), "존 및 소속 도메인 삭제");
                return ResponseEntity.ok().build();
            }
        } catch (Exception e) {
            log.error("{} ZONE 삭제 도중 에러 발생: {}", domainZone, e.toString());
        }

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }

    // --- PowerDNS <-> 운영 DB 정합성 점검·동기화 ---

    /**
     * PowerDNS와 운영 DB 간 레코드 정합성 점검
     */
    @GetMapping("/sync/check")
    public ResponseEntity<AdminSyncDto.SyncReport> checkSyncConsistency() {
        return ResponseEntity.ok(adminService.checkSyncConsistency());
    }

    /**
     * PowerDNS에만 있는 레코드를 운영 DB에 귀속 등록
     */
    @PostMapping("/sync/import-db")
    public ResponseEntity<AdminSyncDto.SyncActionResult> importPdnsToDb(
            @RequestBody AdminSyncDto.SyncActionRequest request,
            HttpServletRequest httpRequest) {
        Long adminUserId = extractAdminUserId(httpRequest);
        AdminSyncDto.SyncActionResult result = adminService.importPdnsRecordsToDb(adminUserId, request.getItems());
        recordAudit(httpRequest, "정합성 DB 귀속", summarizeSyncItems(request.getItems()),
                "성공 " + result.getSucceeded() + "/" + result.getTotal());
        return ResponseEntity.ok(result);
    }

    /**
     * DB에만 있는 레코드를 PowerDNS에 재등록
     * @param claimByAdmin true면 소유자를 현재 관리자로 귀속
     */
    @PostMapping("/sync/recreate-pdns")
    public ResponseEntity<AdminSyncDto.SyncActionResult> recreateDbInPdns(
            @RequestBody AdminSyncDto.SyncActionRequest request,
            @RequestParam(defaultValue = "false") boolean claimByAdmin,
            HttpServletRequest httpRequest) {
        Long adminUserId = extractAdminUserId(httpRequest);
        AdminSyncDto.SyncActionResult result = adminService.recreateDbRecordsInPdns(adminUserId, claimByAdmin, request.getItems());
        recordAudit(httpRequest,
                claimByAdmin ? "정합성 관리자 귀속 재등록" : "정합성 PDNS 재등록",
                summarizeSyncItems(request.getItems()),
                "성공 " + result.getSucceeded() + "/" + result.getTotal());
        return ResponseEntity.ok(result);
    }

    /**
     * PowerDNS에만 남은 고아 레코드 삭제
     */
    @PostMapping("/sync/delete-pdns")
    public ResponseEntity<AdminSyncDto.SyncActionResult> deletePdnsOnly(
            @RequestBody AdminSyncDto.SyncActionRequest request,
            HttpServletRequest httpRequest) {
        AdminSyncDto.SyncActionResult result = adminService.deletePdnsOnlyRecords(request.getItems());
        recordAudit(httpRequest, "정합성 PDNS 삭제", summarizeSyncItems(request.getItems()),
                "성공 " + result.getSucceeded() + "/" + result.getTotal());
        return ResponseEntity.ok(result);
    }

    /**
     * 운영 DB에만 남은 고아 레코드 삭제
     */
    @PostMapping("/sync/delete-db")
    public ResponseEntity<AdminSyncDto.SyncActionResult> deleteDbOnly(
            @RequestBody AdminSyncDto.SyncActionRequest request,
            HttpServletRequest httpRequest) {
        AdminSyncDto.SyncActionResult result = adminService.deleteDbOnlyRecords(request.getItems());
        recordAudit(httpRequest, "정합성 DB 삭제", summarizeSyncItems(request.getItems()),
                "성공 " + result.getSucceeded() + "/" + result.getTotal());
        return ResponseEntity.ok(result);
    }

    // --- 시스템 점검 및 Redis 세션 관리 ---

    /**
     * 서비스 점검 모드 상태 조회
     */
    @GetMapping("/system/maintenance")
    public ResponseEntity<AdminSystemDto.MaintenanceResponse> getMaintenanceStatus() {
        MaintenanceModeService.MaintenanceState state = maintenanceModeService.getState();
        return ResponseEntity.ok(AdminSystemDto.MaintenanceResponse.builder()
                .enabled(state.enabled())
                .message(state.message())
                .expectedEnd(state.expectedEnd())
                .build());
    }

    /**
     * 서비스 점검 모드 변경 및 선택적 타 세션 일괄 초기화
     */
    @PostMapping("/system/maintenance")
    public ResponseEntity<AdminSystemDto.MaintenanceUpdateResponse> updateMaintenanceStatus(
            @RequestBody AdminSystemDto.MaintenanceUpdateRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        MaintenanceModeService.MaintenanceState state = maintenanceModeService.updateMaintenance(
                request.isEnabled(), request.getMessage(), request.getExpectedEnd()
        );
        long clearedSessions = 0L;
        if (request.isEnabled() && request.isClearOtherSessions()) {
            HttpSession session = httpRequest.getSession(false);
            String currentSessionId = (session != null) ? session.getId() : null;
            clearedSessions = redisSessionAdminService.clearSessions(true, currentSessionId).getDeletedSessions();
        }
        String detail = state.enabled()
                ? "점검 ON" + (clearedSessions > 0 ? " (타 세션 " + clearedSessions + "건 초기화)" : "")
                : "점검 OFF";
        recordAudit(httpRequest,
                state.enabled() ? "점검 모드 활성화" : "점검 모드 해제",
                MaintenanceModeService.REDIS_KEY,
                detail);
        return ResponseEntity.ok(AdminSystemDto.MaintenanceUpdateResponse.builder()
                .enabled(state.enabled())
                .message(state.message())
                .expectedEnd(state.expectedEnd())
                .clearedSessions(clearedSessions)
                .build());
    }

    /**
     * 현재 활성 Redis 세션 수 조회
     */
    @GetMapping("/system/sessions/count")
    public ResponseEntity<AdminSystemDto.SessionCountResponse> getActiveSessionCount(HttpServletRequest httpRequest) {
        long activeSessions = redisSessionAdminService.countActiveSessions();
        boolean currentSessionIncluded = httpRequest.getSession(false) != null;
        return ResponseEntity.ok(AdminSystemDto.SessionCountResponse.builder()
                .activeSessions(activeSessions)
                .currentSessionIncluded(currentSessionIncluded)
                .build());
    }

    /**
     * Redis 세션 일괄 초기화 (확인 코드 CLEAR 필수)
     */
    @PostMapping("/system/sessions/clear")
    public ResponseEntity<AdminSystemDto.SessionClearResult> clearSessions(
            @RequestBody AdminSystemDto.SessionClearRequest request,
            HttpServletRequest httpRequest) {
        if (request == null || !"CLEAR".equals(request.getConfirmCode())) {
            throw new IllegalArgumentException("확인 문구(CLEAR)를 정확히 입력해야 합니다.");
        }
        HttpSession session = httpRequest.getSession(false);
        String currentSessionId = (session != null) ? session.getId() : null;
        AdminSystemDto.SessionClearResult result =
                redisSessionAdminService.clearSessions(request.isExcludeCurrent(), currentSessionId);
        recordAudit(httpRequest,
                "세션 초기화",
                request.isExcludeCurrent() ? "spring:session:sessions:* (본인 제외)" : "spring:session:* (전체)",
                "세션 " + result.getDeletedSessions() + "건 / 키 " + result.getDeletedKeys() + "건 삭제");
        return ResponseEntity.ok(result);
    }

    // --- Redis 브라우저 조회 및 관리 ---

    /**
     * Redis 서버 요약(DBSIZE, 메모리, 영속성 정책) 조회
     */
    @GetMapping("/redis/summary")
    public ResponseEntity<AdminSystemDto.RedisSummaryResponse> getRedisSummary() {
        return ResponseEntity.ok(redisBrowserAdminService.getSummary());
    }

    /**
     * Redis 키 Stateless SCAN 커서 페이징 조회
     */
    @GetMapping("/redis/keys")
    public ResponseEntity<AdminSystemDto.RedisScanResponse> scanRedisKeys(
            @RequestParam(defaultValue = "*") String pattern,
            @RequestParam(defaultValue = "0") String cursor,
            @RequestParam(defaultValue = "50") int count) {
        return ResponseEntity.ok(redisBrowserAdminService.scanKeys(pattern, cursor, count));
    }

    /**
     * Redis 단건 키 상세 조회 (키 특수문자 보호를 위해 RequestParam 사용)
     */
    @GetMapping("/redis/key")
    public ResponseEntity<AdminSystemDto.RedisKeyDetailResponse> getRedisKeyDetail(@RequestParam String key) {
        return ResponseEntity.ok(redisBrowserAdminService.getKeyDetail(key));
    }

    /**
     * Redis 신규 키 생성
     */
    @PostMapping("/redis/key")
    public ResponseEntity<AdminSystemDto.CreateKeyResponse> createRedisKey(
            @RequestBody AdminSystemDto.CreateKeyRequest request,
            HttpServletRequest httpRequest) {
        AdminSystemDto.CreateKeyResponse result = redisBrowserAdminService.createKey(request);
        recordAudit(httpRequest, "Redis 키 생성", result.getKey(), "타입: " + result.getType());
        return ResponseEntity.ok(result);
    }

    /**
     * Redis 키 삭제 (UNLINK)
     */
    @PostMapping("/redis/key/delete")
    public ResponseEntity<AdminSystemDto.DeleteKeyResponse> deleteRedisKey(
            @RequestBody AdminSystemDto.KeyOnlyRequest request,
            HttpServletRequest httpRequest) {
        String key = (request != null) ? request.getKey() : null;
        AdminSystemDto.DeleteKeyResponse result = redisBrowserAdminService.deleteKey(key);
        recordAudit(httpRequest, "Redis 키 삭제", key, result.isDeleted() ? "UNLINK 완료" : "대상 없음");
        return ResponseEntity.ok(result);
    }

    /**
     * Redis STRING 값 수정 (KEEPTTL)
     */
    @PutMapping("/redis/key/string")
    public ResponseEntity<Void> updateRedisString(
            @RequestBody AdminSystemDto.UpdateStringRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        redisBrowserAdminService.updateString(request.getKey(), request.getValue());
        recordAudit(httpRequest, "Redis STRING 수정", request.getKey(), "SET KEEPTTL");
        return ResponseEntity.ok().build();
    }

    /**
     * Redis HASH 필드 추가/수정 (HSET)
     */
    @PostMapping("/redis/key/hash")
    public ResponseEntity<Void> putRedisHashField(
            @RequestBody AdminSystemDto.HashPutRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        redisBrowserAdminService.putHashField(request.getKey(), request.getField(), request.getValue());
        recordAudit(httpRequest, "Redis HASH 수정", request.getKey(), "HSET " + request.getField());
        return ResponseEntity.ok().build();
    }

    /**
     * Redis HASH 필드 삭제 (HDEL)
     */
    @PostMapping("/redis/key/hash/delete")
    public ResponseEntity<AdminSystemDto.KeyDeletedResponse> deleteRedisHashField(
            @RequestBody AdminSystemDto.HashDeleteRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        AdminSystemDto.KeyDeletedResponse result =
                redisBrowserAdminService.deleteHashField(request.getKey(), request.getField());
        recordAudit(httpRequest, "Redis HASH 필드 삭제", request.getKey(),
                "HDEL " + request.getField() + (result.isKeyDeleted() ? " (키 자동 삭제)" : ""));
        return ResponseEntity.ok(result);
    }

    /**
     * Redis SET 멤버 추가 (SADD)
     */
    @PostMapping("/redis/key/set")
    public ResponseEntity<Void> addRedisSetMember(
            @RequestBody AdminSystemDto.SetMemberRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        redisBrowserAdminService.addSetMember(request.getKey(), request.getMember());
        recordAudit(httpRequest, "Redis SET 추가", request.getKey(), "SADD");
        return ResponseEntity.ok().build();
    }

    /**
     * Redis SET 멤버 삭제 (SREM)
     */
    @PostMapping("/redis/key/set/delete")
    public ResponseEntity<AdminSystemDto.KeyDeletedResponse> removeRedisSetMember(
            @RequestBody AdminSystemDto.SetMemberRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        AdminSystemDto.KeyDeletedResponse result =
                redisBrowserAdminService.removeSetMember(request.getKey(), request.getMember());
        recordAudit(httpRequest, "Redis SET 삭제", request.getKey(),
                "SREM" + (result.isKeyDeleted() ? " (키 자동 삭제)" : ""));
        return ResponseEntity.ok(result);
    }

    /**
     * Redis LIST 항목 추가 (LPUSH/RPUSH)
     */
    @PostMapping("/redis/key/list/push")
    public ResponseEntity<Void> pushRedisListItem(
            @RequestBody AdminSystemDto.ListPushRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        redisBrowserAdminService.pushListItem(request.getKey(), request.getValue(), request.getDirection());
        recordAudit(httpRequest, "Redis LIST 추가", request.getKey(), "PUSH (" + request.getDirection() + ")");
        return ResponseEntity.ok().build();
    }

    /**
     * Redis LIST 항목 꺼내기 (LPOP/RPOP)
     */
    @PostMapping("/redis/key/list/pop")
    public ResponseEntity<AdminSystemDto.ListPopResponse> popRedisListItem(
            @RequestBody AdminSystemDto.ListPopRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        AdminSystemDto.ListPopResponse result =
                redisBrowserAdminService.popListItem(request.getKey(), request.getDirection());
        recordAudit(httpRequest, "Redis LIST POP", request.getKey(),
                "POP (" + request.getDirection() + ")" + (result.isKeyDeleted() ? " (키 자동 삭제)" : ""));
        return ResponseEntity.ok(result);
    }

    /**
     * Redis LIST 인덱스 값 수정 (LSET)
     */
    @PutMapping("/redis/key/list/set")
    public ResponseEntity<Void> setRedisListItem(
            @RequestBody AdminSystemDto.ListSetRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        redisBrowserAdminService.setListItem(request.getKey(), request.getIndex(), request.getValue());
        recordAudit(httpRequest, "Redis LIST 수정", request.getKey(), "LSET index=" + request.getIndex());
        return ResponseEntity.ok().build();
    }

    /**
     * Redis LIST 값 삭제 (LREM count=1)
     */
    @PostMapping("/redis/key/list/remove")
    public ResponseEntity<AdminSystemDto.ListRemoveResponse> removeRedisListItem(
            @RequestBody AdminSystemDto.ListRemoveRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        AdminSystemDto.ListRemoveResponse result =
                redisBrowserAdminService.removeListItem(request.getKey(), request.getValue());
        recordAudit(httpRequest, "Redis LIST 삭제", request.getKey(),
                "LREM " + result.getRemovedCount() + "건" + (result.isKeyDeleted() ? " (키 자동 삭제)" : ""));
        return ResponseEntity.ok(result);
    }

    /**
     * Redis ZSET 멤버 추가/점수 수정 (ZADD)
     */
    @PostMapping("/redis/key/zset")
    public ResponseEntity<Void> putRedisZsetMember(
            @RequestBody AdminSystemDto.ZSetPutRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        redisBrowserAdminService.putZsetMember(request.getKey(), request.getMember(), request.getScore());
        recordAudit(httpRequest, "Redis ZSET 수정", request.getKey(),
                "ZADD " + request.getMember() + " (" + request.getScore() + ")");
        return ResponseEntity.ok().build();
    }

    /**
     * Redis ZSET 멤버 삭제 (ZREM)
     */
    @PostMapping("/redis/key/zset/delete")
    public ResponseEntity<AdminSystemDto.KeyDeletedResponse> removeRedisZsetMember(
            @RequestBody AdminSystemDto.ZSetDeleteRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        AdminSystemDto.KeyDeletedResponse result =
                redisBrowserAdminService.removeZsetMember(request.getKey(), request.getMember());
        recordAudit(httpRequest, "Redis ZSET 삭제", request.getKey(),
                "ZREM " + request.getMember() + (result.isKeyDeleted() ? " (키 자동 삭제)" : ""));
        return ResponseEntity.ok(result);
    }

    /**
     * Redis 키 TTL 변경 (EXPIRE / PERSIST)
     */
    @PutMapping("/redis/key/ttl")
    public ResponseEntity<Void> updateRedisKeyTtl(
            @RequestBody AdminSystemDto.UpdateTtlRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        redisBrowserAdminService.updateTtl(request.getKey(), request.getTtl());
        recordAudit(httpRequest, "Redis TTL 변경", request.getKey(),
                request.getTtl() == -1L ? "PERSIST (영구)" : "EXPIRE " + request.getTtl() + "초");
        return ResponseEntity.ok().build();
    }

    /**
     * Redis 키 이름 변경 (RENAMENX)
     */
    @PutMapping("/redis/key/rename")
    public ResponseEntity<AdminSystemDto.RenameKeyResponse> renameRedisKey(
            @RequestBody AdminSystemDto.RenameKeyRequest request,
            HttpServletRequest httpRequest) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        AdminSystemDto.RenameKeyResponse result =
                redisBrowserAdminService.renameKey(request.getKey(), request.getNewKey());
        recordAudit(httpRequest, "Redis 키 이름 변경", request.getKey(), "→ " + result.getKey());
        return ResponseEntity.ok(result);
    }

    // --- 관리자 운영 통합 테스트 ---

    /**
     * 통합 테스트 메타 정보(존 목록, 11개 시나리오, 잔류 고아 계정 수, 실행 중 runId) 조회
     */
    @GetMapping("/integration-tests/meta")
    public ResponseEntity<AdminIntegrationTestDto.MetaResponse> getIntegrationTestMeta() {
        return ResponseEntity.ok(adminIntegrationTestService.getMeta());
    }

    /**
     * 선택한 존·시나리오로 비동기 운영 통합 테스트 시작 (202 Accepted)
     */
    @PostMapping("/integration-tests/runs")
    public ResponseEntity<AdminIntegrationTestDto.RunResult> startIntegrationTestRun(
            @RequestBody AdminIntegrationTestDto.RunRequest request,
            HttpServletRequest httpRequest) {
        Long adminUserId = extractAdminUserId(httpRequest);
        String adminLabel = extractAdminLabel(httpRequest, adminUserId);
        AdminIntegrationTestDto.RunResult result =
                adminIntegrationTestService.startRun(request, adminUserId, adminLabel);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result);
    }

    /**
     * 실행 중 또는 최근 완료된 통합 테스트 상태·단계·로그 조회
     */
    @GetMapping("/integration-tests/runs/{runId}")
    public ResponseEntity<AdminIntegrationTestDto.RunResult> getIntegrationTestRun(@PathVariable String runId) {
        return ResponseEntity.ok(adminIntegrationTestService.getRunStatus(runId));
    }

    /**
     * 잔류 test_provider 임시 계정 및 소속 도메인/레코드 일괄 정리 및 작업 이력 기록
     */
    @PostMapping("/integration-tests/cleanup-orphans")
    public ResponseEntity<AdminIntegrationTestDto.OrphanCleanupResponse> cleanupIntegrationTestOrphans(
            HttpServletRequest httpRequest) {
        AdminIntegrationTestDto.OrphanCleanupResponse result =
                adminIntegrationTestService.cleanupOrphanTestUsers();
        recordAudit(httpRequest,
                "통합 테스트 잔류 정리",
                AdminIntegrationTestService.TEST_PROVIDER,
                "대상 " + result.getFoundUsers() + "건 중 " + result.getDeletedUsers() + "건 삭제");
        return ResponseEntity.ok(result);
    }

    // 현재 세션 관리자 정보 추출해서 작업 이력 기록
    private void recordAudit(HttpServletRequest request, String actionType, String target, String detail) {
        if (adminAuditLogService == null) {
            return;
        }
        Long adminUserId = extractAdminUserId(request);
        String adminLabel = extractAdminLabel(request, adminUserId);
        adminAuditLogService.record(adminUserId, adminLabel, actionType, target, detail);
    }

    // 세션에서 관리자 내부 ID 추출 (세션 없으면 null)
    private Long extractAdminUserId(HttpServletRequest request) {
        HttpSession session = (request != null) ? request.getSession(false) : null;
        if (session == null) {
            return null;
        }
        Object raw = session.getAttribute("userId");
        return (raw instanceof Long idVal) ? idVal : null;
    }

    // 세션에서 관리자 표시명 조합 (없으면 admin 기본값)
    private String extractAdminLabel(HttpServletRequest request, Long adminUserId) {
        HttpSession session = (request != null) ? request.getSession(false) : null;
        String sessionId = (session != null && session.getAttribute("id") instanceof String s && !s.isBlank())
                ? s
                : null;
        if (sessionId != null) {
            return adminUserId != null ? sessionId + " (ID:" + adminUserId + ")" : sessionId;
        }
        return adminUserId != null ? "admin (ID:" + adminUserId + ")" : "admin";
    }

    // 감사 로그용 정합성 대상 요약 문자열 생성 ("첫 항목 외 N건")
    private String summarizeSyncItems(List<AdminSyncDto.SyncActionItem> items) {
        if (items == null || items.isEmpty()) {
            return "-";
        }
        AdminSyncDto.SyncActionItem first = items.get(0);
        String firstDesc = (first != null && first.getFullDomain() != null)
                ? first.getFullDomain() + (first.getRecordType() != null ? " (" + first.getRecordType() + ")" : "")
                : "-";
        return items.size() == 1 ? firstDesc : firstDesc + " 외 " + (items.size() - 1) + "건";
    }
}
