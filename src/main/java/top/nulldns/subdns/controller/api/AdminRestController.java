package top.nulldns.subdns.controller.api;

import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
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
import top.nulldns.subdns.dto.AdminDomainDto;
import top.nulldns.subdns.dto.AdminSyncDto;
import top.nulldns.subdns.dto.AdminUserDto;
import top.nulldns.subdns.service.facade.AdminService;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;

@Slf4j
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminRestController {
    private final AdminService adminService;

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException e) {
        String message = (e.getMessage() != null && !e.getMessage().isBlank())
                ? e.getMessage()
                : "유효하지 않은 요청입니다.";
        return ResponseEntity.badRequest().body(Map.of("message", message));
    }

    // 날짜 파싱 실패 시 400 응답 반환
    @ExceptionHandler(DateTimeParseException.class)
    public ResponseEntity<Map<String, String>> handleDateTimeParse(DateTimeParseException e) {
        return ResponseEntity.badRequest().body(Map.of("message", "날짜 형식이 올바르지 않습니다 (YYYY-MM-DD)."));
    }

    // 미존재 리소스 조회/수정 시 404 응답 반환
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> handleNoSuchElement(NoSuchElementException e) {
        String message = (e.getMessage() != null && !e.getMessage().isBlank())
                ? e.getMessage()
                : "요청한 대상을 찾을 수 없습니다.";
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", message));
    }

    // 상태 충돌(정지 불가·한도 초과·락 경합 등) 시 409 응답 반환
    @ExceptionHandler({IllegalStateException.class, ConcurrencyFailureException.class})
    public ResponseEntity<Map<String, String>> handleConflict(RuntimeException e) {
        String message = (e.getMessage() != null && !e.getMessage().isBlank())
                ? e.getMessage()
                : "현재 상태에서는 요청을 처리할 수 없습니다.";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", message));
    }

    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getStats() {
        return ResponseEntity.ok(adminService.getStatistics());
    }

    // --- 유저 관리 ---
    @GetMapping("/users")
    public ResponseEntity<List<AdminUserDto>> getUsers(@RequestParam(required = false) String query) {
        return ResponseEntity.ok(adminService.searchUsers(query));
    }

    @GetMapping("/users/{userId}/domains")
    public ResponseEntity<List<AdminDomainDto>> getUserDomains(@PathVariable Long userId) {
        return ResponseEntity.ok(adminService.getDomainsByUser(userId));
    }

    @PostMapping("/users/{userId}/ban")
    public ResponseEntity<Void> banUser(@PathVariable Long userId, @RequestParam boolean banned) {
        adminService.setUserBanned(userId, banned);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/users/{userId}/maxDomains")
    public ResponseEntity<Void> updateMaxDomains(@PathVariable Long userId, @RequestParam int maxDomains) {
        adminService.updateUserMaxDomains(userId, maxDomains);
        return ResponseEntity.ok().build();
    }

    // --- 도메인 관리 ---
    @GetMapping("/domains")
    public ResponseEntity<Page<AdminDomainDto>> getDomains(
            @RequestParam(required = false) String query,
            @PageableDefault(size = 10, sort = "expiryDate", direction = Sort.Direction.ASC) Pageable pageable) {
        return ResponseEntity.ok(adminService.searchDomainsPaged(query, pageable));
    }

    @PostMapping("/domains/{domainId}/expiry")
    public ResponseEntity<Void> updateExpiry(@PathVariable Long domainId, @RequestParam String expiryDate) {
        adminService.updateExpiryDate(domainId, LocalDate.parse(expiryDate));
        return ResponseEntity.ok().build();
    }

    @PostMapping("/domains/{domainId}/transfer")
    public ResponseEntity<Void> transferDomain(@PathVariable Long domainId, @RequestParam Long newUserId) {
        adminService.transferDomainOwnership(domainId, newUserId);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/domains/{domainId}")
    public ResponseEntity<Void> deleteDomain(@PathVariable Long domainId) {
        adminService.deleteDomainForce(domainId);
        return ResponseEntity.ok().build();
    }

    // --- 존 관리 ---
    @GetMapping("/zones")
    public ResponseEntity<Set<top.nulldns.subdns.dto.PDNSDto.ZoneName>> getZones() {
        return ResponseEntity.ok(adminService.getZones());
    }

    @PostMapping("/zones")
    public ResponseEntity<Void> addZone(@RequestParam String zone) {
        adminService.addZone(DomainZone.of(zone));
        return ResponseEntity.ok().build();
    }

    @PostMapping("/deleteZone/{zone}/{code}")
    public ResponseEntity<Void> deleteZone(@PathVariable String zone, @PathVariable String code) {
        // 간단한 검증 (실제론 code 검증 로직 추가 필요)
        // admin 으로 보내는 mail

        if (!"DELETE".equals(code)) return ResponseEntity.badRequest().build();

        DomainZone domainZone = DomainZone.of(zone);

        try {
            if (adminService.deleteEndsWithZone(domainZone)) {
                return ResponseEntity.ok().build();
            }
        } catch (Exception e) {
            log.error("{} ZONE 삭제 도중 에러 발생: {}", domainZone, e.toString());
        }

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }

    // --- PowerDNS <-> 운영 DB 정합성 점검·동기화 ---
    @GetMapping("/sync/check")
    public ResponseEntity<AdminSyncDto.SyncReport> checkSyncConsistency() {
        return ResponseEntity.ok(adminService.checkSyncConsistency());
    }

    @PostMapping("/sync/import-db")
    public ResponseEntity<AdminSyncDto.SyncActionResult> importPdnsToDb(
            @RequestBody AdminSyncDto.SyncActionRequest request, HttpSession session) {
        Long adminUserId = (Long) session.getAttribute("userId");
        return ResponseEntity.ok(adminService.importPdnsRecordsToDb(adminUserId, request.getItems()));
    }

    @PostMapping("/sync/recreate-pdns")
    public ResponseEntity<AdminSyncDto.SyncActionResult> recreateDbInPdns(
            @RequestBody AdminSyncDto.SyncActionRequest request,
            @RequestParam(defaultValue = "false") boolean claimByAdmin,
            HttpSession session) {
        Long adminUserId = (Long) session.getAttribute("userId");
        return ResponseEntity.ok(adminService.recreateDbRecordsInPdns(adminUserId, claimByAdmin, request.getItems()));
    }

    @PostMapping("/sync/delete-pdns")
    public ResponseEntity<AdminSyncDto.SyncActionResult> deletePdnsOnly(
            @RequestBody AdminSyncDto.SyncActionRequest request) {
        return ResponseEntity.ok(adminService.deletePdnsOnlyRecords(request.getItems()));
    }

    @PostMapping("/sync/delete-db")
    public ResponseEntity<AdminSyncDto.SyncActionResult> deleteDbOnly(
            @RequestBody AdminSyncDto.SyncActionRequest request) {
        return ResponseEntity.ok(adminService.deleteDbOnlyRecords(request.getItems()));
    }
}

/*
필요 기능

- 도메인 검색 (사용자 번호, 도메인 등으로) 및 제거 수정
- 존 제거
- 존 등록
- PENDING 상태 도메인들 확인 및 일부 또는 전체 즉시 처리
- 삭제 예정 도메인들 확인 및 일부 또는 전체 즉시 처리
- 계정 정지
- 계정 복구
- 특정 도메인 제거
- 특정 사용자가 보유한 도메인 전체 제거

 */
