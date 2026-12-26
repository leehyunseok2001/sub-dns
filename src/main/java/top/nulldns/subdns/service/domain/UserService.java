package top.nulldns.subdns.service.domain;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.repository.UserRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserService {
    private final UserRepository userRepository;
    private final CheckAdminService checkAdminService;
    private final DailyMetricService dailyMetricService;

    /**
     * OAuth2 프로바이더 기준 사용자 조회
     * @return User 미가입 시 null
     */
    public User findUser(String provider, String providerId) {
        return userRepository.findByProviderAndProviderId(provider, providerId).orElse(null);
    }

    /**
     * 신규 사용자 가입 저장 (일일 가입 지표 누적 포함)
     */
    public User signup(String provider, String providerId) {
        User newUser = User.builder()
                .provider(provider)
                .providerId(providerId)
                .build();
        User saved = userRepository.save(newUser);
        dailyMetricService.incrementNewUser(LocalDate.now());
        return saved;
    }

    /**
     * 사용자 ID 단건 조회 (없으면 예외)
     */
    public User getUserById(Long userId) {
        return userRepository.findById(userId).orElseThrow(
                () -> new NoSuchElementException("비정상적인 접근 (없는 계정입니다)")
        );
    }

    /**
     * 사용자 상태를 DELETE_PENDING으로 변경 후 저장
     */
    public void deletePending(User user) {
        user.setDeletePending();
        userRepository.save(user);
    }

    /**
     * 탈퇴 실패 시 DELETE_PENDING 상태를 ACTIVE로 원복
     */
    public void restoreActive(User user) {
        user.updateStatus(UserStatus.ACTIVE);
        userRepository.save(user);
    }

    public void delete(User user) {
        userRepository.delete(user);
    }

    public List<User> getAllUsers() {
        return userRepository.findAll();
    }

    /**
     * providerId 부분 일치로 사용자 검색
     */
    public List<User> searchUsers(String query) {
        return userRepository.findByProviderIdContaining(query);
    }

    /**
     * 관리자 권한 여부 확인
     */
    public boolean isAdmin(Long userId) {
        return checkAdminService.isAdmin(userId);
    }

    /**
     * 관리자용 사용자 다중 필터·정렬·페이징 조회 (보유 도메인 수 정렬 포함)
     * @param status   ALL 또는 UserStatus 값
     * @param provider ALL 또는 프로바이더명
     * @param role     ALL, ADMIN, USER 중 하나
     * @param size     페이지 크기 (1~100 범위로 보정)
     * @param sort     필드,방향 형식 (createdAt, maxDomains, id, domainCount / 기본 createdAt,desc)
     */
    public Page<User> searchUsersPaged(
            String query,
            String status,
            String provider,
            String role,
            int page,
            int size,
            String sort
    ) {
        // 검색어·필터 정규화 및 페이지 범위 보정
        String normalizedQuery = normalizeLikeQuery(query);
        UserStatus parsedStatus = parseUserStatus(status);
        String normalizedProvider = normalizeAllFilter(provider);
        String normalizedRole = parseRole(role);

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);

        // 정렬 기준 파싱 (기본 createdAt,desc)
        String sortSpec = (sort == null || sort.isBlank()) ? "createdAt,desc" : sort.trim();
        String[] parts = sortSpec.split(",");
        String sortField = parts[0].trim();
        String sortDirStr = parts.length > 1 ? parts[1].trim() : "desc";
        Sort.Direction direction = parseDirection(sortDirStr, Sort.Direction.DESC);

        // 보유 도메인 수 정렬은 별도 집계 쿼리로 분기
        if ("domainCount".equalsIgnoreCase(sortField)) {
            PageRequest unsorted = PageRequest.of(safePage, safeSize);
            return direction == Sort.Direction.ASC
                    ? userRepository.searchUsersAdminOrderByDomainCountAsc(normalizedQuery, parsedStatus, normalizedProvider, normalizedRole, unsorted)
                    : userRepository.searchUsersAdminOrderByDomainCountDesc(normalizedQuery, parsedStatus, normalizedProvider, normalizedRole, unsorted);
        }

        // 일반 컬럼 정렬 후 페이징 조회
        Sort resolvedSort = switch (sortField) {
            case "createdAt" -> Sort.by(new Sort.Order(direction, "createdAt"), Sort.Order.asc("id"));
            case "maxDomains" -> Sort.by(new Sort.Order(direction, "maxDomains"), Sort.Order.asc("id"));
            case "id" -> Sort.by(new Sort.Order(direction, "id"));
            default -> throw new IllegalArgumentException("지원하지 않는 사용자 정렬 기준입니다: " + sortField);
        };

        return userRepository.searchUsersAdmin(
                normalizedQuery,
                parsedStatus,
                normalizedProvider,
                normalizedRole,
                PageRequest.of(safePage, safeSize, resolvedSort)
        );
    }

    // 검색어 trim 및 SQL LIKE 와일드카드(\, %, _) 이스케이프 (빈 값이면 null)
    private String normalizeLikeQuery(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        return query.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    // 빈 값이나 ALL 필터를 미적용(null)으로 정규화
    private String normalizeAllFilter(String value) {
        if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value.trim())) {
            return null;
        }
        return value.trim();
    }

    // 상태 문자열을 UserStatus로 변환 (ALL/빈 값이면 null)
    private UserStatus parseUserStatus(String status) {
        String normalized = normalizeAllFilter(status);
        if (normalized == null) {
            return null;
        }
        try {
            return UserStatus.valueOf(normalized.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("지원하지 않는 사용자 상태 필터입니다: " + status);
        }
    }

    // 권한 필터 검증 후 대문자 정규화 (ADMIN, USER만 허용)
    private String parseRole(String role) {
        String normalized = normalizeAllFilter(role);
        if (normalized == null) {
            return null;
        }
        String upper = normalized.toUpperCase(Locale.ROOT);
        if (!"ADMIN".equals(upper) && !"USER".equals(upper)) {
            throw new IllegalArgumentException("지원하지 않는 사용자 권한 필터입니다: " + role);
        }
        return upper;
    }

    private Sort.Direction parseDirection(String dir, Sort.Direction defaultDir) {
        if (dir == null || dir.isBlank()) {
            return defaultDir;
        }
        if ("asc".equalsIgnoreCase(dir)) {
            return Sort.Direction.ASC;
        }
        if ("desc".equalsIgnoreCase(dir)) {
            return Sort.Direction.DESC;
        }
        throw new IllegalArgumentException("지원하지 않는 정렬 방향입니다: " + dir);
    }

    /**
     * 사용자 정지·해제 처리 (탈퇴 진행 중 변경 불가, 관리자 정지 불가)
     * @param banned true면 BANNED, false면 ACTIVE로 전환
     */
    public void setBanned(Long userId, boolean banned) {
        User user = getUserById(userId);
        if (user.getStatus() == UserStatus.DELETE_PENDING) {
            throw new IllegalStateException("탈퇴 진행 중인 사용자의 상태는 변경할 수 없습니다.");
        }
        if (banned && checkAdminService.isAdmin(userId)) {
            throw new IllegalStateException("관리자 계정은 정지할 수 없습니다.");
        }
        user.updateStatus(banned ? UserStatus.BANNED : UserStatus.ACTIVE);
        userRepository.save(user);
    }

    /**
     * 사용자 최대 도메인 보유 한도 수정 (0 이상만 허용)
     */
    public void updateMaxDomains(Long userId, int maxDomains) {
        if (maxDomains < 0) {
            throw new IllegalArgumentException("최대 도메인 수는 0 이상이어야 합니다.");
        }
        User user = getUserById(userId);
        user.updateMaxDomains(maxDomains);
        userRepository.save(user);
    }

    public long getTotalCount() {
        return userRepository.count();
    }

    public long getBannedCount() {
        return userRepository.countByStatus(UserStatus.BANNED);
    }

    /**
     * 탈퇴 대기 상태 사용자 수 집계
     */
    public long getDeletePendingCount() {
        return userRepository.countByStatus(UserStatus.DELETE_PENDING);
    }

    /**
     * 오늘 0시 이후 신규 가입자 수 집계
     */
    public long getTodayNewUserCount() {
        return userRepository.countByCreatedAtGreaterThanEqual(LocalDate.now().atStartOfDay());
    }
}
