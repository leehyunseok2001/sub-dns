package top.nulldns.subdns.service.facade;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.PdnsProperties;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.InstanceIdProvider;
import top.nulldns.subdns.service.infra.LockService;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PDNSServiceTest {

    @Mock
    private UserService userService;
    @Mock
    private UserDomainService userDomainService;
    @Mock
    private DomainRecordService domainRecordService;
    @Mock
    private CheckAdminService checkAdminService;
    @Mock
    private LockService lockService;
    @Mock
    private PdnsProperties pdnsProperties;
    @Mock
    private ExpirationDomainDateService expirationDomainDateService;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private InstanceIdProvider instanceIdProvider;
    @Mock
    private top.nulldns.subdns.service.domain.DailyMetricService dailyMetricService;

    private PDNSService pdnsService;
    private MockRestServiceServer mockServer;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://mock-pdns:8081/api/v1/servers/localhost/");
        mockServer = MockRestServiceServer.bindTo(builder).build();

        pdnsService = new PDNSService(
                userService,
                userDomainService,
                domainRecordService,
                builder,
                checkAdminService,
                lockService,
                pdnsProperties,
                expirationDomainDateService,
                stringRedisTemplate,
                instanceIdProvider,
                dailyMetricService
        );

        // cachedZones에 "nulldns.top" 주입
        ReflectionTestUtils.setField(pdnsService, "cachedZones", Set.of(DomainZone.of("nulldns.top")));

        // restClient 필드 직접 주입 (MockRestServiceServer 바인딩된 클라이언트)
        ReflectionTestUtils.setField(pdnsService, "restClient", builder.build());

        // 락 모킹 (정상 통과)
        lenient().when(lockService.lock(anyString())).thenReturn("lock-token");
    }

    @Test
    @DisplayName("기존 A 레코드가 있는 상태에서 CNAME 등록 시 PowerDNS 반영에 실패하면, 신규 CNAME은 삭제되고 기존 A 레코드가 원복 복원된다")
    void cnameConflictRollbackTest() {
        // given
        Long userId = 1L;
        String subDomain = "testsub";
        String zone = "nulldns.top";

        User user = User.builder().id(userId).maxDomains(10).build();
        UserDomain userDomain = UserDomain.builder()
                .id(10L)
                .user(user)
                .label(subDomain)
                .zone(zone)
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();

        given(userService.getUserById(userId)).willReturn(user);
        given(checkAdminService.isAdmin(userId)).willReturn(false);

        // 기존에 A 레코드가 존재함
        given(userDomainService.isOwnerOfDomain(user, FullDomain.of(subDomain, zone))).willReturn(true);
        given(userDomainService.getUserDomain(FullDomain.of(subDomain, zone))).willReturn(Optional.of(userDomain));

        // 기존 A 레코드 엔티티
        DomainRecord oldRecord = DomainRecord.builder()
                .id(100L)
                .userDomain(userDomain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        given(domainRecordService.getActiveRecordsByDomain(FullDomain.of(subDomain, zone)))
                .willReturn(List.of(oldRecord), List.of());

        // 신규 CNAME 엔티티
        DomainRecord newCname = DomainRecord.builder()
                .id(200L)
                .userDomain(userDomain)
                .recordType(RecordType.CNAME)
                .content("target.example.com.")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();
        given(domainRecordService.createRecord(eq(userDomain), eq(RecordType.CNAME), any(), anyInt(), eq(Status.ADD_PENDING)))
                .willReturn(newCname);

        // 복원될 A 레코드 엔티티
        DomainRecord restoredRecord = DomainRecord.builder()
                .id(300L)
                .userDomain(userDomain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();
        given(domainRecordService.createRecord(eq(userDomain), eq(RecordType.A), eq("1.2.3.4"), anyInt(), eq(Status.ADD_PENDING)))
                .willReturn(restoredRecord);

        // 1) 기존 A 레코드 삭제 요청 (DELETE) -> 성공 응답
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        // 2) 신규 CNAME 등록 요청 (REPLACE) -> 422 Unprocessable Entity 에러 발생!
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY).body("{\"error\": \"Invalid CNAME\"}"));

        // 3) 실패 후 기존 A 레코드 복원 요청 (REPLACE) -> 성공 응답
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        // when & then
        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of(subDomain, zone), Map.of(RecordType.CNAME, "target.example.com"), userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("PowerDNS 레코드 반영에 실패했습니다.");

        // 검증:
        // 1. 기존 레코드 삭제 호출 확인
        verify(domainRecordService).deleteRecords(List.of(oldRecord));
        // 2. 실패한 신규 CNAME 엔티티 삭제 확인
        verify(domainRecordService).deleteRecords(List.of(newCname));
        // 3. 기존 A 레코드 복원 생성 호출 확인
        verify(domainRecordService).createRecord(eq(userDomain), eq(RecordType.A), eq("1.2.3.4"), eq(3600), eq(Status.ADD_PENDING));
        // 4. 복원된 엔티티 상태 ACTIVE 전환 확인
        verify(domainRecordService).setStatusActive(List.of(restoredRecord));
    }

    @Test
    @DisplayName("기존 A 레코드가 있는 상태에서 CNAME 전환 시 PowerDNS 반영에 성공하면, 기존 A 레코드는 정상 삭제되고 신규 CNAME이 ACTIVE로 확정된다")
    void cnameConflictSuccessTest() {
        // given
        Long userId = 1L;
        String subDomain = "testsub";
        String zone = "nulldns.top";

        User user = User.builder().id(userId).maxDomains(10).build();
        UserDomain userDomain = UserDomain.builder()
                .id(10L)
                .user(user)
                .label(subDomain)
                .zone(zone)
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();

        given(userService.getUserById(userId)).willReturn(user);
        given(checkAdminService.isAdmin(userId)).willReturn(false);

        // 기존에 A 레코드가 존재함
        given(userDomainService.isOwnerOfDomain(user, FullDomain.of(subDomain, zone))).willReturn(true);
        given(userDomainService.getUserDomain(FullDomain.of(subDomain, zone))).willReturn(Optional.of(userDomain));

        // 기존 A 레코드 엔티티
        DomainRecord oldRecord = DomainRecord.builder()
                .id(100L)
                .userDomain(userDomain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        given(domainRecordService.getActiveRecordsByDomain(FullDomain.of(subDomain, zone))).willReturn(List.of(oldRecord));

        // 신규 CNAME 엔티티
        DomainRecord newCname = DomainRecord.builder()
                .id(200L)
                .userDomain(userDomain)
                .recordType(RecordType.CNAME)
                .content("target.example.com.")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();
        given(domainRecordService.createRecord(eq(userDomain), eq(RecordType.CNAME), any(), anyInt(), eq(Status.ADD_PENDING)))
                .willReturn(newCname);

        // 1) 기존 A 레코드 삭제 요청 (DELETE) -> 성공 응답
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        // 2) 신규 CNAME 등록 요청 (REPLACE) -> 성공 응답!
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        // when
        pdnsService.syncRecords(FullDomain.of(subDomain, zone), Map.of(RecordType.CNAME, "target.example.com"), userId);

        // then 검증:
        // 1. 기존 레코드 삭제 호출 확인
        verify(domainRecordService).deleteRecords(List.of(oldRecord));
        // 2. 신규 CNAME 엔티티 ACTIVE 확정 확인
        verify(domainRecordService).setStatusActive(List.of(newCname));
        // 3. 복원 로직은 절대 호출되지 않았어야 함
        verify(domainRecordService, never()).createRecord(eq(userDomain), eq(RecordType.A), any(), anyInt(), any());
    }

    @Test
    @DisplayName("Issue 3: 레코드가 0개인 고아 UserDomain이 존재할 때 타인이 syncRecords 호출 시 isNewDomain=false로 판단해 SecurityException을 던진다")
    void syncRecords_WhenOrphanUserDomainExists_ChecksOwnershipAndThrowsSecurityException() {
        // given
        Long attackerId = 2L;
        User attacker = User.builder().id(attackerId).maxDomains(10).build();
        User owner = User.builder().id(1L).maxDomains(10).build();
        UserDomain orphanDomain = UserDomain.builder()
                .id(55L)
                .user(owner)
                .label("orphan")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();

        given(userService.getUserById(attackerId)).willReturn(attacker);
        given(checkAdminService.isAdmin(attackerId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("orphan", "nulldns.top"))).willReturn(Optional.of(orphanDomain));
        given(userDomainService.isOwnerOfDomain(attacker, FullDomain.of("orphan", "nulldns.top"))).willReturn(false);

        // when & then
        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("orphan", "nulldns.top"), Map.of(RecordType.A, "1.2.3.4"), attackerId))
                .isInstanceOf(SecurityException.class);
        verify(userDomainService, never()).createUserDomain(any(), any(FullDomain.class), any(), any());
    }

    @Test
    @DisplayName("Issue 3: 레코드가 0개인 ADD_PENDING 소유 UserDomain에 syncRecords 성공 시 기존 도메인을 재사용하고 ACTIVE로 복구한다")
    void syncRecords_WhenExistingNonActiveOrphanDomainOwnedByUser_ReusesAndActivatesDomain() {
        // given
        Long userId = 1L;
        User owner = User.builder().id(userId).maxDomains(10).build();
        UserDomain orphanDomain = UserDomain.builder()
                .id(55L)
                .user(owner)
                .label("orphan")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ADD_PENDING)
                .build();

        DomainRecord newA = DomainRecord.builder()
                .id(201L)
                .userDomain(orphanDomain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("orphan", "nulldns.top"))).willReturn(Optional.of(orphanDomain));
        given(domainRecordService.getActiveRecordsByDomain(FullDomain.of("orphan", "nulldns.top"))).willReturn(List.of());
        given(userDomainService.isOwnerOfDomain(owner, FullDomain.of("orphan", "nulldns.top"))).willReturn(true);
        given(domainRecordService.createRecord(eq(orphanDomain), eq(RecordType.A), eq("1.2.3.4"), eq(3600), eq(Status.ADD_PENDING)))
                .willReturn(newA);

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        // when
        pdnsService.syncRecords(FullDomain.of("orphan", "nulldns.top"), Map.of(RecordType.A, "1.2.3.4"), userId);

        // then
        verify(userDomainService, never()).createUserDomain(any(), any(FullDomain.class), any(), any());
        verify(domainRecordService).setStatusActive(List.of(newA));
        verify(userDomainService).setStatusActive(orphanDomain);
    }

    @Test
    @DisplayName("Issue 3: modifyPendingRecords(DELETE_PENDING) 후 해당 UserDomain에 남은 레코드가 0개면 고아 UserDomain도 삭제한다")
    void modifyPendingRecords_DeleteAction_DeletesOrphanUserDomainWhenNoRecordsRemain() {
        // given
        UserDomain domain = UserDomain.builder()
                .id(77L)
                .label("cleanup")
                .zone("nulldns.top")
                .status(Status.DELETE_PENDING)
                .build();
        DomainRecord record = DomainRecord.builder()
                .id(701L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .status(Status.DELETE_PENDING)
                .build();

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        given(domainRecordService.getRecordsByDomain(domain)).willReturn(List.of());

        // when
        pdnsService.modifyPendingRecords(List.of(record), Status.DELETE_PENDING);

        // then
        verify(domainRecordService).deleteRecords(List.of(record));
        verify(userDomainService).deleteUserDomain(domain);
    }

    @Test
    @DisplayName("Issue 3: modifyPendingRecords(DELETE_PENDING) 후 다른 레코드가 남아있으면 UserDomain은 유지한다")
    void modifyPendingRecords_DeleteAction_KeepsUserDomainWhenOtherRecordsRemain() {
        // given
        UserDomain domain = UserDomain.builder()
                .id(78L)
                .label("keep")
                .zone("nulldns.top")
                .status(Status.ACTIVE)
                .build();
        DomainRecord deletedRecord = DomainRecord.builder()
                .id(702L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .status(Status.DELETE_PENDING)
                .build();
        DomainRecord remainingRecord = DomainRecord.builder()
                .id(703L)
                .userDomain(domain)
                .recordType(RecordType.TXT)
                .content("\"v=1\"")
                .status(Status.ACTIVE)
                .build();

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        given(domainRecordService.getRecordsByDomain(domain)).willReturn(List.of(remainingRecord));

        // when
        pdnsService.modifyPendingRecords(List.of(deletedRecord), Status.DELETE_PENDING);

        // then
        verify(domainRecordService).deleteRecords(List.of(deletedRecord));
        verify(userDomainService, never()).deleteUserDomain(any());
    }

    @Test
    @DisplayName("Issue 4: deleteUserDomains에서 PDNS 삭제 실패 시 DB 레코드와 도메인을 삭제하지 않고 빈 리스트를 반환한다")
    void deleteUserDomains_WhenPdnsFails_DoesNotDeleteRecordsOrUserDomainAndReturnsEmpty() {
        // given
        UserDomain domain = UserDomain.builder()
                .id(88L)
                .label("fail")
                .zone("nulldns.top")
                .status(Status.ACTIVE)
                .build();
        DomainRecord record = DomainRecord.builder()
                .id(801L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .status(Status.ACTIVE)
                .build();

        given(domainRecordService.getRecordsByDomain(domain)).willReturn(List.of(record));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        // when
        List<UserDomain> result = pdnsService.deleteUserDomains(List.of(domain));

        // then
        assertThat(result).isEmpty();
        verify(userDomainService).setDeletePending(List.of(domain));
        verify(domainRecordService).setDeletePending(List.of(record));
        verify(domainRecordService, never()).deleteRecords(any());
        verify(userDomainService, never()).deleteUserDomains(any());
    }

    @Test
    @DisplayName("Issue 4: deleteUserDomains에서 일부 존만 PDNS 삭제 성공 시 성공한 도메인만 삭제 및 반환한다")
    void deleteUserDomains_PartialZoneFailure_DeletesOnlySucceededDomainAndReturnsOnlySucceeded() {
        // given
        UserDomain successDomain = UserDomain.builder()
                .id(89L)
                .label("ok")
                .zone("nulldns.top")
                .status(Status.ACTIVE)
                .build();
        DomainRecord successRecord = DomainRecord.builder()
                .id(802L)
                .userDomain(successDomain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .status(Status.ACTIVE)
                .build();

        UserDomain failDomain = UserDomain.builder()
                .id(90L)
                .label("bad")
                .zone("fail.top")
                .status(Status.ACTIVE)
                .build();
        DomainRecord failRecord = DomainRecord.builder()
                .id(803L)
                .userDomain(failDomain)
                .recordType(RecordType.A)
                .content("5.6.7.8")
                .status(Status.ACTIVE)
                .build();

        given(domainRecordService.getRecordsByDomain(successDomain)).willReturn(List.of(successRecord));
        given(domainRecordService.getRecordsByDomain(failDomain)).willReturn(List.of(failRecord));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/fail.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        // when
        List<UserDomain> result = pdnsService.deleteUserDomains(List.of(successDomain, failDomain));

        // then
        assertThat(result).containsExactly(successDomain);
        verify(domainRecordService, never()).deleteRecords(any());
        verify(userDomainService).deleteUserDomains(List.of(successDomain));
        verify(domainRecordService, never()).deleteRecords(List.of(failRecord));
    }

    @Test
    @DisplayName("Issue 4: 레코드가 0개인 UserDomain은 PDNS 호출 없이 삭제되고 결과에 포함된다")
    void deleteUserDomains_DomainWithZeroRecords_DeletesAndReturnsDomain() {
        // given
        UserDomain emptyDomain = UserDomain.builder()
                .id(91L)
                .label("empty")
                .zone("nulldns.top")
                .status(Status.DELETE_PENDING)
                .build();

        given(domainRecordService.getRecordsByDomain(emptyDomain)).willReturn(List.of());

        // when
        List<UserDomain> result = pdnsService.deleteUserDomains(List.of(emptyDomain));

        // then
        assertThat(result).containsExactly(emptyDomain);
        verify(userDomainService).deleteUserDomains(List.of(emptyDomain));
    }

    @Test
    @DisplayName("syncRecords: 빈 레코드 맵 전달 시 락 획득 전 IllegalArgumentException을 던진다")
    void syncRecords_EmptyRecords_ThrowsIllegalArgumentException() {
        FullDomain validDomain = FullDomain.of("sub", "nulldns.top");

        assertThatThrownBy(() -> pdnsService.syncRecords(validDomain, Map.of(), 1L))
                .isInstanceOf(IllegalArgumentException.class);

        verify(lockService, never()).lock(anyString());
    }

    @Test
    @DisplayName("BUG-S2-03: DELETE_PENDING 상태의 소유 도메인에 syncRecords 호출 시 IllegalStateException으로 차단한다")
    void syncRecords_DeletePendingDomain_ThrowsIllegalStateException() {
        Long userId = 1L;
        User owner = User.builder().id(userId).maxDomains(10).build();
        UserDomain deletingDomain = UserDomain.builder()
                .id(56L)
                .user(owner)
                .label("deleting")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.DELETE_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("deleting", "nulldns.top"))).willReturn(Optional.of(deletingDomain));
        given(userDomainService.isOwnerOfDomain(owner, FullDomain.of("deleting", "nulldns.top"))).willReturn(true);

        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("deleting", "nulldns.top"), Map.of(RecordType.A, "1.2.3.4"), userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 도메인");

        verify(domainRecordService, never()).createRecord(any(), any(RecordType.class), anyString(), anyInt(), any());
        verify(userDomainService, never()).setStatusActive(any(UserDomain.class));
    }

    @Test
    @DisplayName("BUG-S2-03: CNAME 전환 중 기존 레코드 PDNS 삭제 실패 시 CNAME 생성을 중단하고 기존 레코드 상태를 원복한다")
    void syncRecords_CnameCoexistDeleteFails_RestoresOriginalStatusAndAborts() {
        Long userId = 1L;
        User owner = User.builder().id(userId).maxDomains(10).build();
        UserDomain domain = UserDomain.builder()
                .id(57L)
                .user(owner)
                .label("cnametest")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        DomainRecord existingA = DomainRecord.builder()
                .id(570L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("cnametest", "nulldns.top"))).willReturn(Optional.of(domain));
        given(userDomainService.isOwnerOfDomain(owner, FullDomain.of("cnametest", "nulldns.top"))).willReturn(true);
        given(domainRecordService.getActiveRecordsByDomain(FullDomain.of("cnametest", "nulldns.top"))).willReturn(List.of(existingA));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("cnametest", "nulldns.top"), Map.of(RecordType.CNAME, "target.example.com"), userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("기존 레코드 삭제에 실패");

        verify(domainRecordService).updateStatus(existingA, Status.ACTIVE);
        verify(domainRecordService, never()).deleteRecords(any());
        verify(domainRecordService, never()).createRecord(any(), any(RecordType.class), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("BUG-S2-03: 기존 미반영(ADD_PENDING) 레코드 수정 중 PDNS 실패 시 이전 내용과 이전 상태(ADD_PENDING)를 복원한다")
    void syncRecords_ContentUpdateFails_RestoresPreviousPendingStatus() {
        Long userId = 1L;
        User owner = User.builder().id(userId).maxDomains(10).build();
        UserDomain domain = UserDomain.builder()
                .id(58L)
                .user(owner)
                .label("updtest")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ADD_PENDING)
                .build();
        DomainRecord pendingA = DomainRecord.builder()
                .id(580L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("1.1.1.1")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("updtest", "nulldns.top"))).willReturn(Optional.of(domain));
        given(userDomainService.isOwnerOfDomain(owner, FullDomain.of("updtest", "nulldns.top"))).willReturn(true);
        given(domainRecordService.getActiveRecordsByDomain(FullDomain.of("updtest", "nulldns.top"))).willReturn(List.of(pendingA));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("updtest", "nulldns.top"), Map.of(RecordType.A, "2.2.2.2"), userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("PowerDNS 레코드 반영에 실패했습니다.");

        verify(domainRecordService).updateContentAndStatus(pendingA, "1.1.1.1", Status.ADD_PENDING);
        verify(domainRecordService, never()).setStatusActive(anyList());
    }

    @Test
    @DisplayName("BUG-S2-03: 신규 도메인 createUserDomain 후 createRecord 실패 시 고아 UserDomain을 보상 삭제한다")
    void syncRecords_CreateRecordThrowsOnNewDomain_DeletesOrphanUserDomain() {
        Long userId = 1L;
        User owner = User.builder().id(userId).maxDomains(10).build();
        UserDomain newDomain = UserDomain.builder()
                .id(59L)
                .user(owner)
                .label("newsub")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ADD_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("newsub", "nulldns.top"))).willReturn(Optional.empty());
        given(userDomainService.getOwnedDomainCount(userId)).willReturn(0);
        given(expirationDomainDateService.getDomainExpiryDate(DomainZone.of("nulldns.top"))).willReturn(LocalDate.now().plusYears(1));
        given(userDomainService.createUserDomain(eq(owner), eq(FullDomain.of("newsub", "nulldns.top")), any(LocalDate.class), eq(Status.ADD_PENDING)))
                .willReturn(newDomain);
        given(domainRecordService.createRecord(eq(newDomain), eq(RecordType.A), eq("1.2.3.4"), eq(3600), eq(Status.ADD_PENDING)))
                .willThrow(new RuntimeException("DB save error"));

        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("newsub", "nulldns.top"), Map.of(RecordType.A, "1.2.3.4"), userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("DB save error");

        verify(userDomainService).deleteUserDomain(newDomain);
    }

    @Test
    @DisplayName("BUG-S1-07: 동일 타입의 DELETE_PENDING 레코드가 존재하면 재등록을 차단하고 IllegalStateException을 던진다")
    void syncRecords_SameTypeDeletePendingRecordExists_ThrowsIllegalStateException() {
        Long userId = 1L;
        User owner = User.builder().id(userId).maxDomains(10).build();
        UserDomain domain = UserDomain.builder()
                .id(60L)
                .user(owner)
                .label("delrec")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        DomainRecord deletePendingA = DomainRecord.builder()
                .id(601L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .status(Status.DELETE_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("delrec", "nulldns.top"))).willReturn(Optional.of(domain));
        given(userDomainService.isOwnerOfDomain(owner, FullDomain.of("delrec", "nulldns.top"))).willReturn(true);
        given(domainRecordService.getRecordsByDomainAndStatus(domain, Status.DELETE_PENDING))
                .willReturn(List.of(deletePendingA));

        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("delrec", "nulldns.top"), Map.of(RecordType.A, "5.6.7.8"), userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 레코드");

        verify(domainRecordService, never()).createRecord(any(), any(RecordType.class), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("BUG-S1-07: 다른 타입의 DELETE_PENDING 레코드가 존재할 때 CNAME 등록을 차단한다")
    void syncRecords_CnameWhenOtherRecordDeletePending_ThrowsIllegalStateException() {
        Long userId = 1L;
        User owner = User.builder().id(userId).maxDomains(10).build();
        UserDomain domain = UserDomain.builder()
                .id(61L)
                .user(owner)
                .label("delcname")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        DomainRecord deletePendingA = DomainRecord.builder()
                .id(611L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .status(Status.DELETE_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("delcname", "nulldns.top"))).willReturn(Optional.of(domain));
        given(userDomainService.isOwnerOfDomain(owner, FullDomain.of("delcname", "nulldns.top"))).willReturn(true);
        given(domainRecordService.getRecordsByDomainAndStatus(domain, Status.DELETE_PENDING))
                .willReturn(List.of(deletePendingA));

        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("delcname", "nulldns.top"), Map.of(RecordType.CNAME, "target.example.com"), userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 레코드");

        verify(domainRecordService, never()).createRecord(any(), any(RecordType.class), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("BUG-S1-07: CNAME 레코드가 DELETE_PENDING 상태일 때 다른 타입 레코드 등록을 차단한다")
    void syncRecords_OtherTypeWhenCnameDeletePending_ThrowsIllegalStateException() {
        Long userId = 1L;
        User owner = User.builder().id(userId).maxDomains(10).build();
        UserDomain domain = UserDomain.builder()
                .id(62L)
                .user(owner)
                .label("delcnameother")
                .zone("nulldns.top")
                .expiryDate(LocalDate.now().plusMonths(6))
                .status(Status.ACTIVE)
                .build();
        DomainRecord deletePendingCname = DomainRecord.builder()
                .id(621L)
                .userDomain(domain)
                .recordType(RecordType.CNAME)
                .content("target.example.com.")
                .status(Status.DELETE_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain(FullDomain.of("delcnameother", "nulldns.top"))).willReturn(Optional.of(domain));
        given(userDomainService.isOwnerOfDomain(owner, FullDomain.of("delcnameother", "nulldns.top"))).willReturn(true);
        given(domainRecordService.getRecordsByDomainAndStatus(domain, Status.DELETE_PENDING))
                .willReturn(List.of(deletePendingCname));

        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("delcnameother", "nulldns.top"), Map.of(RecordType.A, "1.2.3.4"), userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 레코드");

        verify(domainRecordService, never()).createRecord(any(), any(RecordType.class), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("BUG-S2-06: modifyPendingRecords(ADD_PENDING) 시 DELETE_PENDING 도메인 레코드는 락·PDNS 반영·ACTIVE 복구를 건너뛴다")
    void modifyPendingRecords_ReplaceAction_SkipsDeletePendingDomainWithoutReviving() {
        UserDomain deletePendingDomain = UserDomain.builder()
                .id(70L)
                .label("delpending")
                .zone("nulldns.top")
                .status(Status.DELETE_PENDING)
                .build();
        DomainRecord addPendingRecord = DomainRecord.builder()
                .id(7010L)
                .userDomain(deletePendingDomain)
                .recordType(RecordType.A)
                .content("1.2.3.4")
                .status(Status.ADD_PENDING)
                .build();

        pdnsService.modifyPendingRecords(List.of(addPendingRecord), Status.ADD_PENDING);

        verify(lockService, never()).lock(anyString());
        verify(domainRecordService, never()).setStatusActive(anyList());
        verify(userDomainService, never()).setStatusActive(any(UserDomain.class));
        mockServer.verify();
    }

    @Test
    @DisplayName("BUG-S2-06: modifyPendingRecords(REPLACE) 시 ADD_PENDING 도메인만 1회 ACTIVE 전이하고 ACTIVE 도메인은 재호출하지 않는다")
    void modifyPendingRecords_ReplaceAction_ActivatesAddPendingDomainOnceAndSkipsActiveDomain() {
        UserDomain addPendingDomain = UserDomain.builder()
                .id(71L)
                .label("newdom")
                .zone("nulldns.top")
                .status(Status.ADD_PENDING)
                .build();
        UserDomain activeDomain = UserDomain.builder()
                .id(72L)
                .label("activedom")
                .zone("nulldns.top")
                .status(Status.ACTIVE)
                .build();

        DomainRecord rec1 = DomainRecord.builder()
                .id(7101L)
                .userDomain(addPendingDomain)
                .recordType(RecordType.A)
                .content("1.1.1.1")
                .status(Status.ADD_PENDING)
                .build();
        DomainRecord rec2 = DomainRecord.builder()
                .id(7102L)
                .userDomain(addPendingDomain)
                .recordType(RecordType.TXT)
                .content("\"v=1\"")
                .status(Status.ADD_PENDING)
                .build();
        DomainRecord rec3 = DomainRecord.builder()
                .id(7201L)
                .userDomain(activeDomain)
                .recordType(RecordType.A)
                .content("2.2.2.2")
                .status(Status.UPDATE_PENDING)
                .build();

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        pdnsService.modifyPendingRecords(List.of(rec1, rec2, rec3), Status.ADD_PENDING);

        verify(domainRecordService).setStatusActive(List.of(rec1, rec2, rec3));
        verify(userDomainService, times(1)).setStatusActive(addPendingDomain);
        verify(userDomainService, never()).setStatusActive(activeDomain);
        mockServer.verify();
    }

    @Test
    @DisplayName("BUG-S2-06: Master PATCH 성공 후 NOTIFY 네트워크 예외가 발생해도 성공 레코드로 처리되어 ACTIVE 전이된다")
    void modifyPendingRecords_NotifyNetworkFailure_StillSucceedsAfterMasterPatch() {
        UserDomain domain = UserDomain.builder()
                .id(73L)
                .label("notifyfail")
                .zone("nulldns.top")
                .status(Status.ADD_PENDING)
                .build();
        DomainRecord record = DomainRecord.builder()
                .id(7301L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("3.3.3.3")
                .status(Status.ADD_PENDING)
                .build();

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(req -> {
                    throw new ResourceAccessException("Connection refused");
                });

        pdnsService.modifyPendingRecords(List.of(record), Status.ADD_PENDING);

        verify(domainRecordService).setStatusActive(List.of(record));
        verify(userDomainService).setStatusActive(domain);
        mockServer.verify();
    }

    @Test
    @DisplayName("NEW-08: 비활성(DELETE_PENDING/BANNED) 사용자의 syncRecords 요청 시 도메인 락 전에 SecurityException을 던진다")
    void syncRecords_InactiveUser_ThrowsSecurityException() {
        Long userId = 1L;
        User deletingUser = User.builder().id(userId).status(UserStatus.DELETE_PENDING).maxDomains(10).build();
        given(userService.getUserById(userId)).willReturn(deletingUser);

        assertThatThrownBy(() -> pdnsService.syncRecords(
                FullDomain.of("sub", "nulldns.top"), Map.of(RecordType.A, "1.2.3.4"), userId))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("활성 상태의 사용자");

        verify(lockService).lock("pdns:user:1");
        verify(lockService, never()).lock("pdns:sub.nulldns.top");
        verify(lockService).unlock("pdns:user:1", "lock-token");
    }

    @Test
    @DisplayName("NEW-08: 비활성(BANNED) 사용자의 deleteSubRecord 요청 시 도메인 락 전에 SecurityException을 던진다")
    void deleteSubRecord_InactiveUser_ThrowsSecurityException() {
        Long userId = 1L;
        User sessionUser = User.builder().id(userId).status(UserStatus.ACTIVE).build();
        User bannedUser = User.builder().id(userId).status(UserStatus.BANNED).build();
        given(userService.getUserById(userId)).willReturn(bannedUser);

        assertThatThrownBy(() -> pdnsService.deleteSubRecord(sessionUser, FullDomain.of("sub", "nulldns.top")))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("활성 상태의 사용자");

        verify(lockService).lock("pdns:user:1");
        verify(lockService, never()).lock("pdns:sub.nulldns.top");
        verify(lockService).unlock("pdns:user:1", "lock-token");
    }

    @Test
    @DisplayName("BUG-S2-05: deleteSubRecordsByUserId에서 일부 도메인 삭제 실패 시 모든 도메인 락 해제 후 IllegalStateException을 던진다")
    void deleteSubRecordsByUserId_PartialFailure_UnlocksAllDomainsAndThrowsIllegalStateException() {
        Long userId = 1L;
        User user = User.builder().id(userId).build();
        UserDomain okDomain = UserDomain.builder().id(101L).user(user).label("ok").zone("nulldns.top").status(Status.ACTIVE).build();
        UserDomain failDomain = UserDomain.builder().id(102L).user(user).label("bad").zone("fail.top").status(Status.ACTIVE).build();
        DomainRecord okRecord = DomainRecord.builder().id(1001L).userDomain(okDomain).recordType(RecordType.A).content("1.2.3.4").status(Status.ACTIVE).build();
        DomainRecord failRecord = DomainRecord.builder().id(1002L).userDomain(failDomain).recordType(RecordType.A).content("5.6.7.8").status(Status.ACTIVE).build();

        given(userDomainService.getUserDomains(userId)).willReturn(List.of(okDomain, failDomain));
        given(domainRecordService.getRecordsByDomain(okDomain)).willReturn(List.of(okRecord));
        given(domainRecordService.getRecordsByDomain(failDomain)).willReturn(List.of(failRecord));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/fail.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> pdnsService.deleteSubRecordsByUserId(userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("일부 도메인 삭제에 실패");

        verify(lockService).lock("pdns:ok.nulldns.top");
        verify(lockService).lock("pdns:bad.fail.top");
        verify(lockService).unlock("pdns:ok.nulldns.top", "lock-token");
        verify(lockService).unlock("pdns:bad.fail.top", "lock-token");
    }

    @Test
    @DisplayName("BUG-S2-05: deleteSubRecordsByUserId에서 모든 도메인 삭제 성공 시 모든 도메인 락을 정상 획득·해제한다")
    void deleteSubRecordsByUserId_AllDeleted_UnlocksAllDomainLocks() {
        Long userId = 1L;
        User user = User.builder().id(userId).build();
        UserDomain domain = UserDomain.builder().id(103L).user(user).label("All").zone("NullDNS.top").status(Status.ACTIVE).build();

        given(userDomainService.getUserDomains(userId)).willReturn(List.of(domain));
        given(domainRecordService.getRecordsByDomain(domain)).willReturn(List.of());

        pdnsService.deleteSubRecordsByUserId(userId);

        verify(lockService).lock("pdns:all.nulldns.top");
        verify(userDomainService).deleteUserDomains(List.of(domain));
        verify(lockService).unlock("pdns:all.nulldns.top", "lock-token");
    }

    @Test
    @DisplayName("createZone: DomainZone으로 PowerDNS에 끝점 1개 FQDN을 전송하고 존 캐시를 갱신한다")
    void createZone_SendsSingleTrailingDotFqdn() {
        given(instanceIdProvider.getInstanceId()).willReturn("inst-1");

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.name").value("nulldns.top."))
                .andExpect(jsonPath("$.kind").value("Master"))
                .andRespond(withStatus(HttpStatus.CREATED));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"name\":\"nulldns.top.\"}]", org.springframework.http.MediaType.APPLICATION_JSON));

        pdnsService.createZone(DomainZone.of("  NullDNS.Top.. "));

        assertThat(pdnsService.isAllowZone(DomainZone.of("nulldns.top"))).isTrue();
        mockServer.verify();
    }

    @Test
    @DisplayName("deleteZone: 끝점이 여러 개였던 입력도 이중 점 없이 zones/{zone}. URI로 삭제 요청하고 X-API-Key를 중복 전송하지 않는다")
    void deleteZone_DoesNotDoubleDotInUri() {
        given(instanceIdProvider.getInstanceId()).willReturn("inst-1");

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(headerDoesNotExist("X-API-Key"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"name\":\"other.top.\"}]", org.springframework.http.MediaType.APPLICATION_JSON));

        pdnsService.deleteZone(DomainZone.of("NullDNS.Top.."));

        assertThat(pdnsService.isAllowZone(DomainZone.of("other.top"))).isTrue();
        assertThat(pdnsService.isAllowZone(DomainZone.of("nulldns.top"))).isFalse();
        assertThat(pdnsService.isAllowZone(null)).isFalse();
        verify(pdnsProperties, never()).getApiKey();
        mockServer.verify();
    }

    @Test
    @DisplayName("deleteZone: PowerDNS API가 에러를 반환하면 IllegalStateException을 던진다")
    void deleteZone_ErrorStatus_ThrowsIllegalState() {
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("pdns failure"));

        assertThatThrownBy(() -> pdnsService.deleteZone(DomainZone.of("nulldns.top")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PowerDNS API 존 삭제 중 에러 발생");

        mockServer.verify();
    }

    @Test
    @DisplayName("modifyPendingRecords: 대소문자 혼합 UserDomain도 정규화된 소문자 도메인 락 키로 획득·해제한다")
    void modifyPendingRecords_MixedCaseDomain_UsesNormalizedLockKey() {
        UserDomain domain = UserDomain.builder()
                .id(74L)
                .label("UpperSub")
                .zone("NullDNS.Top")
                .status(Status.ADD_PENDING)
                .build();
        DomainRecord record = DomainRecord.builder()
                .id(7401L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("4.4.4.4")
                .status(Status.ADD_PENDING)
                .build();

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        pdnsService.modifyPendingRecords(List.of(record), Status.ADD_PENDING);

        verify(lockService).lock("pdns:uppersub.nulldns.top");
        verify(lockService).unlock("pdns:uppersub.nulldns.top", "lock-token");
        mockServer.verify();
    }

    @Test
    @DisplayName("deleteSubRecord: 대소문자·공백 정규화된 FullDomain으로 소문자 락 키를 획득하고 도메인을 삭제한다")
    void deleteSubRecord_NormalizedFullDomain_UsesNormalizedLockKey() {
        Long userId = 1L;
        User user = User.builder().id(userId).status(UserStatus.ACTIVE).build();
        FullDomain fullDomain = FullDomain.of(" Sub ", " NullDNS.Top. ");
        UserDomain domain = UserDomain.builder().id(80L).user(user).label("sub").zone("nulldns.top").status(Status.ACTIVE).build();

        given(userService.getUserById(userId)).willReturn(user);
        given(userDomainService.getUserDomain(user, fullDomain)).willReturn(Optional.of(domain));
        given(domainRecordService.getRecordsByDomain(domain)).willReturn(List.of());

        pdnsService.deleteSubRecord(user, fullDomain);

        verify(lockService).lock("pdns:user:1");
        verify(lockService).lock("pdns:sub.nulldns.top");
        verify(userDomainService).deleteUserDomains(List.of(domain));
        verify(lockService).unlock("pdns:sub.nulldns.top", "lock-token");
        verify(lockService).unlock("pdns:user:1", "lock-token");
    }

    @Test
    @DisplayName("BUG-S1-13: REPLACE는 레코드 TTL을 전송하고 DELETE는 ttl 필드를 생략한다")
    void actionSubRecordsInPDNS_ReplaceSendsRecordTtlAndDeleteOmitsTtl() {
        UserDomain domain = UserDomain.builder()
                .id(81L)
                .label("ttlcheck")
                .zone("nulldns.top")
                .status(Status.ACTIVE)
                .build();
        DomainRecord replaceRecord = DomainRecord.builder()
                .id(8101L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("5.5.5.5")
                .ttl(600)
                .status(Status.UPDATE_PENDING)
                .build();
        DomainRecord deleteRecord = DomainRecord.builder()
                .id(8102L)
                .userDomain(domain)
                .recordType(RecordType.TXT)
                .content("\"old\"")
                .ttl(600)
                .status(Status.DELETE_PENDING)
                .build();

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.rrsets[0].ttl").value(600))
                .andExpect(jsonPath("$.rrsets[0].changetype").value("REPLACE"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.rrsets[0].ttl").doesNotExist())
                .andExpect(jsonPath("$.rrsets[0].changetype").value("DELETE"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        pdnsService.modifyPendingRecords(List.of(replaceRecord), Status.UPDATE_PENDING);
        pdnsService.modifyPendingRecords(List.of(deleteRecord), Status.DELETE_PENDING);

        mockServer.verify();
    }

    @Test
    @DisplayName("BUG-S4-08: syncRecords - CNAME과 다른 타입이 함께 들어오면 IllegalArgumentException으로 차단한다")
    void syncRecords_CnameWithOtherType_ThrowsIllegalArgumentException() {
        FullDomain fullDomain = FullDomain.of("conflict", "nulldns.top");
        Map<RecordType, String> desired = new EnumMap<>(RecordType.class);
        desired.put(RecordType.CNAME, "target.example.com");
        desired.put(RecordType.A, "1.1.1.1");

        assertThatThrownBy(() -> pdnsService.syncRecords(fullDomain, desired, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CNAME");

        verify(lockService, never()).lock(anyString());
    }

    @Test
    @DisplayName("BUG-S4-08: syncRecords - 기존 레코드와 차분 계산해 해제된 타입은 삭제하고 신규/변경 타입만 반영한다")
    void syncRecords_DiffDeleteCreateAndKeepUnchanged() {
        User user = User.builder().id(1L).status(UserStatus.ACTIVE).maxDomains(10).build();
        FullDomain fullDomain = FullDomain.of("multi", "nulldns.top");
        UserDomain domain = UserDomain.builder()
                .id(90L).user(user).label("multi").zone("nulldns.top").status(Status.ACTIVE).build();
        DomainRecord existingA = DomainRecord.builder()
                .id(901L).userDomain(domain).recordType(RecordType.A).content("1.1.1.1").ttl(3600).status(Status.ACTIVE).build();
        DomainRecord existingTxt = DomainRecord.builder()
                .id(902L).userDomain(domain).recordType(RecordType.TXT).content("\"old\"").ttl(3600).status(Status.ACTIVE).build();
        DomainRecord newAaaa = DomainRecord.builder()
                .id(903L).userDomain(domain).recordType(RecordType.AAAA).content("2001:db8::1").ttl(3600).status(Status.ADD_PENDING).build();

        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(fullDomain)).willReturn(Optional.of(domain));
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(userDomainService.isOwnerOfDomain(user, fullDomain)).willReturn(true);
        given(domainRecordService.getRecordsByDomainAndStatus(domain, Status.DELETE_PENDING)).willReturn(List.of());
        given(domainRecordService.getActiveRecordsByDomain(fullDomain)).willReturn(List.of(existingA, existingTxt));
        given(domainRecordService.createRecord(domain, RecordType.AAAA, "2001:db8::1", 3600, Status.ADD_PENDING))
                .willReturn(newAaaa);

        // 1) 해제된 TXT 삭제
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.rrsets[0].type").value("TXT"))
                .andExpect(jsonPath("$.rrsets[0].changetype").value("DELETE"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        // 2) 신규 AAAA 반영 (값이 동일한 A는 스킵)
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.rrsets.length()").value(1))
                .andExpect(jsonPath("$.rrsets[0].type").value("AAAA"))
                .andExpect(jsonPath("$.rrsets[0].changetype").value("REPLACE"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        Map<RecordType, String> desired = new EnumMap<>(RecordType.class);
        desired.put(RecordType.A, "1.1.1.1");
        desired.put(RecordType.AAAA, "2001:db8::1");

        pdnsService.syncRecords(fullDomain, desired, 1L);

        verify(domainRecordService).deleteRecords(List.of(existingTxt));
        verify(domainRecordService).setStatusActive(List.of(newAaaa));
        mockServer.verify();
    }

    @Test
    @DisplayName("단계18: getZoneRrsets는 PowerDNS 존 상세 응답의 rrsets 목록을 반환한다")
    void getZoneRrsets_ReturnsRrsetsFromPdns() {
        String body = """
                {
                  "name": "nulldns.top.",
                  "rrsets": [
                    {"name": "nulldns.top.", "type": "SOA", "ttl": 3600, "records": [{"content": "ns1.nulldns.top.", "disabled": false}]},
                    {"name": "sub.nulldns.top.", "type": "A", "ttl": 3600, "records": [{"content": "1.2.3.4", "disabled": false}]}
                  ]
                }
                """;
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(body, org.springframework.http.MediaType.APPLICATION_JSON));

        List<PDNSDto.ZoneRrset> rrsets = pdnsService.getZoneRrsets(DomainZone.of("nulldns.top"));

        assertThat(rrsets).hasSize(2);
        assertThat(rrsets.get(1).getName()).isEqualTo("sub.nulldns.top.");
        assertThat(rrsets.get(1).getType()).isEqualTo("A");
        assertThat(rrsets.get(1).getRecords().get(0).getContent()).isEqualTo("1.2.3.4");
        mockServer.verify();
    }

    @Test
    @DisplayName("syncRecordTtlInPDNS: 단건 레코드의 변경된 TTL을 PowerDNS에 REPLACE로 즉시 동기화한다")
    void syncRecordTtlInPDNS_Success() {
        User owner = User.builder().id(1L).build();
        UserDomain domain = UserDomain.builder().id(10L).user(owner).label("ttltest").zone("nulldns.top").status(Status.ACTIVE).build();
        DomainRecord record = DomainRecord.builder()
                .id(100L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("203.0.113.10")
                .ttl(300)
                .status(Status.ACTIVE)
                .build();

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.rrsets.length()").value(1))
                .andExpect(jsonPath("$.rrsets[0].name").value("ttltest.nulldns.top."))
                .andExpect(jsonPath("$.rrsets[0].type").value("A"))
                .andExpect(jsonPath("$.rrsets[0].ttl").value(300))
                .andExpect(jsonPath("$.rrsets[0].changetype").value("REPLACE"))
                .andExpect(jsonPath("$.rrsets[0].records[0].content").value("203.0.113.10"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        pdnsService.syncRecordTtlInPDNS(record);

        mockServer.verify();
        verify(dailyMetricService).incrementRecordChange(any(LocalDate.class));
    }

    @Test
    @DisplayName("syncRecordTtlInPDNS: PowerDNS PATCH 실패 시 IllegalStateException을 전파한다")
    void syncRecordTtlInPDNS_Failure_ThrowsIllegalStateException() {
        User owner = User.builder().id(1L).build();
        UserDomain domain = UserDomain.builder().id(10L).user(owner).label("ttlfail").zone("nulldns.top").status(Status.ACTIVE).build();
        DomainRecord record = DomainRecord.builder()
                .id(101L)
                .userDomain(domain)
                .recordType(RecordType.A)
                .content("203.0.113.11")
                .ttl(300)
                .status(Status.ACTIVE)
                .build();

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("pdns error"));

        assertThatThrownBy(() -> pdnsService.syncRecordTtlInPDNS(record))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TTL 동기화");

        mockServer.verify();
    }

    @Test
    @DisplayName("deleteUserDomains: 삭제 완료된 도메인 수만큼 DailyMetricService.incrementDeletedOrExpired를 기록한다")
    void deleteUserDomains_RecordsDeletedOrExpiredMetrics() {
        User owner = User.builder().id(1L).build();
        UserDomain d1 = UserDomain.builder().id(10L).user(owner).label("del1").zone("nulldns.top").status(Status.ACTIVE).build();
        UserDomain d2 = UserDomain.builder().id(11L).user(owner).label("del2").zone("nulldns.top").status(Status.ACTIVE).build();
        given(domainRecordService.getRecordsByDomain(d1)).willReturn(List.of());
        given(domainRecordService.getRecordsByDomain(d2)).willReturn(List.of());

        List<UserDomain> deleted = pdnsService.deleteUserDomains(List.of(d1, d2));

        assertThat(deleted).hasSize(2);
        verify(dailyMetricService, times(2)).incrementDeletedOrExpired(any(LocalDate.class));
    }
}
