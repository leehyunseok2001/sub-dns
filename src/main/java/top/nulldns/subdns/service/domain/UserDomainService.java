package top.nulldns.subdns.service.domain;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.UserDomainRepository;
import top.nulldns.subdns.service.facade.ExpirationDomainDateService;
import top.nulldns.subdns.service.infra.LockService;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserDomainService {

    private final UserDomainRepository userDomainRepository;
    private final ExpirationDomainDateService expirationDomainDateService;
    private final LockService lockService;

    /**
     * 도메인 만료일 갱신 (도메인 락 획득 후 활성 사용자·소유자·갱신 가능 기간 검증)
     */
    public void renewDate(User user, FullDomain fullDomain) {
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "활성 상태의 사용자만 도메인을 갱신할 수 있습니다.");
        }

        // 같은 도메인 동시 수정 막으려고 도메인 단위 락 잡음
        String lockKey = LockService.domainLockKey(fullDomain);
        String lockToken = lockService.lock(lockKey);
        try {
            // 소유자·도메인 상태·갱신 가능 여부 확인
            UserDomain userDomain = userDomainRepository.findByUserAndLabelAndZone(user, fullDomain.labelValue(), fullDomain.zoneValue())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "도메인 소유자가 아닙니다."));

            if (userDomain.getStatus() != Status.ACTIVE) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "활성 상태의 도메인만 갱신할 수 있습니다.");
            }

            if (!userDomain.isRenewable()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "도메인을 갱신할 수 없습니다. 갱신 가능 날짜가 아직 도래하지 않았습니다.");
            }

            // 존 기준 최대 만료일로 갱신 후 저장
            LocalDate maximumExpiryDate = expirationDomainDateService.getDomainExpiryDate(fullDomain.zone());
            userDomain.renewDate(maximumExpiryDate);
            userDomainRepository.save(userDomain);
        } finally {
            try {
                lockService.unlock(lockKey, lockToken);
            } catch (Exception e) {
                log.error("도메인 갱신 락 해제 실패 ({}): {}", fullDomain, e.toString());
            }
        }
    }

    public UserDomain createUserDomain(User user, FullDomain fullDomain, LocalDate expiryDate, Status status) {
        UserDomain userDomain = UserDomain.builder()
                .user(user)
                .label(fullDomain.labelValue())
                .zone(fullDomain.zoneValue())
                .expiryDate(expiryDate)
                .status(status)
                .build();
        return userDomainRepository.save(userDomain);
    }

    public Optional<UserDomain> getUserDomain(User user, FullDomain fullDomain) {
        return userDomainRepository.findByUserAndLabelAndZone(user, fullDomain.labelValue(), fullDomain.zoneValue());
    }

    public Optional<UserDomain> getUserDomain(FullDomain fullDomain) {
        return userDomainRepository.findByLabelAndZone(fullDomain.labelValue(), fullDomain.zoneValue());
    }

    /**
     * 도메인 ID 단건 조회
     * @return UserDomain 없으면 null
     */
    public UserDomain getUserDomainById(Long id) {
        return userDomainRepository.findById(id).orElse(null);
    }

    public List<UserDomain> getUserDomains(Long userId) {
        return userDomainRepository.findByUserId(userId);
    }

    public int getOwnedDomainCount(Long userId) {
        return userDomainRepository.countByUserId(userId);
    }

    /**
     * 여러 유저의 보유 도메인 수를 한 번에 배치 집계 (N+1 방지)
     * @return {@code Map<Long, Long>} userId별 보유 도메인 수 (입력 비면 빈 맵)
     */
    public Map<Long, Long> getOwnedDomainCountsByUserIds(List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : userDomainRepository.countDomainsByUserIds(userIds)) {
            if (row != null && row.length >= 2 && row[0] != null && row[1] != null) {
                counts.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
            }
        }
        return counts;
    }

    public boolean isOwnerOfDomain(User user, FullDomain fullDomain) {
        return userDomainRepository.existsByLabelAndZoneAndUser(fullDomain.labelValue(), fullDomain.zoneValue(), user);
    }

    /**
     * 신규 서브도메인 등록 가능 여부 확인
     * @return boolean 미등록 도메인이면 true
     */
    public boolean canAddSubDomain(FullDomain fullDomain) {
        return !userDomainRepository.existsByLabelAndZone(fullDomain.labelValue(), fullDomain.zoneValue());
    }

    public List<UserDomain> getDomainsByStatus(Status status) {
        return userDomainRepository.findByStatus(status);
    }

    public List<UserDomain> getDomainsByZone(DomainZone zone) {
        return userDomainRepository.findByZone(zone.value());
    }

    /**
     * 기준일 이전 만료 도메인 커서 페이징 조회 (id 오름차순)
     * @param date   만료 기준일 (이 날짜 이전 만료분 조회)
     * @param lastId 이전 배치의 마지막 도메인 ID (첫 조회는 0)
     * @param limit  한 번에 가져올 최대 건수
     */
    public List<UserDomain> getExpiredDomains(LocalDate date, long lastId, int limit) {
        return userDomainRepository.findByExpiryDateBeforeAndIdGreaterThanOrderByIdAsc(
                date, lastId, PageRequest.of(0, limit)
        );
    }

    /**
     * 전체 도메인 문자열 부분 일치 페이징 검색 (검색어 비면 전체 조회)
     */
    public Page<UserDomain> searchDomainsPaged(String query, Pageable pageable) {
        if (query == null || query.isBlank()) {
            return userDomainRepository.findAll(pageable);
        }
        return userDomainRepository.searchByFullDomain(escapeLikeQuery(query.trim()), pageable);
    }

    /**
     * 관리자용 도메인 복합 필터·정렬·페이징 조회
     * @param quick      ALL, ACTIVE, SOON30, PENDING, EXPIRED 중 하나
     * @param zone       ALL 또는 존 이름
     * @param recordType ALL 또는 레코드 타입 (A, AAAA, CNAME, TXT 등)
     * @param size       페이지 크기 (1~100 범위로 보정)
     * @param sort       필드,방향 형식 (expiryDate, createdAt, fullDomain, label / 기본 expiryDate,asc)
     */
    public Page<UserDomain> searchDomainsAdmin(
            String query,
            String quick,
            String zone,
            String recordType,
            Long ownerId,
            int page,
            int size,
            String sort
    ) {
        // 검색어·필터 정규화 및 페이지·정렬 옵션 파싱
        String normalizedQuery = (query == null || query.isBlank()) ? null : escapeLikeQuery(query.trim());
        String normalizedQuick = parseQuickFilter(quick);
        String normalizedZone = normalizeAllFilter(zone);
        RecordType parsedRecordType = parseRecordTypeFilter(recordType);

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        Sort resolvedSort = parseDomainSort(sort);

        // 오늘~30일 이내 만료 임박 기준 포함해 DB 조회
        LocalDate today = LocalDate.now();
        LocalDate soonEnd = today.plusDays(30);

        return userDomainRepository.searchDomainsAdmin(
                normalizedQuery,
                normalizedQuick,
                normalizedZone,
                parsedRecordType,
                ownerId,
                today,
                soonEnd,
                PageRequest.of(safePage, safeSize, resolvedSort)
        );
    }

    /**
     * 빠른 상태 탭별 도메인 건수 한 번에 집계 (소유자 필터 지원)
     * @param ownerId 특정 소유자만 집계할 때 지정 (null이면 전체)
     * @return {@code Map<String, Long>} all, active, soon30, pending, expired 키별 건수
     */
    public Map<String, Long> getDomainQuickCounts(Long ownerId) {
        LocalDate today = LocalDate.now();
        LocalDate soonEnd = today.plusDays(30);
        List<Object[]> rows = userDomainRepository.countDomainsByQuickStatus(ownerId, today, soonEnd);

        long all = 0L;
        long active = 0L;
        long soon30 = 0L;
        long pending = 0L;
        long expired = 0L;
        if (rows != null && !rows.isEmpty() && rows.get(0) != null && rows.get(0).length >= 5) {
            Object[] row = rows.get(0);
            all = toLong(row[0]);
            active = toLong(row[1]);
            soon30 = toLong(row[2]);
            pending = toLong(row[3]);
            expired = toLong(row[4]);
        }

        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("all", all);
        counts.put("active", active);
        counts.put("soon30", soon30);
        counts.put("pending", pending);
        counts.put("expired", expired);
        return counts;
    }

    /**
     * 오늘 기준 30일 이내 만료 예정 도메인 수 집계
     */
    public long getExpiringSoonDomainCount() {
        LocalDate today = LocalDate.now();
        return userDomainRepository.countByExpiryDateBetween(today, today.plusDays(30));
    }

    private long toLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    // 빈 값이나 ALL 필터를 미적용(null)으로 정규화
    private String normalizeAllFilter(String value) {
        if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value.trim())) {
            return null;
        }
        return value.trim();
    }

    // 빠른 상태 탭 필터 검증 후 대문자 정규화 (ACTIVE, SOON30, PENDING, EXPIRED만 허용)
    private String parseQuickFilter(String quick) {
        String normalized = normalizeAllFilter(quick);
        if (normalized == null) {
            return null;
        }
        String upper = normalized.toUpperCase(Locale.ROOT);
        if (!"ACTIVE".equals(upper) && !"SOON30".equals(upper) && !"PENDING".equals(upper) && !"EXPIRED".equals(upper)) {
            throw new IllegalArgumentException("지원하지 않는 도메인 상태 필터입니다: " + quick);
        }
        return upper;
    }

    // 레코드 타입 필터 파싱 (ALL/빈 값이면 null)
    private RecordType parseRecordTypeFilter(String recordType) {
        String normalized = normalizeAllFilter(recordType);
        if (normalized == null) {
            return null;
        }
        return RecordType.of(normalized);
    }

    // 정렬 파라미터 검증 후 2차 키(id) 포함 Sort 생성 (만료일·등록일·도메인명)
    private Sort parseDomainSort(String sort) {
        String spec = (sort == null || sort.isBlank()) ? "expiryDate,asc" : sort.trim();
        String[] parts = spec.split(",");
        String field = parts[0].trim();
        String dirStr = parts.length > 1 ? parts[1].trim() : "asc";

        Sort.Direction direction;
        if ("asc".equalsIgnoreCase(dirStr)) {
            direction = Sort.Direction.ASC;
        } else if ("desc".equalsIgnoreCase(dirStr)) {
            direction = Sort.Direction.DESC;
        } else {
            throw new IllegalArgumentException("지원하지 않는 정렬 방향입니다: " + dirStr);
        }

        return switch (field) {
            case "expiryDate" -> Sort.by(new Sort.Order(direction, "expiryDate"), Sort.Order.asc("id"));
            case "createdAt" -> Sort.by(new Sort.Order(direction, "createdAt"), Sort.Order.asc("id"));
            case "fullDomain", "label" -> Sort.by(
                    new Sort.Order(direction, "label"),
                    new Sort.Order(direction, "zone"),
                    Sort.Order.asc("id")
            );
            default -> throw new IllegalArgumentException("지원하지 않는 도메인 정렬 기준입니다: " + field);
        };
    }

    // SQL LIKE 와일드카드 문자(\, %, _)를 리터럴로 검색되도록 이스케이프
    private String escapeLikeQuery(String query) {
        return query
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    /**
     * 도메인 소유자 이전 후 저장 (도메인 없으면 예외)
     */
    public void transferOwnership(FullDomain fullDomain, User newOwner) {
        UserDomain domain = userDomainRepository.findByLabelAndZone(fullDomain.labelValue(), fullDomain.zoneValue())
                .orElseThrow(() -> new NoSuchElementException("존재하지 않는 도메인입니다."));
        domain.transferOwnership(newOwner);
        userDomainRepository.save(domain);
    }

    /**
     * 도메인 만료일 수정 후 저장 (도메인 없으면 예외)
     */
    public void updateExpiryDate(Long domainId, LocalDate newExpiryDate) {
        UserDomain domain = userDomainRepository.findById(domainId)
                .orElseThrow(() -> new NoSuchElementException("존재하지 않는 도메인입니다."));
        domain.updateExpiryDate(newExpiryDate);
        userDomainRepository.save(domain);
    }

    public void setStatusActive(UserDomain domain) {
        domain.changeStatus(Status.ACTIVE);
        userDomainRepository.save(domain);
    }

    public void setDeletePending(List<UserDomain> domains) {
        for (UserDomain domain : domains) {
            domain.changeStatus(Status.DELETE_PENDING);
        }
        userDomainRepository.saveAll(domains);
    }

    public void deleteUserDomain(UserDomain domain) {
        userDomainRepository.delete(domain);
    }

    public void deleteUserDomains(List<UserDomain> domains) {
        userDomainRepository.deleteAll(domains);
    }

    public long getTotalDomainCount() {
        return userDomainRepository.count();
    }
}
