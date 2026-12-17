package top.nulldns.subdns.service.facade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.dto.AdminDomainDto;
import top.nulldns.subdns.dto.AdminUserDto;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.DomainRecordRepository;
import top.nulldns.subdns.repository.UserDomainRepository;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.LockService;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AdminService {
    private static final String LOCK_KEY_PREFIX = "pdns:";

    private final UserDomainService userDomainService;
    private final DomainRecordService domainRecordService;
    private final UserService userService;
    private final PDNSService pdnsService;
    private final UserDomainRepository userDomainRepository;
    private final DomainRecordRepository domainRecordRepository;
    private final LockService lockService;

    // --- 통계 ---
    public Map<String, Object> getStatistics() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("totalUsers", userService.getTotalCount());
        stats.put("bannedUsers", userService.getBannedCount());
        stats.put("totalDomains", userDomainService.getTotalDomainCount());
        stats.put("zones", pdnsService.getCachedZones().size());

        List<Object[]> recordStats = domainRecordService.getRecordTypeStats();
        Map<String, Long> recordTypeCounts = new HashMap<>();
        for (Object[] row : recordStats) {
            String key = (row[0] instanceof RecordType rt) ? rt.value() : String.valueOf(row[0]);
            recordTypeCounts.put(key, (Long) row[1]);
        }
        stats.put("recordTypeStats", recordTypeCounts);

        return stats;
    }

    // --- 유저 관리 ---
    public List<AdminUserDto> searchUsers(String query) {
        List<User> users = (query == null || query.isBlank()) ? userService.getAllUsers() : userService.searchUsers(query);

        return users.stream()
                .map(u -> new AdminUserDto(
                        u.getId(),
                        u.getProvider(),
                        u.getProviderId(),
                        u.getMaxDomains(),
                        u.isBanned(),
                        u.getStatus(),
                        u.getCreatedAt(),
                        u.getUpdatedAt()
                ))
                .toList();
    }

    public void setUserBanned(Long userId, boolean banned) {
        userService.setBanned(userId, banned);
    }

    public void updateUserMaxDomains(Long userId, int maxDomains) {
        userService.updateMaxDomains(userId, maxDomains);
    }

    // --- 도메인 관리 ---
    public Page<AdminDomainDto> searchDomainsPaged(String query, Pageable pageable) {
        Page<UserDomain> domains;
        if (query == null || query.isBlank()) {
            domains = userDomainRepository.findAll(pageable);
        } else {
            domains = userDomainRepository.searchByFullDomain(query.trim(), pageable);
        }

        Map<Long, List<DomainRecord>> recordsMap = fetchRecordsGroupedByDomainId(domains.getContent());
        return domains.map(d -> AdminDomainDto.from(d, recordsMap.getOrDefault(d.getId(), List.of())));
    }

    public List<AdminDomainDto> getDomainsByUser(Long userId) {
        List<UserDomain> userDomains = userDomainRepository.findByUserId(userId);
        return toPerRecordDtos(userDomains);
    }

    public void updateExpiryDate(Long domainId, LocalDate newExpiryDate) {
        userDomainService.updateExpiryDate(domainId, newExpiryDate);
    }

    public List<AdminDomainDto> searchDomains(String query) {
        List<UserDomain> domains;
        if (query == null || query.isBlank()) {
            domains = userDomainService.getAllDomains();
        } else {
            domains = userDomainRepository.searchByFullDomain(query.trim());
        }

        return toPerRecordDtos(domains);
    }

    private Map<Long, List<DomainRecord>> fetchRecordsGroupedByDomainId(List<UserDomain> domains) {
        if (domains.isEmpty()) {
            return Map.of();
        }
        List<Long> domainIds = domains.stream()
                .map(UserDomain::getId)
                .toList();
        return domainRecordRepository.findByUserDomainIdIn(domainIds).stream()
                .collect(Collectors.groupingBy(r -> r.getUserDomain().getId()));
    }

    private List<AdminDomainDto> toPerRecordDtos(List<UserDomain> domains) {
        Map<Long, List<DomainRecord>> recordsMap = fetchRecordsGroupedByDomainId(domains);
        List<AdminDomainDto> result = new ArrayList<>();
        for (UserDomain d : domains) {
            List<DomainRecord> records = recordsMap.getOrDefault(d.getId(), List.of());
            if (records.isEmpty()) {
                result.add(AdminDomainDto.from(d));
            } else {
                for (DomainRecord r : records) {
                    result.add(AdminDomainDto.from(d, r));
                }
            }
        }
        return result;
    }

    public void transferDomainOwnership(Long domainId, Long newUserId) {
        if (domainId == null || newUserId == null) {
            throw new IllegalArgumentException("도메인 ID와 새 소유자 ID는 필수입니다.");
        }

        Optional<UserDomain> domainOpt = userDomainRepository.findById(domainId);
        if (domainOpt.isEmpty()) {
            return;
        }

        String userLockKey = LOCK_KEY_PREFIX + "user:" + newUserId;
        String domainLockKey = LockService.domainLockKey(domainOpt.get().toFullDomain());

        String userLockValue = lockService.lock(userLockKey);
        try {
            String domainLockValue = lockService.lock(domainLockKey);
            try {
                Optional<UserDomain> targetOpt = userDomainRepository.findById(domainId);
                if (targetOpt.isEmpty()) {
                    return;
                }
                UserDomain target = targetOpt.get();
                if (target.getStatus() == Status.DELETE_PENDING) {
                    throw new IllegalStateException("삭제 대기 중인 도메인은 소유권을 이전할 수 없습니다.");
                }

                User newOwner = userService.getUserById(newUserId);
                if (newOwner.getStatus() != UserStatus.ACTIVE) {
                    throw new IllegalStateException("활성 상태의 사용자에게만 도메인 소유권을 이전할 수 있습니다.");
                }

                boolean isSameOwner = target.getUser() != null
                        && Objects.equals(target.getUser().getId(), newOwner.getId());
                if (!isSameOwner && userDomainService.getOwnedDomainCount(newOwner.getId()) >= newOwner.getMaxDomains()) {
                    throw new IllegalStateException("새 소유자의 최대 도메인 한도를 초과했습니다.");
                }

                userDomainService.transferOwnership(target.toFullDomain(), newOwner);
            } finally {
                lockService.unlock(domainLockKey, domainLockValue);
            }
        } finally {
            lockService.unlock(userLockKey, userLockValue);
        }
    }

    public void deleteDomainForce(Long domainId) {
        if (domainId == null) {
            throw new IllegalArgumentException("도메인 ID는 필수입니다.");
        }

        Optional<UserDomain> domainOpt = userDomainRepository.findById(domainId);
        if (domainOpt.isEmpty()) {
            return;
        }

        String lockKey = LockService.domainLockKey(domainOpt.get().toFullDomain());
        String lockValue = lockService.lock(lockKey);
        try {
            userDomainRepository.findById(domainId)
                    .ifPresent(target -> pdnsService.deleteUserDomains(List.of(target)));
        } finally {
            lockService.unlock(lockKey, lockValue);
        }
    }

    // --- 존 관리 ---
    public void addZone(DomainZone zone) {
        pdnsService.createZone(zone);
    }

    public boolean deleteEndsWithZone(DomainZone zone) {
        if (zone == null) {
            return false;
        }

        List<UserDomain> userDomains = userDomainService.getDomainsByZone(zone);
        Map<String, String> domainLocks = new LinkedHashMap<>();
        try {
            for (UserDomain domain : userDomains) {
                String lockKey = LockService.domainLockKey(domain.toFullDomain());
                if (!domainLocks.containsKey(lockKey)) {
                    domainLocks.put(lockKey, lockService.lock(lockKey));
                }
            }

            if (!userDomains.isEmpty()) {
                userDomainService.setDeletePending(userDomains);
            }

            pdnsService.deleteZone(zone);

            if (!userDomains.isEmpty()) {
                userDomainService.deleteUserDomains(userDomains);
            }
            return true;
        } finally {
            for (Map.Entry<String, String> entry : domainLocks.entrySet()) {
                lockService.unlock(entry.getKey(), entry.getValue());
            }
        }
    }

    public Set<PDNSDto.ZoneName> getZones() {
        return pdnsService.getCachedZones().stream()
                .map(z -> PDNSDto.ZoneName.builder().name(z.value()).build())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
