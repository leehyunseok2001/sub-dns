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

    public User findUser(String provider, String providerId) {
        return userRepository.findByProviderAndProviderId(provider, providerId).orElse(null);
    }

    public User signup(String provider, String providerId) {
        User newUser = User.builder()
                .provider(provider)
                .providerId(providerId)
                .build();
        User saved = userRepository.save(newUser);
        dailyMetricService.incrementNewUser(LocalDate.now());
        return saved;
    }

    public User getUserById(Long userId) {
        return userRepository.findById(userId).orElseThrow(
                () -> new NoSuchElementException("비정상적인 접근 (없는 계정입니다)")
        );
    }

    public void deletePending(User user) {
        user.setDeletePending();
        userRepository.save(user);
    }

    // 탈퇴 실패 시 DELETE_PENDING 상태를 ACTIVE로 원복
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

    public List<User> searchUsers(String query) {
        return userRepository.findByProviderIdContaining(query);
    }

    // 관리자 권한 여부 확인
    public boolean isAdmin(Long userId) {
        return checkAdminService.isAdmin(userId);
    }

    // 관리자용 사용자 다중 필터·정렬·페이징 조회 (보유 도메인 수 정렬 포함)
    public Page<User> searchUsersPaged(
            String query,
            String status,
            String provider,
            String role,
            int page,
            int size,
            String sort
    ) {
        String normalizedQuery = normalizeLikeQuery(query);
        UserStatus parsedStatus = parseUserStatus(status);
        String normalizedProvider = normalizeAllFilter(provider);
        String normalizedRole = parseRole(role);

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);

        String sortSpec = (sort == null || sort.isBlank()) ? "createdAt,desc" : sort.trim();
        String[] parts = sortSpec.split(",");
        String sortField = parts[0].trim();
        String sortDirStr = parts.length > 1 ? parts[1].trim() : "desc";
        Sort.Direction direction = parseDirection(sortDirStr, Sort.Direction.DESC);

        if ("domainCount".equalsIgnoreCase(sortField)) {
            PageRequest unsorted = PageRequest.of(safePage, safeSize);
            return direction == Sort.Direction.ASC
                    ? userRepository.searchUsersAdminOrderByDomainCountAsc(normalizedQuery, parsedStatus, normalizedProvider, normalizedRole, unsorted)
                    : userRepository.searchUsersAdminOrderByDomainCountDesc(normalizedQuery, parsedStatus, normalizedProvider, normalizedRole, unsorted);
        }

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

    private String normalizeLikeQuery(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        return query.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private String normalizeAllFilter(String value) {
        if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value.trim())) {
            return null;
        }
        return value.trim();
    }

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

    // 탈퇴 대기 상태 사용자 수 집계
    public long getDeletePendingCount() {
        return userRepository.countByStatus(UserStatus.DELETE_PENDING);
    }

    // 오늘 0시 이후 신규 가입자 수 집계
    public long getTodayNewUserCount() {
        return userRepository.countByCreatedAtGreaterThanEqual(LocalDate.now().atStartOfDay());
    }
}
