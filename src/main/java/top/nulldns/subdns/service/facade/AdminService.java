package top.nulldns.subdns.service.facade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.dto.AdminDomainDto;
import top.nulldns.subdns.dto.AdminSyncDto;
import top.nulldns.subdns.dto.AdminUserDto;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.DomainRecordRepository;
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
        Page<UserDomain> domains = userDomainService.searchDomainsPaged(query, pageable);
        Map<Long, List<DomainRecord>> recordsMap = fetchRecordsGroupedByDomainId(domains.getContent());
        return domains.map(d -> AdminDomainDto.from(d, recordsMap.getOrDefault(d.getId(), List.of())));
    }

    public List<AdminDomainDto> getDomainsByUser(Long userId) {
        List<UserDomain> userDomains = userDomainService.getUserDomains(userId);
        Map<Long, List<DomainRecord>> recordsMap = fetchRecordsGroupedByDomainId(userDomains);
        return userDomains.stream()
                .map(d -> AdminDomainDto.from(d, recordsMap.getOrDefault(d.getId(), List.of())))
                .toList();
    }

    public void updateExpiryDate(Long domainId, LocalDate newExpiryDate) {
        userDomainService.updateExpiryDate(domainId, newExpiryDate);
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

    public void transferDomainOwnership(Long domainId, Long newUserId) {
        if (domainId == null || newUserId == null) {
            throw new IllegalArgumentException("도메인 ID와 새 소유자 ID는 필수입니다.");
        }

        UserDomain domain = userDomainService.getUserDomainById(domainId);
        if (domain == null) {
            throw new NoSuchElementException("존재하지 않는 도메인입니다.");
        }

        String userLockKey = LOCK_KEY_PREFIX + "user:" + newUserId;
        String domainLockKey = LockService.domainLockKey(domain.toFullDomain());

        String userLockValue = lockService.lock(userLockKey);
        try {
            String domainLockValue = lockService.lock(domainLockKey);
            try {
                UserDomain target = userDomainService.getUserDomainById(domainId);
                if (target == null) {
                    throw new NoSuchElementException("존재하지 않는 도메인입니다.");
                }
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

        UserDomain domain = userDomainService.getUserDomainById(domainId);
        if (domain == null) {
            throw new NoSuchElementException("존재하지 않는 도메인입니다.");
        }

        String lockKey = LockService.domainLockKey(domain.toFullDomain());
        String lockValue = lockService.lock(lockKey);
        try {
            UserDomain target = userDomainService.getUserDomainById(domainId);
            if (target == null) {
                throw new NoSuchElementException("존재하지 않는 도메인입니다.");
            }
            pdnsService.deleteUserDomains(List.of(target));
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

    // --- PowerDNS <-> 운영 DB 정합성 점검·동기화 ---
    private record SyncKey(FullDomain fullDomain, RecordType recordType) {}

    private record PdnsEntry(String content, Integer ttl) {}

    // PowerDNS 존 전체 RRSet과 운영 DB 레코드를 비교해 불일치 항목 탐지 (존 Apex SOA/NS 제외)
    public AdminSyncDto.SyncReport checkSyncConsistency() {
        Set<DomainZone> zones = pdnsService.getCachedZones();
        List<AdminSyncDto.SyncItem> items = new ArrayList<>();
        int pdnsOnlyCount = 0;
        int dbOnlyCount = 0;
        int contentMismatchCount = 0;

        for (DomainZone zone : zones) {
            String zoneFqdn = zone.toFqdn();
            String suffix = "." + zoneFqdn;

            Map<SyncKey, PdnsEntry> pdnsMap = new LinkedHashMap<>();
            for (PDNSDto.ZoneRrset rrset : pdnsService.getZoneRrsets(zone)) {
                if (rrset == null || rrset.getName() == null || rrset.getType() == null) {
                    continue;
                }
                String normalizedName = rrset.getName().trim().toLowerCase(Locale.ROOT);
                // 존 Apex(SOA, NS 등 시스템 기본 레코드) 제외
                if (normalizedName.equals(zoneFqdn) || !normalizedName.endsWith(suffix)) {
                    continue;
                }
                RecordType recordType;
                try {
                    recordType = RecordType.of(rrset.getType());
                } catch (IllegalArgumentException ignored) {
                    continue; // 미지원 타입(SOA, NS, MX 등) 제외
                }

                String subLabel = normalizedName.substring(0, normalizedName.length() - suffix.length());
                FullDomain fullDomain;
                try {
                    fullDomain = FullDomain.of(subLabel, zone.value());
                } catch (IllegalArgumentException ignored) {
                    continue;
                }

                String activeContent = extractActivePdnsContent(rrset.getRecords());
                if (activeContent == null) {
                    continue;
                }
                pdnsMap.put(new SyncKey(fullDomain, recordType),
                        new PdnsEntry(activeContent, rrset.getTtl() != null ? rrset.getTtl() : 3600));
            }

            Map<SyncKey, DomainRecord> dbMap = new LinkedHashMap<>();
            List<UserDomain> zoneDomains = userDomainService.getDomainsByZone(zone);
            Map<Long, List<DomainRecord>> recordsByDomain = fetchRecordsGroupedByDomainId(zoneDomains);
            for (UserDomain domain : zoneDomains) {
                FullDomain fullDomain = domain.toFullDomain();
                for (DomainRecord record : recordsByDomain.getOrDefault(domain.getId(), List.of())) {
                    if (record.getRecordType() != null) {
                        dbMap.put(new SyncKey(fullDomain, record.getRecordType()), record);
                    }
                }
            }

            // 1) PowerDNS 기준 비교 (PDNS_ONLY / CONTENT_MISMATCH)
            for (Map.Entry<SyncKey, PdnsEntry> entry : pdnsMap.entrySet()) {
                SyncKey key = entry.getKey();
                PdnsEntry pdns = entry.getValue();
                DomainRecord dbRecord = dbMap.get(key);

                if (dbRecord == null) {
                    pdnsOnlyCount++;
                    items.add(AdminSyncDto.SyncItem.builder()
                            .fullDomain(key.fullDomain().value())
                            .subDomain(key.fullDomain().labelValue())
                            .zone(key.fullDomain().zoneValue())
                            .recordType(key.recordType().value())
                            .pdnsContent(pdns.content())
                            .pdnsTtl(pdns.ttl())
                            .mismatchType("PDNS_ONLY")
                            .build());
                } else if (!Objects.equals(pdns.content(), dbRecord.getContent())) {
                    contentMismatchCount++;
                    User owner = dbRecord.getUserDomain().getUser();
                    items.add(AdminSyncDto.SyncItem.builder()
                            .fullDomain(key.fullDomain().value())
                            .subDomain(key.fullDomain().labelValue())
                            .zone(key.fullDomain().zoneValue())
                            .recordType(key.recordType().value())
                            .pdnsContent(pdns.content())
                            .pdnsTtl(pdns.ttl())
                            .dbContent(dbRecord.getContent())
                            .domainId(dbRecord.getUserDomain().getId())
                            .recordId(dbRecord.getId())
                            .ownerId(owner != null ? owner.getId() : null)
                            .ownerProviderId(owner != null ? owner.getProviderId() : null)
                            .dbStatus(dbRecord.getStatus().name())
                            .mismatchType("CONTENT_MISMATCH")
                            .build());
                }
            }

            // 2) 운영 DB 기준 비교 (DB_ONLY)
            for (Map.Entry<SyncKey, DomainRecord> entry : dbMap.entrySet()) {
                SyncKey key = entry.getKey();
                if (!pdnsMap.containsKey(key)) {
                    DomainRecord dbRecord = entry.getValue();
                    User owner = dbRecord.getUserDomain().getUser();
                    dbOnlyCount++;
                    items.add(AdminSyncDto.SyncItem.builder()
                            .fullDomain(key.fullDomain().value())
                            .subDomain(key.fullDomain().labelValue())
                            .zone(key.fullDomain().zoneValue())
                            .recordType(key.recordType().value())
                            .dbContent(dbRecord.getContent())
                            .domainId(dbRecord.getUserDomain().getId())
                            .recordId(dbRecord.getId())
                            .ownerId(owner != null ? owner.getId() : null)
                            .ownerProviderId(owner != null ? owner.getProviderId() : null)
                            .dbStatus(dbRecord.getStatus().name())
                            .mismatchType("DB_ONLY")
                            .build());
                }
            }
        }

        return AdminSyncDto.SyncReport.builder()
                .checkedZones(zones.size())
                .pdnsOnlyCount(pdnsOnlyCount)
                .dbOnlyCount(dbOnlyCount)
                .contentMismatchCount(contentMismatchCount)
                .items(items)
                .build();
    }

    private String extractActivePdnsContent(List<PDNSDto.Record> records) {
        if (records == null || records.isEmpty()) {
            return null;
        }
        return records.stream()
                .filter(r -> r != null && !r.isDisabled() && r.getContent() != null)
                .map(PDNSDto.Record::getContent)
                .findFirst()
                .orElse(null);
    }

    // PowerDNS에만 존재하는 레코드를 현재 관리자 계정으로 운영 DB에 귀속(등록·갱신)
    public AdminSyncDto.SyncActionResult importPdnsRecordsToDb(Long adminUserId, List<AdminSyncDto.SyncActionItem> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("처리할 항목이 비어있습니다.");
        }
        User adminUser = userService.getUserById(adminUserId);
        int succeeded = 0;
        List<String> errors = new ArrayList<>();

        for (AdminSyncDto.SyncActionItem item : items) {
            try {
                FullDomain fullDomain = parseFullDomainFromSyncItem(item.getFullDomain());
                RecordType recordType = RecordType.of(item.getRecordType());
                if (item.getPdnsContent() == null || item.getPdnsContent().isBlank()) {
                    throw new IllegalArgumentException("PowerDNS 레코드 값이 비어있습니다.");
                }
                int ttl = item.getPdnsTtl() != null ? item.getPdnsTtl() : 3600;

                String lockKey = LockService.domainLockKey(fullDomain);
                String lockValue = lockService.lock(lockKey);
                try {
                    UserDomain userDomain = userDomainService.getUserDomain(fullDomain)
                            .orElseGet(() -> userDomainService.createUserDomain(
                                    adminUser, fullDomain, LocalDate.now().plusYears(999), Status.ACTIVE
                            ));

                    Optional<DomainRecord> existing = domainRecordService.getRecord(userDomain, recordType);
                    if (existing.isPresent()) {
                        domainRecordService.updateContentAndStatus(existing.get(), item.getPdnsContent(), Status.ACTIVE);
                    } else {
                        domainRecordService.createRecord(userDomain, recordType, item.getPdnsContent(), ttl, Status.ACTIVE);
                    }
                    if (userDomain.getStatus() != Status.ACTIVE) {
                        userDomainService.setStatusActive(userDomain);
                    }
                    succeeded++;
                } finally {
                    lockService.unlock(lockKey, lockValue);
                }
            } catch (Exception e) {
                errors.add(item.getFullDomain() + " (" + item.getRecordType() + "): " + e.getMessage());
            }
        }

        return AdminSyncDto.SyncActionResult.builder()
                .total(items.size())
                .succeeded(succeeded)
                .failed(items.size() - succeeded)
                .errors(errors)
                .build();
    }

    // 운영 DB에만 존재하는 레코드를 PowerDNS에 재등록 (claimByAdmin=true 시 현재 관리자로 소유권 귀속 후 재등록)
    public AdminSyncDto.SyncActionResult recreateDbRecordsInPdns(
            Long adminUserId, boolean claimByAdmin, List<AdminSyncDto.SyncActionItem> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("처리할 항목이 비어있습니다.");
        }
        User adminUser = claimByAdmin ? userService.getUserById(adminUserId) : null;
        int succeeded = 0;
        List<String> errors = new ArrayList<>();

        for (AdminSyncDto.SyncActionItem item : items) {
            try {
                if (item.getRecordId() == null) {
                    throw new IllegalArgumentException("레코드 ID가 필요합니다.");
                }
                DomainRecord record = domainRecordRepository.findById(item.getRecordId())
                        .orElseThrow(() -> new NoSuchElementException("레코드를 찾을 수 없습니다: " + item.getRecordId()));
                UserDomain userDomain = record.getUserDomain();
                String lockKey = LockService.domainLockKey(userDomain.toFullDomain());
                String lockValue = lockService.lock(lockKey);
                try {
                    DomainRecord latest = domainRecordRepository.findById(item.getRecordId())
                            .orElseThrow(() -> new NoSuchElementException("레코드를 찾을 수 없습니다: " + item.getRecordId()));
                    if (claimByAdmin) {
                        userDomainService.transferOwnership(latest.getUserDomain().toFullDomain(), adminUser);
                    }
                    List<DomainRecord> applied = pdnsService.replaceDomainRecordsInPDNS(List.of(latest));
                    if (applied.isEmpty()) {
                        throw new IllegalStateException("PowerDNS 재등록에 실패했습니다.");
                    }
                    domainRecordService.setStatusActive(applied);
                    if (latest.getUserDomain().getStatus() != Status.ACTIVE) {
                        userDomainService.setStatusActive(latest.getUserDomain());
                    }
                    succeeded++;
                } finally {
                    lockService.unlock(lockKey, lockValue);
                }
            } catch (Exception e) {
                errors.add(item.getFullDomain() + " (" + item.getRecordType() + "): " + e.getMessage());
            }
        }

        return AdminSyncDto.SyncActionResult.builder()
                .total(items.size())
                .succeeded(succeeded)
                .failed(items.size() - succeeded)
                .errors(errors)
                .build();
    }

    // PowerDNS에만 존재하는 레코드를 PowerDNS에서 직접 삭제
    public AdminSyncDto.SyncActionResult deletePdnsOnlyRecords(List<AdminSyncDto.SyncActionItem> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("처리할 항목이 비어있습니다.");
        }
        int succeeded = 0;
        List<String> errors = new ArrayList<>();

        for (AdminSyncDto.SyncActionItem item : items) {
            try {
                FullDomain fullDomain = parseFullDomainFromSyncItem(item.getFullDomain());
                RecordType recordType = RecordType.of(item.getRecordType());
                String lockKey = LockService.domainLockKey(fullDomain);
                String lockValue = lockService.lock(lockKey);
                try {
                    pdnsService.deleteRrsetFromPDNS(fullDomain, recordType);
                    succeeded++;
                } finally {
                    lockService.unlock(lockKey, lockValue);
                }
            } catch (Exception e) {
                errors.add(item.getFullDomain() + " (" + item.getRecordType() + "): " + e.getMessage());
            }
        }

        return AdminSyncDto.SyncActionResult.builder()
                .total(items.size())
                .succeeded(succeeded)
                .failed(items.size() - succeeded)
                .errors(errors)
                .build();
    }

    // 운영 DB에만 존재하는 레코드를 DB에서 삭제 (남은 레코드 0개면 도메인도 정리)
    public AdminSyncDto.SyncActionResult deleteDbOnlyRecords(List<AdminSyncDto.SyncActionItem> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("처리할 항목이 비어있습니다.");
        }
        int succeeded = 0;
        List<String> errors = new ArrayList<>();

        for (AdminSyncDto.SyncActionItem item : items) {
            try {
                if (item.getRecordId() == null) {
                    throw new IllegalArgumentException("레코드 ID가 필요합니다.");
                }
                DomainRecord record = domainRecordRepository.findById(item.getRecordId())
                        .orElseThrow(() -> new NoSuchElementException("레코드를 찾을 수 없습니다: " + item.getRecordId()));
                UserDomain userDomain = record.getUserDomain();
                String lockKey = LockService.domainLockKey(userDomain.toFullDomain());
                String lockValue = lockService.lock(lockKey);
                try {
                    DomainRecord latest = domainRecordRepository.findById(item.getRecordId()).orElse(null);
                    if (latest != null) {
                        UserDomain ownerDomain = latest.getUserDomain();
                        domainRecordService.deleteRecords(List.of(latest));
                        if (domainRecordService.getRecordsByDomain(ownerDomain).isEmpty()) {
                            userDomainService.deleteUserDomain(ownerDomain);
                        }
                    }
                    succeeded++;
                } finally {
                    lockService.unlock(lockKey, lockValue);
                }
            } catch (Exception e) {
                errors.add(item.getFullDomain() + " (" + item.getRecordType() + "): " + e.getMessage());
            }
        }

        return AdminSyncDto.SyncActionResult.builder()
                .total(items.size())
                .succeeded(succeeded)
                .failed(items.size() - succeeded)
                .errors(errors)
                .build();
    }

    private FullDomain parseFullDomainFromSyncItem(String fullDomainStr) {
        if (fullDomainStr == null || fullDomainStr.isBlank()) {
            throw new IllegalArgumentException("도메인 정보가 비어있습니다.");
        }
        String normalized = fullDomainStr.trim().toLowerCase(Locale.ROOT);
        for (DomainZone zone : pdnsService.getCachedZones()) {
            String suffix = "." + zone.value();
            if (normalized.endsWith(suffix) && normalized.length() > suffix.length()) {
                String label = normalized.substring(0, normalized.length() - suffix.length());
                return FullDomain.of(label, zone.value());
            }
        }
        throw new IllegalArgumentException("관리 중인 존에 속하지 않는 도메인입니다: " + fullDomainStr);
    }
}
