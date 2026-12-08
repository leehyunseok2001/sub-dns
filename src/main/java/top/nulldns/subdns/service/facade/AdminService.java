package top.nulldns.subdns.service.facade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
@Transactional(readOnly = true)
public class AdminService {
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
        stats.put("zones", pdnsService.getCachedZoneNames().size());

        List<Object[]> recordStats = domainRecordService.getRecordTypeStats();
        Map<String, Long> recordTypeCounts = new HashMap<>();
        for (Object[] row : recordStats) {
            recordTypeCounts.put((String) row[0], (Long) row[1]);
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

    @Transactional
    public void setUserBanned(Long userId, boolean banned) {
        userService.setBanned(userId, banned);
    }

    @Transactional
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

    @Transactional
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

    private String buildDomainLockKey(UserDomain domain) {
        String label = domain.getLabel().trim().toLowerCase();
        String zone = domain.getZone().trim().toLowerCase();
        return "pdns:" + label + "." + zone;
    }

    @Transactional
    public void transferDomainOwnership(Long domainId, Long newUserId) {
        Optional<UserDomain> domainOpt = userDomainRepository.findById(domainId);
        if (domainOpt.isEmpty()) {
            return;
        }

        String lockKey = buildDomainLockKey(domainOpt.get());
        String lockValue = lockService.lock(lockKey);
        try {
            User newOwner = userService.getUserById(newUserId);
            userDomainRepository.findById(domainId).ifPresent(target ->
                    userDomainService.transferOwnership(target.getLabel(), target.getZone(), newOwner)
            );
        } finally {
            lockService.unlock(lockKey, lockValue);
        }
    }

    @Transactional
    public void deleteDomainForce(Long domainId) {
        Optional<UserDomain> domainOpt = userDomainRepository.findById(domainId);
        if (domainOpt.isEmpty()) {
            return;
        }

        String lockKey = buildDomainLockKey(domainOpt.get());
        String lockValue = lockService.lock(lockKey);
        try {
            userDomainRepository.findById(domainId)
                    .ifPresent(target -> pdnsService.deleteUserDomains(List.of(target)));
        } finally {
            lockService.unlock(lockKey, lockValue);
        }
    }

    // --- 존 관리 ---
    public void addZone(String zone) {
        pdnsService.createZone(zone);
    }

    @Transactional
    public boolean deleteEndsWithZone(String zone) {
        if (zone == null || zone.isBlank()) {
            return false;
        }

        List<UserDomain> userDomains = userDomainService.getDomainsByZone(zone);
        userDomainService.setDeletePending(userDomains);
        pdnsService.deleteZone(zone); // 존 삭제 시 레코드도 전체 삭제
        userDomainService.deleteUserDomains(userDomains); // UserDomain 및 연관 DomainRecord 삭제

        return true;
    }

    public Set<PDNSDto.ZoneName> getZones() {
        return pdnsService.getCachedZoneNames();
    }
}
