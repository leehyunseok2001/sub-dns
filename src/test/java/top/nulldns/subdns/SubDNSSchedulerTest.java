package top.nulldns.subdns;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.redis.connection.ReactiveRedisConnectionFactory;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.DomainRecordRepository;
import top.nulldns.subdns.repository.UserDomainRepository;
import top.nulldns.subdns.repository.UserRepository;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.facade.PDNSService;
import top.nulldns.subdns.service.infra.LockService;
import top.nulldns.subdns.service.infra.StatusRegistryService;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:testdb_scheduler;DB_CLOSE_DELAY=-1;MODE=MariaDB",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false",
        "pdns.url=http://127.0.0.1:1/api/v1/servers/localhost/",
        "pdns.api-key=test-api-key",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.data.redis.RedisReactiveAutoConfiguration"
})
class SubDNSSchedulerTest {

    @MockitoBean
    private RedisConnectionFactory redisConnectionFactory;

    @MockitoBean
    private ReactiveRedisConnectionFactory reactiveRedisConnectionFactory;

    @MockitoBean
    private RedisTemplate<String, Object> redisTemplate;

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @MockitoBean
    private RedisMessageListenerContainer redisMessageListenerContainer;

    @MockitoBean
    private LockService lockService;

    @MockitoBean
    private StatusRegistryService statusRegistryService;

    @MockitoBean
    private ClientRegistrationRepository clientRegistrationRepository;

    @Autowired
    private SubDNSScheduler subDNSScheduler;

    @Autowired
    private PDNSService pdnsService;

    @Autowired
    private DomainRecordRepository domainRecordRepository;

    @Autowired
    private UserDomainRepository userDomainRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private EntityManager entityManager;

    @Test
    @DisplayName("Issue 2: OSIV=false 비트랜잭션 환경에서 Repository 조회 후 영속성 컨텍스트 밖에서 userDomain 접근 시 LazyInitializationException이 발생하지 않는다")
    void repositoryQueries_OutsideTransaction_NoLazyInitializationException() {
        // given: 별도 트랜잭션에서 데이터 저장 및 커밋
        Long[] ids = transactionTemplate.execute(status -> {
            User user = userRepository.save(User.builder()
                    .provider("GITHUB")
                    .providerId("lazy_check_user")
                    .status(UserStatus.ACTIVE)
                    .build());
            UserDomain domain = userDomainRepository.save(UserDomain.builder()
                    .user(user)
                    .label("lazycheck")
                    .zone("nulldns.top")
                    .expiryDate(LocalDate.now().plusMonths(6))
                    .status(Status.ACTIVE)
                    .build());
            domainRecordRepository.save(DomainRecord.builder()
                    .userDomain(domain)
                    .recordType(RecordType.A)
                    .content("1.2.3.4")
                    .ttl(3600)
                    .status(Status.ADD_PENDING)
                    .build());
            return new Long[]{user.getId(), domain.getId()};
        });

        try {
            User detachedUser = User.builder().id(ids[0]).build();
            UserDomain detachedDomain = UserDomain.builder().id(ids[1]).build();

            // when: 트랜잭션 밖에서 조회 후 lazy 연관관계 접근
            List<DomainRecord> byStatus = domainRecordRepository.findByStatus(Status.ADD_PENDING);
            List<DomainRecord> byDomain = domainRecordRepository.findByUserDomain(detachedDomain);
            List<DomainRecord> byLabelZone = domainRecordRepository
                    .findByUserDomain_LabelAndUserDomain_Zone("lazycheck", "nulldns.top");
            Optional<DomainRecord> byUserAndRecord = domainRecordRepository
                    .findByUserAndLabelAndZoneAndRecordType(detachedUser, "lazycheck", "nulldns.top", RecordType.A);

            // then: LazyInitializationException 없이 fullDomain/status 접근 성공
            assertThat(byStatus).isNotEmpty();
            assertThat(byStatus.get(0).getUserDomain().toFullDomain().value()).isEqualTo("lazycheck.nulldns.top");

            assertThat(byDomain).hasSize(1);
            assertThat(byDomain.get(0).getUserDomain().toFullDomain().value()).isEqualTo("lazycheck.nulldns.top");

            assertThat(byLabelZone).hasSize(1);
            assertThat(byLabelZone.get(0).getUserDomain().toFullDomain().value()).isEqualTo("lazycheck.nulldns.top");

            assertThat(byUserAndRecord).isPresent();
            assertThat(byUserAndRecord.get().getUserDomain().toFullDomain().value()).isEqualTo("lazycheck.nulldns.top");
        } finally {
            transactionTemplate.executeWithoutResult(status -> {
                domainRecordRepository.deleteAll();
                userDomainRepository.deleteAll();
                userRepository.deleteAll();
            });
        }
    }

