package top.nulldns.subdns.service.facade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.nulldns.subdns.entity.HaveSubDomain;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.dto.AdminDomainDto;
import top.nulldns.subdns.dto.AdminUserDto;
import top.nulldns.subdns.repository.HaveSubDomainRepository;
import top.nulldns.subdns.service.domain.HaveSubDomainService;
import top.nulldns.subdns.service.domain.UserService;

import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class AdminService {
    private final HaveSubDomainService haveSubDomainService;
    private final UserService userService;
    private final PDNSService pdnsService;
    private final HaveSubDomainRepository haveSubDomainRepository;
    private final top.nulldns.subdns.service.infra.LockService lockService;

    // --- 통계 ---
    public Map<String, Object> getStatistics() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("totalUsers", userService.getTotalCount());
        stats.put("bannedUsers", userService.getBannedCount());
        stats.put("totalDomains", haveSubDomainService.getTotalDomainCount());
        stats.put("zones", pdnsService.getCachedZoneNames().size());
        
        List<Object[]> recordStats = haveSubDomainService.getRecordTypeStats();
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
        Page<HaveSubDomain> domains;
        if (query == null || query.isBlank()) {
            domains = haveSubDomainRepository.findAll(pageable);
        } else {
            domains = haveSubDomainRepository.findByFullDomainContaining(query, pageable);
        }

        return domains.map(d -> new AdminDomainDto(
                d.getId(),
                d.getUser().getId(),
                d.getUser().getProviderId(),
                d.getFullDomain(),
                d.getRecordType(),
                d.getContent(),
                d.getExpiryDate(),
                d.getDomainStatus()
        ));
    }

    public List<AdminDomainDto> getDomainsByUser(Long userId) {
        return haveSubDomainRepository.findByUserId(userId).stream()
                .map(d -> new AdminDomainDto(
                        d.getId(),
                        d.getUser().getId(),
                        d.getUser().getProviderId(),
                        d.getFullDomain(),
                        d.getRecordType(),
                        d.getContent(),
                        d.getExpiryDate(),
                        d.getDomainStatus()
                ))
                .toList();
    }

    @Transactional
    public void updateExpiryDate(Long domainId, LocalDate newExpiryDate) {
        HaveSubDomain domain = haveSubDomainRepository.findById(domainId)
                .orElseThrow(() -> new NoSuchElementException("존재하지 않는 도메인입니다."));
        
        haveSubDomainRepository.save(HaveSubDomain.builder()
                .id(domain.getId())
                .user(domain.getUser())
                .fullDomain(domain.getFullDomain())
                .recordType(domain.getRecordType())
                .content(domain.getContent())
                .expiryDate(newExpiryDate)
                .domainStatus(domain.getDomainStatus())
                .build());
    }

    public List<AdminDomainDto> searchDomains(String query) {
        List<HaveSubDomain> domains;
        if (query == null || query.isBlank()) {
            domains = haveSubDomainService.getAllSubDomains();
        } else {
            domains = haveSubDomainService.searchSubDomains(query);
        }

        return domains.stream()
                .map(d -> new AdminDomainDto(
                        d.getId(),
                        d.getUser().getId(),
                        d.getUser().getProviderId(),
                        d.getFullDomain(),
                        d.getRecordType(),
                        d.getContent(),
                        d.getExpiryDate(),
                        d.getDomainStatus()
                ))
                .toList();
    }

    @Transactional
    public void transferDomainOwnership(String fullDomain, Long newUserId) {
        String lockKey = "pdns:" + fullDomain;
        String lockValue = lockService.lock(lockKey);
        try {
            User newOwner = userService.getUserById(newUserId);
            haveSubDomainService.transferOwnership(fullDomain, newOwner);
        } finally {
            lockService.unlock(lockKey, lockValue);
        }
    }

    @Transactional
    public void deleteDomainForce(String fullDomain) {
        String lockKey = "pdns:" + fullDomain;
        String lockValue = lockService.lock(lockKey);
        try {
            List<HaveSubDomain> targets = haveSubDomainService.getUserSubDomainsByFullDomain(null, fullDomain);
            pdnsService.deleteSubRecords(targets);
        } finally {
            lockService.unlock(lockKey, lockValue);
        }
    }

    // --- 존 관리 ---
    public void addZone(String zone) {
        pdnsService.createZone(zone);
    }

    public boolean deleteEndsWithZone(String zone) {
        if (zone == null || zone.isBlank()) {
            return false;
        }

        List<HaveSubDomain> haveSubDomains = haveSubDomainService.getSubDomainsByZone(zone);
        haveSubDomainService.setDeletePending(haveSubDomains);
        pdnsService.deleteZone(zone); // 존 날리면 레코드도 다 날라감 (테이블 삭제)
        haveSubDomainService.deleteSubDomains(haveSubDomains); // HaveSubDomain 테이블에서 따로 삭제

        return true;
    }

    public Set<top.nulldns.subdns.dto.PDNSDto.ZoneName> getZones() {
        return pdnsService.getCachedZoneNames();
    }
}
