package top.nulldns.subdns.service.facade;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.dto.AdminDomainDto;
import top.nulldns.subdns.dto.AdminSyncDto;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminServiceTest {

    @Mock
    private UserDomainService userDomainService;
    @Mock
    private DomainRecordService domainRecordService;
    @Mock
    private UserService userService;
    @Mock
    private PDNSService pdnsService;
    @Mock
    private DomainRecordRepository domainRecordRepository;
    @Mock
    private LockService lockService;
    @Mock
    private top.nulldns.subdns.service.domain.DailyMetricService dailyMetricService;

    @InjectMocks
    private AdminService adminService;

    private User createUser(Long id, String providerId) {
        return User.builder()
                .id(id)
                .provider("GITHUB")
                .providerId(providerId)
                .status(UserStatus.ACTIVE)
                .maxDomains(10)
                .build();
    }

    private UserDomain createDomain(Long id, User user, String label, String zone, Status status) {
        return UserDomain.builder()
                .id(id)
                .user(user)
                .label(label)
                .zone(zone)
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(status)
                .build();
    }

    private DomainRecord createRecord(Long id, UserDomain domain, RecordType type, String content, Status status) {
        return DomainRecord.builder()
                .id(id)
                .userDomain(domain)
                .recordType(type)
                .content(content)
                .ttl(3600)
                .status(status)
                .build();
    }

    @Test
    @DisplayName("searchDomainsPaged: 다중 레코드 요약, 0/1건 레코드 처리, findByUserDomainIdIn 배치 조회, label 정렬 검증")
    void searchDomainsPaged_BatchFetchesRecordsAndSummarizesMultiRecords() {
        // given
        User user = createUser(1L, "gh-100");
        UserDomain d1 = createDomain(10L, user, "alpha", "nulldns.top", Status.ACTIVE);
        UserDomain d2 = createDomain(20L, user, "beta", "nulldns.top", Status.ADD_PENDING);
        UserDomain d3 = createDomain(30L, user, "gamma", "nulldns.top", Status.ACTIVE);

        DomainRecord r1a = createRecord(101L, d1, RecordType.A, "1.2.3.4", Status.ACTIVE);
        DomainRecord r1b = createRecord(102L, d1, RecordType.TXT, "v=spf1 ~all", Status.ACTIVE);
        DomainRecord r2a = createRecord(201L, d2, RecordType.CNAME, "target.example.com.", Status.ADD_PENDING);

        Pageable pageable = PageRequest.of(0, 10, Sort.by(Sort.Direction.ASC, "label"));
        when(userDomainService.searchDomainsPaged("   ", pageable))
                .thenReturn(new PageImpl<>(List.of(d1, d2, d3), pageable, 3));
        when(domainRecordRepository.findByUserDomainIdIn(List.of(10L, 20L, 30L)))
                .thenReturn(List.of(r1a, r1b, r2a));

        // when
        Page<AdminDomainDto> result = adminService.searchDomainsPaged("   ", pageable);

        // then
        assertThat(result.getContent()).hasSize(3);

        AdminDomainDto dto1 = result.getContent().get(0);
        assertThat(dto1.fullDomain()).isEqualTo("alpha.nulldns.top");
        assertThat(dto1.recordType()).isEqualTo("A, TXT");
        assertThat(dto1.content()).isEqualTo("[A] 1.2.3.4 | [TXT] v=spf1 ~all");
        assertThat(dto1.domainStatus()).isEqualTo(Status.ACTIVE);

        AdminDomainDto dto2 = result.getContent().get(1);
        assertThat(dto2.fullDomain()).isEqualTo("beta.nulldns.top");
        assertThat(dto2.recordType()).isEqualTo("CNAME");
        assertThat(dto2.content()).isEqualTo("target.example.com.");
        assertThat(dto2.domainStatus()).isEqualTo(Status.ADD_PENDING);

        AdminDomainDto dto3 = result.getContent().get(2);
        assertThat(dto3.fullDomain()).isEqualTo("gamma.nulldns.top");
        assertThat(dto3.recordType()).isEqualTo("-");
        assertThat(dto3.content()).isEqualTo("(레코드 없음)");
        assertThat(dto3.domainStatus()).isEqualTo(Status.ACTIVE);

        verify(domainRecordRepository).findByUserDomainIdIn(List.of(10L, 20L, 30L));
    }

    @Test
    @DisplayName("searchDomainsPaged: 검색어를 userDomainService.searchDomainsPaged(query, pageable)로 위임")
    void searchDomainsPaged_WithQuery_CallsSearchByFullDomain() {
        // given
        User user = createUser(1L, "gh-100");
        UserDomain d1 = createDomain(10L, user, "api", "sub.nulldns.top", Status.ACTIVE);
        DomainRecord r1 = createRecord(101L, d1, RecordType.A, "10.0.0.1", Status.ACTIVE);

        Pageable pageable = PageRequest.of(0, 10, Sort.by(Sort.Direction.ASC, "label"));
        when(userDomainService.searchDomainsPaged("  api.sub.nulldns  ", pageable))
                .thenReturn(new PageImpl<>(List.of(d1), pageable, 1));
        when(domainRecordRepository.findByUserDomainIdIn(List.of(10L)))
                .thenReturn(List.of(r1));

        // when
        Page<AdminDomainDto> result = adminService.searchDomainsPaged("  api.sub.nulldns  ", pageable);

        // then
        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).fullDomain()).isEqualTo("api.sub.nulldns.top");
        verify(userDomainService).searchDomainsPaged("  api.sub.nulldns  ", pageable);
    }

    @Test
    @DisplayName("searchDomainsPaged: 결과 페이지가 비어 있으면 findByUserDomainIdIn을 호출하지 않음")
    void searchDomainsPaged_EmptyPage_SkipsBatchRecordQuery() {
        // given
        Pageable pageable = PageRequest.of(0, 10, Sort.by(Sort.Direction.ASC, "label"));
        when(userDomainService.searchDomainsPaged("missing", pageable))
                .thenReturn(Page.empty(pageable));

        // when
        Page<AdminDomainDto> result = adminService.searchDomainsPaged("missing", pageable);

        // then
        assertThat(result.getContent()).isEmpty();
        verify(domainRecordRepository, never()).findByUserDomainIdIn(anyList());
    }

    @Test
    @DisplayName("getDomainsByUser: 도메인 단위 1:1 카디널리티, 배치 조회, null recordType 방어 검증")
    void getDomainsByUser_UsesBatchFetch() {
        // given
        User user = createUser(1L, "gh-100");
        UserDomain d1 = createDomain(10L, user, "web", "nulldns.top", Status.ACTIVE);
        UserDomain d2 = createDomain(20L, user, "empty", "nulldns.top", Status.ADD_PENDING);
        DomainRecord r1 = createRecord(101L, d1, RecordType.A, "1.1.1.1", Status.ACTIVE);
        DomainRecord r2 = createRecord(102L, d1, null, "::1", Status.ACTIVE);

        when(userDomainService.getUserDomains(1L)).thenReturn(List.of(d1, d2));
        when(domainRecordRepository.findByUserDomainIdIn(List.of(10L, 20L))).thenReturn(List.of(r1, r2));

        // when
        List<AdminDomainDto> userResult = adminService.getDomainsByUser(1L);

        // then
        assertThat(userResult).hasSize(2);
        assertThat(userResult.get(0).fullDomain()).isEqualTo("web.nulldns.top");
        assertThat(userResult.get(0).recordType()).isEqualTo("A, -");
        assertThat(userResult.get(0).content()).isEqualTo("[A] 1.1.1.1 | [-] ::1");
        assertThat(userResult.get(0).domainStatus()).isEqualTo(Status.ACTIVE);
        assertThat(userResult.get(1).fullDomain()).isEqualTo("empty.nulldns.top");
        assertThat(userResult.get(1).recordType()).isEqualTo("-");
        assertThat(userResult.get(1).domainStatus()).isEqualTo(Status.ADD_PENDING);
        verify(domainRecordRepository).findByUserDomainIdIn(List.of(10L, 20L));
    }

    @Test
    @DisplayName("transferDomainOwnership: domainId 조회, 사용자->도메인 락 순서 및 저장 후 unlock 검증")
    void transferDomainOwnership_UsesDomainIdAndNormalizedLockKey() {
        User currentOwner = createUser(1L, "gh-100");
        User newOwner = createUser(2L, "gh-200");
        UserDomain domain = createDomain(10L, currentOwner, "Api", "NullDNS.Top", Status.ACTIVE);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain);
        when(lockService.lock("pdns:user:2")).thenReturn("user-lock-val");
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("domain-lock-val");
        when(userService.getUserById(2L)).thenReturn(newOwner);
        when(userDomainService.getOwnedDomainCount(2L)).thenReturn(0);

        adminService.transferDomainOwnership(10L, 2L);

        InOrder order = inOrder(lockService, userDomainService);
        order.verify(lockService).lock("pdns:user:2");
        order.verify(lockService).lock("pdns:api.nulldns.top");
        order.verify(userDomainService).transferOwnership(FullDomain.of("api", "nulldns.top"), newOwner);
        order.verify(lockService).unlock("pdns:api.nulldns.top", "domain-lock-val");
        order.verify(lockService).unlock("pdns:user:2", "user-lock-val");
    }

    @Test
    @DisplayName("transferDomainOwnership: 미존재 domainId면 락 획득 없이 NoSuchElementException 발생")
    void transferDomainOwnership_MissingDomain_ThrowsNoSuchElementWithoutLock() {
        when(userDomainService.getUserDomainById(999L)).thenReturn(null);

        assertThatThrownBy(() -> adminService.transferDomainOwnership(999L, 2L))
                .isInstanceOf(NoSuchElementException.class);

        verify(lockService, never()).lock(anyString());
        verify(userService, never()).getUserById(2L);
    }

    @Test
    @DisplayName("transferDomainOwnership: 비활성(BANNED) 새 소유자에게 이전 시 예외 발생 및 양쪽 락 해제")
    void transferDomainOwnership_InactiveNewOwner_ThrowsAndUnlocks() {
        User currentOwner = createUser(1L, "gh-100");
        User bannedOwner = User.builder()
                .id(2L)
                .provider("GITHUB")
                .providerId("gh-200")
                .status(UserStatus.BANNED)
                .maxDomains(10)
                .build();
        UserDomain domain = createDomain(10L, currentOwner, "api", "nulldns.top", Status.ACTIVE);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain);
        when(lockService.lock("pdns:user:2")).thenReturn("user-lock");
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("domain-lock");
        when(userService.getUserById(2L)).thenReturn(bannedOwner);

        assertThatThrownBy(() -> adminService.transferDomainOwnership(10L, 2L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("활성 상태의 사용자");

        verify(userDomainService, never()).transferOwnership(any(FullDomain.class), any());
        verify(lockService).unlock("pdns:api.nulldns.top", "domain-lock");
        verify(lockService).unlock("pdns:user:2", "user-lock");
    }

    @Test
    @DisplayName("transferDomainOwnership: 새 소유자 최대 도메인 한도 초과 시 예외 발생 및 양쪽 락 해제")
    void transferDomainOwnership_MaxDomainsExceeded_ThrowsAndUnlocks() {
        User currentOwner = createUser(1L, "gh-100");
        User newOwner = User.builder()
                .id(2L)
                .provider("GITHUB")
                .providerId("gh-200")
                .status(UserStatus.ACTIVE)
                .maxDomains(3)
                .build();
        UserDomain domain = createDomain(10L, currentOwner, "api", "nulldns.top", Status.ACTIVE);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain);
        when(lockService.lock("pdns:user:2")).thenReturn("user-lock");
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("domain-lock");
        when(userService.getUserById(2L)).thenReturn(newOwner);
        when(userDomainService.getOwnedDomainCount(2L)).thenReturn(3);

        assertThatThrownBy(() -> adminService.transferDomainOwnership(10L, 2L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("최대 도메인 한도");

        verify(userDomainService, never()).transferOwnership(any(FullDomain.class), any());
        verify(lockService).unlock("pdns:api.nulldns.top", "domain-lock");
        verify(lockService).unlock("pdns:user:2", "user-lock");
    }

    @Test
    @DisplayName("transferDomainOwnership: DELETE_PENDING 도메인 이전 시 예외 발생 및 양쪽 락 해제")
    void transferDomainOwnership_DeletePendingDomain_ThrowsAndUnlocks() {
        User currentOwner = createUser(1L, "gh-100");
        UserDomain domain = createDomain(10L, currentOwner, "api", "nulldns.top", Status.DELETE_PENDING);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain);
        when(lockService.lock("pdns:user:2")).thenReturn("user-lock");
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("domain-lock");

        assertThatThrownBy(() -> adminService.transferDomainOwnership(10L, 2L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 도메인");

        verify(userService, never()).getUserById(2L);
        verify(userDomainService, never()).transferOwnership(any(FullDomain.class), any());
        verify(lockService).unlock("pdns:api.nulldns.top", "domain-lock");
        verify(lockService).unlock("pdns:user:2", "user-lock");
    }

    @Test
    @DisplayName("transferDomainOwnership: 동일 소유자 이전 시 최대 도메인 한도 검증을 건너뛰고 정상 처리")
    void transferDomainOwnership_SameOwner_SkipsMaxDomainsCheck() {
        User owner = User.builder()
                .id(1L)
                .provider("GITHUB")
                .providerId("gh-100")
                .status(UserStatus.ACTIVE)
                .maxDomains(1)
                .build();
        UserDomain domain = createDomain(10L, owner, "api", "nulldns.top", Status.ACTIVE);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain);
        when(lockService.lock("pdns:user:1")).thenReturn("user-lock");
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("domain-lock");
        when(userService.getUserById(1L)).thenReturn(owner);

        adminService.transferDomainOwnership(10L, 1L);

        verify(userDomainService, never()).getOwnedDomainCount(1L);
        verify(userDomainService).transferOwnership(FullDomain.of("api", "nulldns.top"), owner);
        verify(lockService).unlock("pdns:api.nulldns.top", "domain-lock");
        verify(lockService).unlock("pdns:user:1", "user-lock");
    }

    @Test
    @DisplayName("deleteEndsWithZone: zone 정규화, 도메인별 락 획득/해제 및 DB-외부HTTP-DB 순차 분리 검증")
    void deleteEndsWithZone_NormalizesZoneLocksDomainsAndSeparatesExternalHttp() {
        User owner = createUser(1L, "gh-100");
        UserDomain d1 = createDomain(10L, owner, "Api", "NullDNS.Top", Status.ACTIVE);
        UserDomain d2 = createDomain(20L, owner, "Web", "NullDNS.Top", Status.ACTIVE);
        List<UserDomain> domains = List.of(d1, d2);

        DomainZone zone = DomainZone.of("  NullDNS.Top.. ");
        when(userDomainService.getDomainsByZone(zone)).thenReturn(domains);
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("lock-1");
        when(lockService.lock("pdns:web.nulldns.top")).thenReturn("lock-2");

        boolean result = adminService.deleteEndsWithZone(zone);

        assertThat(result).isTrue();
        InOrder order = inOrder(lockService, userDomainService, pdnsService);
        order.verify(lockService).lock("pdns:api.nulldns.top");
        order.verify(lockService).lock("pdns:web.nulldns.top");
        order.verify(userDomainService).setDeletePending(domains);
        order.verify(pdnsService).deleteZone(DomainZone.of("nulldns.top"));
        order.verify(userDomainService).deleteUserDomains(domains);
        order.verify(lockService).unlock("pdns:api.nulldns.top", "lock-1");
        order.verify(lockService).unlock("pdns:web.nulldns.top", "lock-2");
    }

    @Test
    @DisplayName("deleteEndsWithZone: 소속 도메인이 없으면 DB 변경 없이 deleteZone만 호출")
    void deleteEndsWithZone_EmptyDomains_SkipsDbTransactions() {
        DomainZone zone = DomainZone.of("nulldns.top.");
        when(userDomainService.getDomainsByZone(zone)).thenReturn(List.of());

        boolean result = adminService.deleteEndsWithZone(zone);

        assertThat(result).isTrue();
        verify(pdnsService).deleteZone(DomainZone.of("nulldns.top"));
        verify(userDomainService, never()).setDeletePending(anyList());
        verify(userDomainService, never()).deleteUserDomains(anyList());
        verify(lockService, never()).lock(anyString());
    }

    @Test
    @DisplayName("deleteDomainForce: domainId 조회 및 정규화 락 키 사용 검증")
    void deleteDomainForce_UsesDomainIdAndNormalizedLockKey() {
        User owner = createUser(1L, "gh-100");
        UserDomain domain = createDomain(10L, owner, "Web", "NullDNS.Top", Status.ACTIVE);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain);
        when(lockService.lock("pdns:web.nulldns.top")).thenReturn("lock-val");

        adminService.deleteDomainForce(10L);

        verify(lockService).lock("pdns:web.nulldns.top");
        verify(pdnsService).deleteUserDomains(List.of(domain));
        verify(lockService).unlock("pdns:web.nulldns.top", "lock-val");
    }

    @Test
    @DisplayName("deleteDomainForce: 미존재 domainId면 락 획득 없이 NoSuchElementException 발생")
    void deleteDomainForce_MissingDomain_ThrowsNoSuchElementWithoutLock() {
        when(userDomainService.getUserDomainById(999L)).thenReturn(null);

        assertThatThrownBy(() -> adminService.deleteDomainForce(999L))
                .isInstanceOf(NoSuchElementException.class);

        verify(lockService, never()).lock(anyString());
        verify(pdnsService, never()).deleteUserDomains(anyList());
    }

    @Test
    @DisplayName("getZones: cachedZones(DomainZone)을 순서를 유지하며 PDNSDto.ZoneName Set으로 변환한다")
    void getZones_ConvertsCachedDomainZonesToZoneNameDtosPreservingOrder() {
        Set<DomainZone> cached = new LinkedHashSet<>();
        cached.add(DomainZone.of("nulldns.top"));
        cached.add(DomainZone.of("sub.nulldns.top"));
        when(pdnsService.getCachedZones()).thenReturn(cached);

        Set<PDNSDto.ZoneName> result = adminService.getZones();

        assertThat(result).containsExactly(
                PDNSDto.ZoneName.builder().name("nulldns.top").build(),
                PDNSDto.ZoneName.builder().name("sub.nulldns.top").build()
        );
    }

    @Test
    @DisplayName("getStatistics: 대시보드 v2 통계 7종 및 zones/recordTypeStats를 반환한다")
    void getStatistics_IncludesCachedZonesCount() {
        when(userService.getTotalCount()).thenReturn(10L);
        when(userService.getBannedCount()).thenReturn(1L);
        when(userService.getDeletePendingCount()).thenReturn(2L);
        when(userService.getTodayNewUserCount()).thenReturn(3L);
        when(userDomainService.getTotalDomainCount()).thenReturn(20L);
        when(userDomainService.getExpiringSoonDomainCount()).thenReturn(4L);
        when(pdnsService.getCachedZones()).thenReturn(Set.of(
                DomainZone.of("nulldns.top"),
                DomainZone.of("example.top")
        ));
        when(domainRecordService.getRecordTypeStats()).thenReturn(List.<Object[]>of(new Object[]{RecordType.A, 15L}));

        Map<String, Object> stats = adminService.getStatistics();

        assertThat(stats.get("totalUsers")).isEqualTo(10L);
        assertThat(stats.get("bannedUsers")).isEqualTo(1L);
        assertThat(stats.get("deletePendingUsers")).isEqualTo(2L);
        assertThat(stats.get("todayNewUsers")).isEqualTo(3L);
        assertThat(stats.get("totalDomains")).isEqualTo(20L);
        assertThat(stats.get("expiringSoonDomains")).isEqualTo(4L);
        assertThat(stats.get("totalZones")).isEqualTo(2);
        assertThat(stats.get("zones")).isEqualTo(2);
        assertThat(stats.get("recordTypeStats")).isEqualTo(Map.of("A", 15L));
    }

    @Test
    @DisplayName("getStatsOverview: DailyMetricService.buildOverview로 기간별 통계를 위임한다")
    void getStatsOverview_DelegatesToDailyMetricService() {
        top.nulldns.subdns.dto.AdminStatsOverviewDto overview = new top.nulldns.subdns.dto.AdminStatsOverviewDto(
                "weekly", "주간 추이", List.of(), List.of(), List.of(), List.of()
        );
        when(dailyMetricService.buildOverview("weekly")).thenReturn(overview);

        top.nulldns.subdns.dto.AdminStatsOverviewDto result = adminService.getStatsOverview("weekly");

        assertThat(result).isSameAs(overview);
        verify(dailyMetricService).buildOverview("weekly");
    }

    @Test
    @DisplayName("addZone: DomainZone을 PDNSService.createZone으로 위임한다")
    void addZone_DelegatesToPdnsCreateZone() {
        DomainZone zone = DomainZone.of("NullDNS.Top.");

        adminService.addZone(zone);

        verify(pdnsService).createZone(DomainZone.of("nulldns.top"));
    }

    @Test
    @DisplayName("단계18: checkSyncConsistency는 존 Apex SOA/NS를 제외하고 PDNS_ONLY/DB_ONLY/CONTENT_MISMATCH를 탐지한다")
    void checkSyncConsistency_DetectsMismatchesAndExcludesApex() {
        DomainZone zone = DomainZone.of("nulldns.top");
        when(pdnsService.getCachedZones()).thenReturn(Set.of(zone));

        PDNSDto.ZoneRrset apexSoa = new PDNSDto.ZoneRrset();
        apexSoa.setName("nulldns.top.");
        apexSoa.setType("SOA");
        apexSoa.setRecords(List.of(PDNSDto.Record.builder().content("ns1.nulldns.top. hostmaster.nulldns.top. 1 1 1 1 1").build()));

        PDNSDto.ZoneRrset pdnsOnly = new PDNSDto.ZoneRrset();
        pdnsOnly.setName("onlypdns.nulldns.top.");
        pdnsOnly.setType("A");
        pdnsOnly.setTtl(3600);
        pdnsOnly.setRecords(List.of(PDNSDto.Record.builder().content("1.1.1.1").build()));

        PDNSDto.ZoneRrset mismatch = new PDNSDto.ZoneRrset();
        mismatch.setName("diff.nulldns.top.");
        mismatch.setType("A");
        mismatch.setTtl(3600);
        mismatch.setRecords(List.of(PDNSDto.Record.builder().content("2.2.2.2").build()));

        when(pdnsService.getZoneRrsets(zone)).thenReturn(List.of(apexSoa, pdnsOnly, mismatch));

        User owner = User.builder().id(1L).providerId("gh-1").build();
        UserDomain diffDomain = UserDomain.builder().id(10L).user(owner).label("diff").zone("nulldns.top").status(Status.ACTIVE).build();
        UserDomain dbOnlyDomain = UserDomain.builder().id(11L).user(owner).label("onlydb").zone("nulldns.top").status(Status.ACTIVE).build();
        when(userDomainService.getDomainsByZone(zone)).thenReturn(List.of(diffDomain, dbOnlyDomain));

        DomainRecord diffRec = DomainRecord.builder().id(100L).userDomain(diffDomain).recordType(RecordType.A).content("9.9.9.9").status(Status.ACTIVE).build();
        DomainRecord dbOnlyRec = DomainRecord.builder().id(101L).userDomain(dbOnlyDomain).recordType(RecordType.TXT).content("\"hello\"").status(Status.ACTIVE).build();
        when(domainRecordRepository.findByUserDomainIdIn(List.of(10L, 11L))).thenReturn(List.of(diffRec, dbOnlyRec));

        AdminSyncDto.SyncReport report = adminService.checkSyncConsistency();

        assertThat(report.getCheckedZones()).isEqualTo(1);
        assertThat(report.getPdnsOnlyCount()).isEqualTo(1);
        assertThat(report.getDbOnlyCount()).isEqualTo(1);
        assertThat(report.getContentMismatchCount()).isEqualTo(1);
        assertThat(report.getItems()).hasSize(3);
        assertThat(report.getItems().stream().filter(i -> "DB_ONLY".equals(i.getMismatchType())).findFirst().orElseThrow().getOwnerId())
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("단계18: importPdnsRecordsToDb는 PDNS 전용 레코드를 관리자 계정으로 DB에 귀속한다")
    void importPdnsRecordsToDb_CreatesDomainAndRecordUnderAdmin() {
        User admin = User.builder().id(99L).status(UserStatus.ACTIVE).build();
        FullDomain fd = FullDomain.of("orphan", "nulldns.top");
        UserDomain createdDomain = UserDomain.builder().id(50L).user(admin).label("orphan").zone("nulldns.top").status(Status.ACTIVE).build();

        when(pdnsService.getCachedZones()).thenReturn(Set.of(DomainZone.of("nulldns.top")));
        when(userService.getUserById(99L)).thenReturn(admin);
        when(lockService.lock("pdns:orphan.nulldns.top")).thenReturn("tok");
        when(userDomainService.getUserDomain(fd)).thenReturn(Optional.empty());
        when(userDomainService.createUserDomain(eq(admin), eq(fd), any(LocalDate.class), eq(Status.ACTIVE))).thenReturn(createdDomain);
        when(domainRecordService.getRecord(createdDomain, RecordType.A)).thenReturn(Optional.empty());

        AdminSyncDto.SyncActionItem item = new AdminSyncDto.SyncActionItem("orphan.nulldns.top", "A", "1.2.3.4", 3600, null, null);
        AdminSyncDto.SyncActionResult result = adminService.importPdnsRecordsToDb(99L, List.of(item));

        assertThat(result.getSucceeded()).isEqualTo(1);
        assertThat(result.getFailed()).isEqualTo(0);
        verify(domainRecordService).createRecord(createdDomain, RecordType.A, "1.2.3.4", 3600, Status.ACTIVE);
        verify(lockService).unlock("pdns:orphan.nulldns.top", "tok");
    }

    @Test
    @DisplayName("단계18: recreateDbRecordsInPdns는 claimByAdmin=true 시 관리자로 소유권 귀속 후 PowerDNS에 재등록한다")
    void recreateDbRecordsInPdns_AppliesToPdnsAndActivates() {
        User admin = User.builder().id(99L).status(UserStatus.ACTIVE).build();
        UserDomain domain = UserDomain.builder().id(60L).label("dbonly").zone("nulldns.top").status(Status.ADD_PENDING).build();
        DomainRecord record = DomainRecord.builder().id(600L).userDomain(domain).recordType(RecordType.A).content("3.3.3.3").status(Status.ADD_PENDING).build();

        when(userService.getUserById(99L)).thenReturn(admin);
        when(domainRecordRepository.findById(600L)).thenReturn(Optional.of(record));
        when(lockService.lock("pdns:dbonly.nulldns.top")).thenReturn("tok");
        when(pdnsService.replaceDomainRecordsInPDNS(List.of(record))).thenReturn(List.of(record));

        AdminSyncDto.SyncActionItem item = new AdminSyncDto.SyncActionItem("dbonly.nulldns.top", "A", null, null, 60L, 600L);
        AdminSyncDto.SyncActionResult result = adminService.recreateDbRecordsInPdns(99L, true, List.of(item));

        assertThat(result.getSucceeded()).isEqualTo(1);
        verify(userDomainService).transferOwnership(FullDomain.of("dbonly", "nulldns.top"), admin);
        verify(domainRecordService).setStatusActive(List.of(record));
        verify(userDomainService).setStatusActive(domain);
        verify(lockService).unlock("pdns:dbonly.nulldns.top", "tok");
    }

    @Test
    @DisplayName("단계18: deletePdnsOnlyRecords는 PowerDNS 전용 레코드를 도메인 락 안에서 직접 삭제한다")
    void deletePdnsOnlyRecords_DeletesFromPdnsWithDomainLock() {
        when(pdnsService.getCachedZones()).thenReturn(Set.of(DomainZone.of("nulldns.top")));
        when(lockService.lock("pdns:ghost.nulldns.top")).thenReturn("tok");

        AdminSyncDto.SyncActionItem item = new AdminSyncDto.SyncActionItem("ghost.nulldns.top", "A", "1.1.1.1", 3600, null, null);
        AdminSyncDto.SyncActionResult result = adminService.deletePdnsOnlyRecords(List.of(item));

        assertThat(result.getSucceeded()).isEqualTo(1);
        verify(pdnsService).deleteRrsetFromPDNS(FullDomain.of("ghost", "nulldns.top"), RecordType.A);
        verify(lockService).unlock("pdns:ghost.nulldns.top", "tok");
    }

    @Test
    @DisplayName("단계18: deleteDbOnlyRecords는 레코드 삭제 후 남은 레코드가 없으면 UserDomain도 정리한다")
    void deleteDbOnlyRecords_DeletesRecordAndOrphanDomain() {
        UserDomain domain = UserDomain.builder().id(70L).label("stale").zone("nulldns.top").status(Status.ACTIVE).build();
        DomainRecord record = DomainRecord.builder().id(700L).userDomain(domain).recordType(RecordType.A).content("4.4.4.4").status(Status.ACTIVE).build();

        when(domainRecordRepository.findById(700L)).thenReturn(Optional.of(record));
        when(lockService.lock("pdns:stale.nulldns.top")).thenReturn("tok");
        when(domainRecordService.getRecordsByDomain(domain)).thenReturn(List.of());

        AdminSyncDto.SyncActionItem item = new AdminSyncDto.SyncActionItem("stale.nulldns.top", "A", null, null, 70L, 700L);
        AdminSyncDto.SyncActionResult result = adminService.deleteDbOnlyRecords(List.of(item));

        assertThat(result.getSucceeded()).isEqualTo(1);
        verify(domainRecordService).deleteRecords(List.of(record));
        verify(userDomainService).deleteUserDomain(domain);
        verify(lockService).unlock("pdns:stale.nulldns.top", "tok");
    }

    @Test
    @DisplayName("updateRecordTtl: TTL 범위(60~86400) 벗어나면 락 획득 없이 IllegalArgumentException 발생")
    void updateRecordTtl_OutOfRange_ThrowsIllegalArgumentWithoutLock() {
        assertThatThrownBy(() -> adminService.updateRecordTtl(10L, 100L, 59))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("60");
        assertThatThrownBy(() -> adminService.updateRecordTtl(10L, 100L, 86401))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("86400");

        verify(lockService, never()).lock(anyString());
        verify(domainRecordService, never()).updateTtl(any(), any(Integer.class));
    }

    @Test
    @DisplayName("updateRecordTtl: 도메인 락 안에서 소유 레코드 검증 후 DB TTL 변경 및 PowerDNS 동기화를 수행한다")
    void updateRecordTtl_Valid_UpdatesDbAndSyncsPdnsUnderDomainLock() {
        User owner = createUser(1L, "gh-100");
        UserDomain domain = createDomain(10L, owner, "Api", "NullDNS.Top", Status.ACTIVE);
        DomainRecord record = createRecord(100L, domain, RecordType.A, "1.2.3.4", Status.ACTIVE);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain);
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("ttl-lock");
        when(domainRecordService.getRecordById(100L)).thenReturn(Optional.of(record));

        adminService.updateRecordTtl(10L, 100L, 300);

        InOrder order = inOrder(lockService, domainRecordService, pdnsService);
        order.verify(lockService).lock("pdns:api.nulldns.top");
        order.verify(domainRecordService).updateTtl(record, 300);
        order.verify(pdnsService).syncRecordTtlInPDNS(record);
        order.verify(lockService).unlock("pdns:api.nulldns.top", "ttl-lock");
    }

    @Test
    @DisplayName("updateRecordTtl: record가 요청한 domainId 소속이 아니면 IllegalArgumentException 발생 및 락 해제")
    void updateRecordTtl_RecordNotBelongingToDomain_ThrowsAndUnlocks() {
        User owner = createUser(1L, "gh-100");
        UserDomain domain10 = createDomain(10L, owner, "api", "nulldns.top", Status.ACTIVE);
        UserDomain domain20 = createDomain(20L, owner, "other", "nulldns.top", Status.ACTIVE);
        DomainRecord recordOfOther = createRecord(200L, domain20, RecordType.A, "1.2.3.4", Status.ACTIVE);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain10);
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("ttl-lock");
        when(domainRecordService.getRecordById(200L)).thenReturn(Optional.of(recordOfOther));

        assertThatThrownBy(() -> adminService.updateRecordTtl(10L, 200L, 300))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("도메인에 속하지 않는");

        verify(domainRecordService, never()).updateTtl(any(), any(Integer.class));
        verify(pdnsService, never()).syncRecordTtlInPDNS(any());
        verify(lockService).unlock("pdns:api.nulldns.top", "ttl-lock");
    }

    @Test
    @DisplayName("updateRecordTtl: PowerDNS 동기화 실패 시 DB TTL을 이전 값으로 원복하고 예외를 전파한다")
    void updateRecordTtl_PdnsSyncFailure_RollsBackDbTtlAndRethrows() {
        User owner = createUser(1L, "gh-100");
        UserDomain domain = createDomain(10L, owner, "api", "nulldns.top", Status.ACTIVE);
        DomainRecord record = createRecord(100L, domain, RecordType.A, "1.2.3.4", Status.ACTIVE);

        when(userDomainService.getUserDomainById(10L)).thenReturn(domain);
        when(lockService.lock("pdns:api.nulldns.top")).thenReturn("ttl-lock");
        when(domainRecordService.getRecordById(100L)).thenReturn(Optional.of(record));
        org.mockito.Mockito.doThrow(new IllegalStateException("PowerDNS 레코드 TTL 동기화에 실패했습니다."))
                .when(pdnsService).syncRecordTtlInPDNS(record);

        assertThatThrownBy(() -> adminService.updateRecordTtl(10L, 100L, 300))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TTL 동기화");

        InOrder order = inOrder(domainRecordService, pdnsService, lockService);
        order.verify(domainRecordService).updateTtl(record, 300);
        order.verify(pdnsService).syncRecordTtlInPDNS(record);
        order.verify(domainRecordService).updateTtl(record, 3600);
        order.verify(lockService).unlock("pdns:api.nulldns.top", "ttl-lock");
    }

    @Test
    @DisplayName("searchUsersPaged: Page<User>를 isAdmin과 배치 조회된 ownedDomainCount 포함 Page<AdminUserDto>로 변환한다")
    void searchUsersPaged_MapsAdminFlagAndBatchDomainCounts() {
        User u1 = createUser(1L, "admin-gh");
        User u2 = createUser(2L, "normal-gh");
        Pageable pageable = PageRequest.of(0, 10);
        when(userService.searchUsersPaged("gh", "ALL", "ALL", "ALL", 0, 10, "createdAt,desc"))
                .thenReturn(new PageImpl<>(List.of(u1, u2), pageable, 2));
        when(userDomainService.getOwnedDomainCountsByUserIds(List.of(1L, 2L)))
                .thenReturn(Map.of(1L, 5L));
        when(userService.isAdmin(1L)).thenReturn(true);
        when(userService.isAdmin(2L)).thenReturn(false);

        Page<top.nulldns.subdns.dto.AdminUserDto> result = adminService.searchUsersPaged(
                "gh", "ALL", "ALL", "ALL", 0, 10, "createdAt,desc");

        assertThat(result.getContent()).hasSize(2);
        assertThat(result.getContent().get(0).isAdmin()).isTrue();
        assertThat(result.getContent().get(0).ownedDomainCount()).isEqualTo(5L);
        assertThat(result.getContent().get(1).isAdmin()).isFalse();
        assertThat(result.getContent().get(1).ownedDomainCount()).isEqualTo(0L);
    }

    @Test
    @DisplayName("searchDomainsPaged(v2): 레코드 목록(records), 소유자 정보(provider/ownerStatus/ownerDomainCount), zone/createdAt 매핑 검증")
    void searchDomainsPaged_V2_PopulatesOwnerInfoAndRecordItems() {
        User owner = createUser(1L, "gh-100");
        UserDomain d1 = createDomain(10L, owner, "homelab", "nulldns.top", Status.ACTIVE);
        DomainRecord r1 = DomainRecord.builder()
                .id(101L).userDomain(d1).recordType(RecordType.A).content("203.0.113.11").ttl(300).status(Status.ACTIVE).build();
        DomainRecord r2 = DomainRecord.builder()
                .id(102L).userDomain(d1).recordType(RecordType.AAAA).content("2001:db8::11").ttl(600).status(Status.ACTIVE).build();

        Pageable pageable = PageRequest.of(0, 8);
        when(userDomainService.searchDomainsAdmin("home", "ALL", "ALL", "ALL", null, 0, 8, "expiryDate,asc"))
                .thenReturn(new PageImpl<>(List.of(d1), pageable, 1));
        when(domainRecordRepository.findByUserDomainIdIn(List.of(10L))).thenReturn(List.of(r1, r2));
        when(userDomainService.getOwnedDomainCountsByUserIds(List.of(1L))).thenReturn(Map.of(1L, 3L));

        Page<AdminDomainDto> result = adminService.searchDomainsPaged("home", "ALL", "ALL", "ALL", null, 0, 8, "expiryDate,asc");

        assertThat(result.getContent()).hasSize(1);
        AdminDomainDto dto = result.getContent().get(0);
        assertThat(dto.provider()).isEqualTo("GITHUB");
        assertThat(dto.ownerStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(dto.ownerDomainCount()).isEqualTo(3L);
        assertThat(dto.zone()).isEqualTo("nulldns.top");
        assertThat(dto.records()).hasSize(2);
        assertThat(dto.records().get(0).id()).isEqualTo(101L);
        assertThat(dto.records().get(0).recordType()).isEqualTo("A");
        assertThat(dto.records().get(0).ttl()).isEqualTo(300);
        assertThat(dto.recordType()).isEqualTo("A, AAAA");
    }

    @Test
    @DisplayName("getDomainCounts: ownerId 기준 빠른 상태별 도메인 건수를 위임 반환한다")
    void getDomainCounts_DelegatesToUserDomainService() {
        Map<String, Long> expected = Map.of("all", 5L, "active", 3L, "soon30", 1L, "pending", 1L, "expired", 1L);
        when(userDomainService.getDomainQuickCounts(1L)).thenReturn(expected);

        Map<String, Long> actual = adminService.getDomainCounts(1L);

        assertThat(actual).isEqualTo(expected);
    }
}