    @Test
    @DisplayName("Issue 2 & 3: 비트랜잭션 SubDNSScheduler.pendingDomain() 실행 시 LazyInitializationException 없이 ADD_PENDING 및 고아 DELETE_PENDING 도메인을 처리한다")
    void pendingDomain_Integration_NoLazyExceptionAndCleansOrphanDeletePending() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://mock-pdns:8081/api/v1/servers/localhost/");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        Object originalRestClient = ReflectionTestUtils.getField(pdnsService, "restClient");
        Object originalZones = ReflectionTestUtils.getField(pdnsService, "cachedZones");

        ReflectionTestUtils.setField(pdnsService, "restClient", builder.build());
        ReflectionTestUtils.setField(pdnsService, "cachedZones",
                Set.of(DomainZone.of("nulldns.top")));

        given(lockService.lock(anyString())).willReturn("lock-token");

        try {
            // 1) ADD_PENDING 레코드와 고아 DELETE_PENDING 도메인 저장
            transactionTemplate.executeWithoutResult(status -> {
                User user = userRepository.save(User.builder()
                        .provider("GITHUB")
                        .providerId("sched_int_user")
                        .status(UserStatus.ACTIVE)
                        .build());
                UserDomain addDomain = userDomainRepository.save(UserDomain.builder()
                        .user(user)
                        .label("schedadd")
                        .zone("nulldns.top")
                        .expiryDate(LocalDate.now().plusMonths(6))
                        .status(Status.ADD_PENDING)
                        .build());
                domainRecordRepository.save(DomainRecord.builder()
                        .userDomain(addDomain)
                        .recordType(RecordType.A)
                        .content("9.9.9.9")
                        .ttl(3600)
                        .status(Status.ADD_PENDING)
                        .build());

                // 레코드 없는 고아 DELETE_PENDING 도메인
                userDomainRepository.save(UserDomain.builder()
                        .user(user)
                        .label("schedorphan")
                        .zone("nulldns.top")
                        .expiryDate(LocalDate.now().plusMonths(6))
                        .status(Status.DELETE_PENDING)
                        .build());
            });

            // 2) ADD_PENDING 회차(idx=0) 실행
            given(statusRegistryService.getStatus("scheduler:statusIdx")).willReturn("0");
            mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                    .andExpect(method(HttpMethod.PATCH))
                    .andRespond(withStatus(HttpStatus.NO_CONTENT));
            mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                    .andExpect(method(HttpMethod.PUT))
                    .andRespond(withStatus(HttpStatus.OK));

            subDNSScheduler.pendingDomain();

            List<DomainRecord> activeRecords = domainRecordRepository.findByUserDomain_LabelAndUserDomain_Zone("schedadd", "nulldns.top");
            assertThat(activeRecords).hasSize(1);
            assertThat(activeRecords.get(0).getStatus()).isEqualTo(Status.ACTIVE);
            assertThat(userDomainRepository.findByLabelAndZone("schedadd", "nulldns.top"))
                    .get().extracting(UserDomain::getStatus).isEqualTo(Status.ACTIVE);

            // 3) DELETE_PENDING 회차(idx=2) 실행 -> 고아 DELETE_PENDING 도메인 정리 검증
            given(statusRegistryService.getStatus("scheduler:statusIdx")).willReturn("2");
            subDNSScheduler.pendingDomain();

            assertThat(userDomainRepository.findByLabelAndZone("schedorphan", "nulldns.top")).isEmpty();
            mockServer.verify();
        } finally {
            ReflectionTestUtils.setField(pdnsService, "restClient", originalRestClient);
            ReflectionTestUtils.setField(pdnsService, "cachedZones", originalZones);
            transactionTemplate.executeWithoutResult(status -> {
                domainRecordRepository.deleteAll();
                userDomainRepository.deleteAll();
                userRepository.deleteAll();
            });
        }
    }

    @Test
    @DisplayName("Issue 5: @Transactional 컨텍스트 내에서 PDNSService.deleteUserDomains() 호출 후 flush 시 Hibernate cascade 충돌이 발생하지 않는다")
    void deleteUserDomains_InsideTransactionalContext_CascadeSafe() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://mock-pdns:8081/api/v1/servers/localhost/");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        Object originalRestClient = ReflectionTestUtils.getField(pdnsService, "restClient");
        ReflectionTestUtils.setField(pdnsService, "restClient", builder.build());

        try {
            Long domainId = transactionTemplate.execute(status -> {
                User user = userRepository.save(User.builder()
                        .provider("GITHUB")
                        .providerId("tx_cascade_user")
                        .status(UserStatus.ACTIVE)
                        .build());
                UserDomain domain = userDomainRepository.save(UserDomain.builder()
                        .user(user)
                        .label("txcascade")
                        .zone("nulldns.top")
                        .expiryDate(LocalDate.now().plusMonths(6))
                        .status(Status.ACTIVE)
                        .build());
                domainRecordRepository.save(DomainRecord.builder()
                        .userDomain(domain)
                        .recordType(RecordType.A)
                        .content("1.1.1.1")
                        .ttl(3600)
                        .status(Status.ACTIVE)
                        .build());
                return domain.getId();
            });

            mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                    .andExpect(method(HttpMethod.PATCH))
                    .andRespond(withStatus(HttpStatus.NO_CONTENT));
            mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                    .andExpect(method(HttpMethod.PUT))
                    .andRespond(withStatus(HttpStatus.OK));

            transactionTemplate.executeWithoutResult(status -> {
                UserDomain managed = userDomainRepository.findById(domainId).orElseThrow();
                // 지연 컬렉션이 초기화된 상태(AdminService.deleteDomainForce와 유사한 영속성 컨텍스트 상황) 시뮬레이션
                assertThat(managed.getRecords()).hasSize(1);

                List<UserDomain> deleted = pdnsService.deleteUserDomains(List.of(managed));
                assertThat(deleted).hasSize(1);

                entityManager.flush();
                entityManager.clear();
            });

            assertThat(userDomainRepository.findById(domainId)).isEmpty();
            assertThat(domainRecordRepository.findByUserDomainIdIn(List.of(domainId))).isEmpty();
            mockServer.verify();
        } finally {
            ReflectionTestUtils.setField(pdnsService, "restClient", originalRestClient);
            transactionTemplate.executeWithoutResult(status -> {
                domainRecordRepository.deleteAll();
                userDomainRepository.deleteAll();
                userRepository.deleteAll();
            });
        }
    }

    @Nested
    class UnitTests {

        @Test
        @DisplayName("Issue 3: pendingDomain(DELETE_PENDING)은 고아 DELETE_PENDING 도메인도 도메인 락을 잡고 정리한다")
        void pendingDomain_WhenDeletePending_CleansUpOrphanDeletePendingDomainsUnderLock() {
            // given
            UserDomainService mockUserDomainService = mock(UserDomainService.class);
            DomainRecordService mockDomainRecordService = mock(DomainRecordService.class);
            PDNSService mockPdnsService = mock(PDNSService.class);
            LockService mockLockService = mock(LockService.class);
            StatusRegistryService mockStatusRegistryService = mock(StatusRegistryService.class);

            SubDNSScheduler scheduler = new SubDNSScheduler(
                    mockUserDomainService,
                    mockDomainRecordService,
                    mockPdnsService,
                    mockLockService,
                    mockStatusRegistryService
            );

            UserDomain orphan = UserDomain.builder()
                    .id(10L)
                    .label("orphan")
                    .zone("nulldns.top")
                    .status(Status.DELETE_PENDING)
                    .build();

            given(mockLockService.lock("scheduler:pending")).willReturn("sched-lock");
            given(mockStatusRegistryService.getStatus("scheduler:statusIdx")).willReturn("2"); // DELETE_PENDING
            given(mockDomainRecordService.getRecordsByStatus(Status.DELETE_PENDING)).willReturn(List.of());
            given(mockUserDomainService.getDomainsByStatus(Status.DELETE_PENDING)).willReturn(List.of(orphan));
            given(mockLockService.lock("pdns:orphan.nulldns.top")).willReturn("domain-lock");

            // when
            scheduler.pendingDomain();

            // then
            verify(mockPdnsService).deleteUserDomains(List.of(orphan));
            verify(mockLockService).unlock("pdns:orphan.nulldns.top", "domain-lock");
            verify(mockLockService).unlock("scheduler:pending", "sched-lock");
        }

        @Test
        @DisplayName("Issue 3: pendingDomain(DELETE_PENDING)에서 도메인 락 획득 실패 시 해당 도메인은 스킵한다")
        void pendingDomain_WhenDeletePendingLockBusy_SkipsLockedDomain() {
            // given
            UserDomainService mockUserDomainService = mock(UserDomainService.class);
            DomainRecordService mockDomainRecordService = mock(DomainRecordService.class);
            PDNSService mockPdnsService = mock(PDNSService.class);
            LockService mockLockService = mock(LockService.class);
            StatusRegistryService mockStatusRegistryService = mock(StatusRegistryService.class);

            SubDNSScheduler scheduler = new SubDNSScheduler(
                    mockUserDomainService,
                    mockDomainRecordService,
                    mockPdnsService,
                    mockLockService,
                    mockStatusRegistryService
            );

            UserDomain busy = UserDomain.builder()
                    .id(11L)
                    .label("busy")
                    .zone("nulldns.top")
                    .status(Status.DELETE_PENDING)
                    .build();

            given(mockLockService.lock("scheduler:pending")).willReturn("sched-lock");
            given(mockStatusRegistryService.getStatus("scheduler:statusIdx")).willReturn("2");
            given(mockDomainRecordService.getRecordsByStatus(Status.DELETE_PENDING)).willReturn(List.of());
            given(mockUserDomainService.getDomainsByStatus(Status.DELETE_PENDING)).willReturn(List.of(busy));
            given(mockLockService.lock("pdns:busy.nulldns.top")).willThrow(new ConcurrencyFailureException("locked"));

            // when
            scheduler.pendingDomain();

            // then
            verify(mockPdnsService, never()).deleteUserDomains(any());
            verify(mockLockService).unlock("scheduler:pending", "sched-lock");
        }

        @Test
        @DisplayName("pendingDomain(ADD_PENDING) 회차에서는 DELETE_PENDING 고아 도메인 조회를 수행하지 않는다")
        void pendingDomain_WhenAddPending_DoesNotQueryDeletePendingDomains() {
            // given
            UserDomainService mockUserDomainService = mock(UserDomainService.class);
            DomainRecordService mockDomainRecordService = mock(DomainRecordService.class);
            PDNSService mockPdnsService = mock(PDNSService.class);
            LockService mockLockService = mock(LockService.class);
            StatusRegistryService mockStatusRegistryService = mock(StatusRegistryService.class);

            SubDNSScheduler scheduler = new SubDNSScheduler(
                    mockUserDomainService,
                    mockDomainRecordService,
                    mockPdnsService,
                    mockLockService,
                    mockStatusRegistryService
            );

            given(mockLockService.lock("scheduler:pending")).willReturn("sched-lock");
            given(mockStatusRegistryService.getStatus("scheduler:statusIdx")).willReturn("0"); // ADD_PENDING
            given(mockDomainRecordService.getRecordsByStatus(Status.ADD_PENDING)).willReturn(List.of());
            given(mockUserDomainService.getDomainsByStatus(Status.ADD_PENDING)).willReturn(List.of());

            // when
            scheduler.pendingDomain();

            // then
            verify(mockUserDomainService, never()).getDomainsByStatus(Status.DELETE_PENDING);
            verify(mockLockService).unlock("scheduler:pending", "sched-lock");
        }

        @Test
        @DisplayName("pendingDomain: STATUS_IDX가 범위 초과이거나 비숫자여도 0으로 복구하고 다음 인덱스 설정 및 락 해제를 보장한다")
        void pendingDomain_WhenStatusIdxOutOfRangeOrCorrupt_RecoversAndUnlocks() {
            UserDomainService mockUserDomainService = mock(UserDomainService.class);
            DomainRecordService mockDomainRecordService = mock(DomainRecordService.class);
            PDNSService mockPdnsService = mock(PDNSService.class);
            LockService mockLockService = mock(LockService.class);
            StatusRegistryService mockStatusRegistryService = mock(StatusRegistryService.class);

            SubDNSScheduler scheduler = new SubDNSScheduler(
                    mockUserDomainService,
                    mockDomainRecordService,
                    mockPdnsService,
                    mockLockService,
                    mockStatusRegistryService
            );

            given(mockLockService.lock("scheduler:pending")).willReturn("sched-lock");
            given(mockStatusRegistryService.getStatus("scheduler:statusIdx")).willReturn("99");
            given(mockDomainRecordService.getRecordsByStatus(Status.ADD_PENDING)).willReturn(List.of());
            given(mockUserDomainService.getDomainsByStatus(Status.ADD_PENDING)).willReturn(List.of());

            scheduler.pendingDomain();

            verify(mockStatusRegistryService).setStatus("scheduler:statusIdx", "1");
            verify(mockLockService).unlock("scheduler:pending", "sched-lock");
        }

        @Test
        @DisplayName("pendingDomain: statusRegistryService 조회·갱신 예외가 발생해도 스케줄러 락을 반드시 해제한다")
        void pendingDomain_WhenStatusRegistryThrows_StillUnlocksSchedulerLock() {
            UserDomainService mockUserDomainService = mock(UserDomainService.class);
            DomainRecordService mockDomainRecordService = mock(DomainRecordService.class);
            PDNSService mockPdnsService = mock(PDNSService.class);
            LockService mockLockService = mock(LockService.class);
            StatusRegistryService mockStatusRegistryService = mock(StatusRegistryService.class);

            SubDNSScheduler scheduler = new SubDNSScheduler(
                    mockUserDomainService,
                    mockDomainRecordService,
                    mockPdnsService,
                    mockLockService,
                    mockStatusRegistryService
            );

            given(mockLockService.lock("scheduler:pending")).willReturn("sched-lock");
            given(mockStatusRegistryService.getStatus("scheduler:statusIdx"))
                    .willThrow(new RuntimeException("redis down"));
            doThrow(new RuntimeException("redis down"))
                    .when(mockStatusRegistryService).setStatus(anyString(), anyString());

            org.assertj.core.api.Assertions.assertThatThrownBy(scheduler::pendingDomain)
                    .isInstanceOf(RuntimeException.class);

            verify(mockLockService).unlock("scheduler:pending", "sched-lock");
        }

        @Test
        @DisplayName("pendingDomain(ADD_PENDING): 레코드가 없는 고아 ADD_PENDING 도메인만 락을 잡고 정리한다")
        void pendingDomain_WhenAddPending_CleansOrphanDomainWithoutRecords() {
            UserDomainService mockUserDomainService = mock(UserDomainService.class);
            DomainRecordService mockDomainRecordService = mock(DomainRecordService.class);
            PDNSService mockPdnsService = mock(PDNSService.class);
            LockService mockLockService = mock(LockService.class);
            StatusRegistryService mockStatusRegistryService = mock(StatusRegistryService.class);

            SubDNSScheduler scheduler = new SubDNSScheduler(
                    mockUserDomainService,
                    mockDomainRecordService,
                    mockPdnsService,
                    mockLockService,
                    mockStatusRegistryService
            );

            UserDomain orphan = UserDomain.builder()
                    .id(10L)
                    .label("Orphan")
                    .zone("NullDNS.Top")
                    .status(Status.ADD_PENDING)
                    .build();
            UserDomain withRecord = UserDomain.builder()
                    .id(11L)
                    .label("valid")
                    .zone("nulldns.top")
                    .status(Status.ADD_PENDING)
                    .build();

            given(mockLockService.lock("scheduler:pending")).willReturn("sched-lock");
            given(mockStatusRegistryService.getStatus("scheduler:statusIdx")).willReturn("0");
            given(mockDomainRecordService.getRecordsByStatus(Status.ADD_PENDING)).willReturn(List.of());
            given(mockUserDomainService.getDomainsByStatus(Status.ADD_PENDING)).willReturn(List.of(orphan, withRecord));
            given(mockLockService.lock("pdns:orphan.nulldns.top")).willReturn("lock-10");
            given(mockLockService.lock("pdns:valid.nulldns.top")).willReturn("lock-11");
            given(mockUserDomainService.getUserDomainById(10L)).willReturn(orphan);
            given(mockUserDomainService.getUserDomainById(11L)).willReturn(withRecord);
            given(mockDomainRecordService.getRecordsByDomain(orphan)).willReturn(List.of());
            given(mockDomainRecordService.getRecordsByDomain(withRecord))
                    .willReturn(List.of(DomainRecord.builder().id(100L).userDomain(withRecord).recordType(RecordType.A).build()));

            scheduler.pendingDomain();

            verify(mockUserDomainService).deleteUserDomain(orphan);
            verify(mockUserDomainService, never()).deleteUserDomain(withRecord);
            verify(mockLockService).unlock("pdns:orphan.nulldns.top", "lock-10");
            verify(mockLockService).unlock("pdns:valid.nulldns.top", "lock-11");
            verify(mockLockService).unlock("scheduler:pending", "sched-lock");
        }

        @Test
        @DisplayName("deleteExpiryDomain: 앞 소배치가 전부 락 경합으로 스킵되어도 키셋 커서로 다음 배치를 이어서 처리한다")
        void deleteExpiryDomain_CursorPaginationContinuesWhenFirstBatchAllLocked() {
            UserDomainService mockUserDomainService = mock(UserDomainService.class);
            DomainRecordService mockDomainRecordService = mock(DomainRecordService.class);
            PDNSService mockPdnsService = mock(PDNSService.class);
            LockService mockLockService = mock(LockService.class);
            StatusRegistryService mockStatusRegistryService = mock(StatusRegistryService.class);

            SubDNSScheduler scheduler = new SubDNSScheduler(
                    mockUserDomainService,
                    mockDomainRecordService,
                    mockPdnsService,
                    mockLockService,
                    mockStatusRegistryService
            );

            UserDomain d1 = UserDomain.builder().id(1L).label("busy1").zone("nulldns.top").status(Status.ACTIVE).build();
            UserDomain d2 = UserDomain.builder().id(2L).label("busy2").zone("nulldns.top").status(Status.ACTIVE).build();
            UserDomain d3 = UserDomain.builder().id(3L).label("free3").zone("nulldns.top").status(Status.ACTIVE).build();

            given(mockLockService.lock("scheduler:expiry")).willReturn("expiry-lock");
            given(mockUserDomainService.getExpiredDomains(any(LocalDate.class), eq(0L), eq(50)))
                    .willReturn(List.of(d1, d2));
            given(mockUserDomainService.getExpiredDomains(any(LocalDate.class), eq(2L), eq(50)))
                    .willReturn(List.of(d3));
            given(mockUserDomainService.getExpiredDomains(any(LocalDate.class), eq(3L), eq(50)))
                    .willReturn(List.of());

            given(mockLockService.lock("pdns:busy1.nulldns.top")).willThrow(new ConcurrencyFailureException("locked"));
            given(mockLockService.lock("pdns:busy2.nulldns.top")).willThrow(new ConcurrencyFailureException("locked"));
            given(mockLockService.lock("pdns:free3.nulldns.top")).willReturn("lock-3");
            given(mockPdnsService.deleteUserDomains(List.of(d3))).willReturn(List.of(d3));

            scheduler.deleteExpiryDomain();

            verify(mockPdnsService).deleteUserDomains(List.of(d3));
            verify(mockLockService).unlock("pdns:free3.nulldns.top", "lock-3");
            verify(mockLockService).unlock("scheduler:expiry", "expiry-lock");
        }

        @Test
        @DisplayName("deleteExpiryDomain: acquireDomainLocks 도중 예외가 발생해도 선획득한 도메인 락을 누수 없이 해제한다")
        void deleteExpiryDomain_ReleasesAcquiredLocksWhenAcquireFailsMidBatch() {
            UserDomainService mockUserDomainService = mock(UserDomainService.class);
            DomainRecordService mockDomainRecordService = mock(DomainRecordService.class);
            PDNSService mockPdnsService = mock(PDNSService.class);
            LockService mockLockService = mock(LockService.class);
            StatusRegistryService mockStatusRegistryService = mock(StatusRegistryService.class);

            SubDNSScheduler scheduler = new SubDNSScheduler(
                    mockUserDomainService,
                    mockDomainRecordService,
                    mockPdnsService,
                    mockLockService,
                    mockStatusRegistryService
            );

            UserDomain valid = UserDomain.builder().id(1L).label("okhost").zone("nulldns.top").status(Status.ACTIVE).build();
            UserDomain invalid = UserDomain.builder().id(2L).label("bad host!").zone("nulldns.top").status(Status.ACTIVE).build();

            given(mockLockService.lock("scheduler:expiry")).willReturn("expiry-lock");
            given(mockUserDomainService.getExpiredDomains(any(LocalDate.class), eq(0L), eq(50)))
                    .willReturn(List.of(valid, invalid));
            given(mockLockService.lock("pdns:okhost.nulldns.top")).willReturn("lock-1");

            scheduler.deleteExpiryDomain();

            verify(mockLockService).unlock("pdns:okhost.nulldns.top", "lock-1");
            verify(mockLockService).unlock("scheduler:expiry", "expiry-lock");
            verify(mockPdnsService, never()).deleteUserDomains(any());
        }
    }
}
