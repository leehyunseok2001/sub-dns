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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.dto.AdminAuditLogDto;
import top.nulldns.subdns.dto.AdminDomainDto;
import top.nulldns.subdns.dto.AdminStatsOverviewDto;
import top.nulldns.subdns.dto.AdminSyncDto;
import top.nulldns.subdns.dto.AdminUserDto;
import top.nulldns.subdns.service.domain.AdminAuditLogService;
import top.nulldns.subdns.service.facade.AdminService;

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
