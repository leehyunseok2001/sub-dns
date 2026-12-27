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
import top.nulldns.subdns.dto.AdminStatsOverviewDto;
import top.nulldns.subdns.dto.AdminSyncDto;
import top.nulldns.subdns.dto.AdminUserDto;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.DomainRecordRepository;
import top.nulldns.subdns.service.domain.DailyMetricService;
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
    private final DailyMetricService dailyMetricService;

    // --- 통계 ---
    /**
     * 관리자 대시보드용 전체 통계 요약 조회 (유저·도메인·존·레코드 타입별 집계)
     */
    public Map<String, Object> getStatistics() {
        Map<String, Object> stats = new LinkedHashMap<>();
        int totalZones = pdnsService.getCachedZones().size();
        stats.put("totalUsers", userService.getTotalCount());
        stats.put("bannedUsers", userService.getBannedCount());
        stats.put("deletePendingUsers", userService.getDeletePendingCount());
        stats.put("todayNewUsers", userService.getTodayNewUserCount());
        stats.put("totalDomains", userDomainService.getTotalDomainCount());
        stats.put("expiringSoonDomains", userDomainService.getExpiringSoonDomainCount());
        stats.put("totalZones", totalZones);
        stats.put("zones", totalZones);

        List<Object[]> recordStats = domainRecordService.getRecordTypeStats();
        Map<String, Long> recordTypeCounts = new HashMap<>();
        for (Object[] row : recordStats) {
            String key = (row[0] instanceof RecordType rt) ? rt.value() : String.valueOf(row[0]);
            recordTypeCounts.put(key, (Long) row[1]);
        }
        stats.put("recordTypeStats", recordTypeCounts);

        return stats;
    }

    /**
     * 기간별(일·주·월·연) 통계 및 분포 조회
     * @param period daily, weekly, monthly, yearly (기본값 daily)
     */
    public AdminStatsOverviewDto getStatsOverview(String period) {
        return dailyMetricService.buildOverview(period);
    }

    // --- 유저 관리 ---
    /**
     * 관리자용 사용자 목록 페이징 조회 (권한·보유 도메인 수 함께 매핑)
     * @param sort 정렬 기준 (createdAt, maxDomains, id, domainCount / 예: createdAt,desc)
     */
    public Page<AdminUserDto> searchUsersPaged(
            String query,
            String status,
            String provider,
            String role,
            int page,
            int size,
            String sort
    ) {
        Page<User> users = userService.searchUsersPaged(query, status, provider, role, page, size, sort);
        List<Long> userIds = users.getContent().stream().map(User::getId).toList();
        Map<Long, Long> domainCounts = userDomainService.getOwnedDomainCountsByUserIds(userIds);

        return users.map(u -> new AdminUserDto(
                u.getId(),
                u.getProvider(),
                u.getProviderId(),
                u.getMaxDomains(),
                u.isBanned(),
                u.getStatus(),
                userService.isAdmin(u.getId()),
                domainCounts.getOrDefault(u.getId(), 0L),
                u.getCreatedAt(),
                u.getUpdatedAt()
        ));
    }

    /**
     * 관리자용 사용자 목록 검색 (query 비어 있으면 전체 조회)
     */
    public List<AdminUserDto> searchUsers(String query) {
        List<User> users = (query == null || query.isBlank()) ? userService.getAllUsers() : userService.searchUsers(query);
        List<Long> userIds = users.stream().map(User::getId).toList();
        Map<Long, Long> domainCounts = userDomainService.getOwnedDomainCountsByUserIds(userIds);

        return users.stream()
                .map(u -> new AdminUserDto(
                        u.getId(),
                        u.getProvider(),
                        u.getProviderId(),
                        u.getMaxDomains(),
                        u.isBanned(),
                        u.getStatus(),
                        userService.isAdmin(u.getId()),
                        domainCounts.getOrDefault(u.getId(), 0L),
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
    /**
     * 관리자용 도메인 목록 검색 페이징 조회 (query 비어 있으면 전체 조회)
     */
    public Page<AdminDomainDto> searchDomainsPaged(String query, Pageable pageable) {
        Page<UserDomain> domains = userDomainService.searchDomainsPaged(query, pageable);
        return mapDomainPageToDto(domains);
    }

    /**
     * 관리자용 도메인 목록 복합 필터·정렬 페이징 조회
     * @param quick 빠른 상태 필터 (ALL, ACTIVE, SOON30, PENDING, EXPIRED)
     * @param sort  정렬 기준 (expiryDate, createdAt, fullDomain, label / 예: expiryDate,asc)
     */
    public Page<AdminDomainDto> searchDomainsPaged(
            String query,
            String quick,
            String zone,
            String recordType,
            Long ownerId,
            int page,
            int size,
            String sort
    ) {
        Page<UserDomain> domains = userDomainService.searchDomainsAdmin(
                query, quick, zone, recordType, ownerId, page, size, sort
        );
        return mapDomainPageToDto(domains);
    }

    /**
     * 도메인 빠른 상태 탭별 건수 조회
     * @param ownerId 특정 소유자 기준 집계 (null이면 전체)
     */
    public Map<String, Long> getDomainCounts(Long ownerId) {
        return userDomainService.getDomainQuickCounts(ownerId);
    }

    /**
     * 특정 사용자 보유 도메인 목록 조회 (레코드·소유자 보유 건수 포함)
     */
    public List<AdminDomainDto> getDomainsByUser(Long userId) {
        List<UserDomain> userDomains = userDomainService.getUserDomains(userId);
        Map<Long, List<DomainRecord>> recordsMap = fetchRecordsGroupedByDomainId(userDomains);
        Map<Long, Long> ownerCounts = fetchOwnerDomainCounts(userDomains);
        return userDomains.stream()
                .map(d -> AdminDomainDto.from(
                        d,
                        recordsMap.getOrDefault(d.getId(), List.of()),
                        d.getUser() != null ? ownerCounts.getOrDefault(d.getUser().getId(), 0L) : 0L
                ))
                .toList();
    }

    // 도메인 페이지에 레코드 목록·소유자 보유 건수 일괄 매핑
    private Page<AdminDomainDto> mapDomainPageToDto(Page<UserDomain> domains) {
        Map<Long, List<DomainRecord>> recordsMap = fetchRecordsGroupedByDomainId(domains.getContent());
        Map<Long, Long> ownerCounts = fetchOwnerDomainCounts(domains.getContent());
        return domains.map(d -> AdminDomainDto.from(
                d,
                recordsMap.getOrDefault(d.getId(), List.of()),
                d.getUser() != null ? ownerCounts.getOrDefault(d.getUser().getId(), 0L) : 0L
        ));
    }

    // 현재 페이지 도메인 소유자들의 보유 도메인 수 배치 조회
    private Map<Long, Long> fetchOwnerDomainCounts(List<UserDomain> domains) {
        if (domains.isEmpty()) {
            return Map.of();
        }
        List<Long> ownerIds = domains.stream()
                .map(UserDomain::getUser)
                .filter(Objects::nonNull)
                .map(User::getId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ownerIds.isEmpty()) {
            return Map.of();
        }
        return userDomainService.getOwnedDomainCountsByUserIds(ownerIds);
    }

    public void updateExpiryDate(Long domainId, LocalDate newExpiryDate) {
        userDomainService.updateExpiryDate(domainId, newExpiryDate);
    }

    /**
     * 단건 레코드 TTL 수정 (실패 시 이전 TTL로 원복)
     * @param ttl 60~86400 (초)
     */
    public void updateRecordTtl(Long domainId, Long recordId, int ttl) {
        // TTL 범위 확인 및 락 키용 도메인 사전 조회
        if (ttl < 60 || ttl > 86400) {
            throw new IllegalArgumentException("TTL은 60초 이상 86400초 이하로 입력해야 합니다.");
        }

        UserDomain domain = userDomainService.getUserDomainById(domainId);
        if (domain == null) {
            throw new NoSuchElementException("존재하지 않는 도메인입니다.");
        }

        // 같은 도메인 동시 수정 막으려고 도메인 단위 락 잡음
        String lockKey = LockService.domainLockKey(domain.toFullDomain());
        String lockValue = lockService.lock(lockKey);
        try {
            // 락 획득 후 최신 도메인·레코드 소속 및 삭제 대기 여부 재검증
            UserDomain targetDomain = userDomainService.getUserDomainById(domainId);
            if (targetDomain == null) {
                throw new NoSuchElementException("존재하지 않는 도메인입니다.");
            }
            if (targetDomain.getStatus() == Status.DELETE_PENDING) {
                throw new IllegalStateException("삭제 대기 중인 도메인의 TTL은 수정할 수 없습니다.");
            }

            DomainRecord record = domainRecordService.getRecordById(recordId)
                    .orElseThrow(() -> new NoSuchElementException("존재하지 않는 레코드입니다."));
            if (record.getUserDomain() == null || !Objects.equals(record.getUserDomain().getId(), domainId)) {
                throw new IllegalArgumentException("해당 도메인에 속하지 않는 레코드입니다.");
            }
            if (record.getStatus() == Status.DELETE_PENDING) {
                throw new IllegalStateException("삭제 대기 중인 레코드의 TTL은 수정할 수 없습니다.");
            }

            // DB TTL 먼저 갱신 후 PowerDNS 동기화
            Integer previousTtl = record.getTtl();
            domainRecordService.updateTtl(record, ttl);
            try {
                pdnsService.syncRecordTtlInPDNS(record);
            } catch (RuntimeException e) {
                // PDNS 동기화 실패 시 이전 TTL로 DB 원복
                try {
                    domainRecordService.updateTtl(record, previousTtl != null ? previousTtl : 3600);
                } catch (Exception rollbackEx) {
                    log.error("TTL 동기화 실패 후 DB 원복 실패 (recordId={}): {}", recordId, rollbackEx.toString());
                }
                throw e;
            }
        } finally {
            lockService.unlock(lockKey, lockValue);
        }
    }

    // 도메인 ID별 레코드 목록 배치 조회 (N+1 방지)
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

    /**
     * 도메인 소유권 이전 (새 소유자·도메인 분산 락 획득 후 한도 검증 및 이전)
     */
    public void transferDomainOwnership(Long domainId, Long newUserId) {
        UserDomain domain = userDomainService.getUserDomainById(domainId);
        if (domain == null) {
            throw new NoSuchElementException("존재하지 않는 도메인입니다.");
        }

        // 한도 초과·동시 수정 막으려고 새 소유자 유저 락 -> 도메인 락 순으로 획득
        String userLockKey = LOCK_KEY_PREFIX + "user:" + newUserId;
        String domainLockKey = LockService.domainLockKey(domain.toFullDomain());

        String userLockValue = lockService.lock(userLockKey);
        try {
            String domainLockValue = lockService.lock(domainLockKey);
            try {
                // 락 획득 후 도메인 상태·새 소유자 활성 상태·최대 도메인 한도 재검증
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

                boolean isSameOwner = Objects.equals(target.getUser().getId(), newOwner.getId());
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

    /**
     * 관리자 권한으로 도메인 강제 삭제 (도메인 분산 락 획득 후 PDNS·DB 일괄 삭제)
     */
    public void deleteDomainForce(Long domainId) {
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
    /**
     * PowerDNS 신규 존 추가 (생성 후 전체 서버 존 캐시 갱신 전파)
     */
    public void addZone(DomainZone zone) {
        pdnsService.createZone(zone);
    }

    /**
     * 존 및 소속 도메인 전체 삭제 (소속 도메인 락 선점 후 PDNS 존·DB 일괄 정리)
     * @return boolean 삭제 완료 시 true
     */
    public boolean deleteEndsWithZone(DomainZone zone) {
        List<UserDomain> userDomains = userDomainService.getDomainsByZone(zone);
        Map<String, String> domainLocks = new LinkedHashMap<>();
        try {
            // 소속 도메인 전체 락 선점 후 삭제 대기 전환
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

            // 소속 도메인 DB 일괄 삭제 및 삭제 지표 누적
            if (!userDomains.isEmpty()) {
                userDomainService.deleteUserDomains(userDomains);
                LocalDate today = LocalDate.now();
                for (int i = 0; i < userDomains.size(); i++) {
                    dailyMetricService.incrementDeletedOrExpired(today);
                }
            }
            return true;
        } finally {
            for (Map.Entry<String, String> entry : domainLocks.entrySet()) {
                lockService.unlock(entry.getKey(), entry.getValue());
            }
        }
    }

    /**
     * 캐시된 관리 존 목록 조회
     */
    public Set<PDNSDto.ZoneName> getZones() {
        return pdnsService.getCachedZones().stream()
                .map(z -> PDNSDto.ZoneName.builder().name(z.value()).build())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    // --- PowerDNS <-> 운영 DB 정합성 점검·동기화 ---
    private record SyncKey(FullDomain fullDomain, RecordType recordType) {}

    private record PdnsEntry(String content, Integer ttl) {}

    /**
     * PowerDNS 존 전체 RRSet과 운영 DB 레코드를 비교해 불일치 항목 탐지 (존 Apex SOA/NS 제외)
     */
    public AdminSyncDto.SyncReport checkSyncConsistency() {
        Set<DomainZone> zones = pdnsService.getCachedZones();
        List<AdminSyncDto.SyncItem> items = new ArrayList<>();
        int pdnsOnlyCount = 0;
        int dbOnlyCount = 0;
        int contentMismatchCount = 0;

        for (DomainZone zone : zones) {
            String zoneFqdn = zone.toFqdn();
            String suffix = "." + zoneFqdn;

            // PowerDNS RRSet에서 비교 대상 레코드 수집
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

            // 운영 DB의 해당 존 레코드 수집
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

            // PowerDNS 기준 비교 (PDNS_ONLY / CONTENT_MISMATCH)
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

            // 운영 DB 기준 비교 (DB_ONLY)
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

    // 비활성화되지 않은 첫 번째 PowerDNS 레코드 값 추출 (없으면 null)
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

    /**
     * PowerDNS에만 존재하는 레코드를 현재 관리자 계정으로 운영 DB에 귀속(등록·갱신)
     */
    public AdminSyncDto.SyncActionResult importPdnsRecordsToDb(Long adminUserId, List<AdminSyncDto.SyncActionItem> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("처리할 항목이 비어있습니다.");
        }
        User adminUser = userService.getUserById(adminUserId);
        int succeeded = 0;
        List<String> errors = new ArrayList<>();

        for (AdminSyncDto.SyncActionItem item : items) {
            try {
                // 항목 도메인·타입·값 검증 후 도메인 락 획득
                FullDomain fullDomain = parseFullDomainFromSyncItem(item.getFullDomain());
                RecordType recordType = RecordType.of(item.getRecordType());
                if (item.getPdnsContent() == null || item.getPdnsContent().isBlank()) {
                    throw new IllegalArgumentException("PowerDNS 레코드 값이 비어있습니다.");
                }
                int ttl = item.getPdnsTtl() != null ? item.getPdnsTtl() : 3600;

                String lockKey = LockService.domainLockKey(fullDomain);
                String lockValue = lockService.lock(lockKey);
                try {
                    // 도메인 없으면 관리자 소유(만료 999년)로 생성하고 레코드 등록·갱신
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

    /**
     * 운영 DB에만 존재하는 레코드를 PowerDNS에 재등록
     * @param claimByAdmin true면 현재 관리자로 소유권 귀속 후 재등록
     */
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
                // 레코드 사전 조회 후 도메인 락 획득
                if (item.getRecordId() == null) {
                    throw new IllegalArgumentException("레코드 ID가 필요합니다.");
                }
                DomainRecord record = domainRecordRepository.findById(item.getRecordId())
                        .orElseThrow(() -> new NoSuchElementException("레코드를 찾을 수 없습니다: " + item.getRecordId()));
                UserDomain userDomain = record.getUserDomain();
                String lockKey = LockService.domainLockKey(userDomain.toFullDomain());
                String lockValue = lockService.lock(lockKey);
                try {
                    // 락 획득 후 최신 레코드 재조회 및 관리자 귀속 처리
                    DomainRecord latest = domainRecordRepository.findById(item.getRecordId())
                            .orElseThrow(() -> new NoSuchElementException("레코드를 찾을 수 없습니다: " + item.getRecordId()));
                    if (claimByAdmin) {
                        userDomainService.transferOwnership(latest.getUserDomain().toFullDomain(), adminUser);
                    }

                    // PowerDNS 재등록 후 레코드·도메인 상태 ACTIVE 확정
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

    /**
     * PowerDNS에만 존재하는 레코드를 PowerDNS에서 직접 삭제
     */
    public AdminSyncDto.SyncActionResult deletePdnsOnlyRecords(List<AdminSyncDto.SyncActionItem> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("처리할 항목이 비어있습니다.");
        }
        int succeeded = 0;
        List<String> errors = new ArrayList<>();

        for (AdminSyncDto.SyncActionItem item : items) {
            try {
                // 도메인·타입 파싱 후 도메인 락 잡고 PDNS에서 RRSet 직접 삭제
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

    /**
     * 운영 DB에만 존재하는 레코드를 DB에서 삭제 (남은 레코드 0개면 도메인도 정리)
     */
    public AdminSyncDto.SyncActionResult deleteDbOnlyRecords(List<AdminSyncDto.SyncActionItem> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("처리할 항목이 비어있습니다.");
        }
        int succeeded = 0;
        List<String> errors = new ArrayList<>();

        for (AdminSyncDto.SyncActionItem item : items) {
            try {
                // 레코드 사전 조회 후 도메인 락 획득
                if (item.getRecordId() == null) {
                    throw new IllegalArgumentException("레코드 ID가 필요합니다.");
                }
                DomainRecord record = domainRecordRepository.findById(item.getRecordId())
                        .orElseThrow(() -> new NoSuchElementException("레코드를 찾을 수 없습니다: " + item.getRecordId()));
                UserDomain userDomain = record.getUserDomain();
                String lockKey = LockService.domainLockKey(userDomain.toFullDomain());
                String lockValue = lockService.lock(lockKey);
                try {
                    // 락 획득 후 레코드 삭제 (해당 도메인에 남은 레코드 없으면 도메인도 제거)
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

    // 캐시된 관리 존 목록 기준으로 전체 도메인 문자열을 FullDomain으로 파싱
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
