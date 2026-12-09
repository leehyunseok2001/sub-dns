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
import java.util.List;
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
                instanceIdProvider
        );

        // cachedZoneNames에 "nulldns.top" 주입
        Set<PDNSDto.ZoneName> zones = Set.of(PDNSDto.ZoneName.builder().name("nulldns.top").build());
        ReflectionTestUtils.setField(pdnsService, "cachedZoneNames", zones);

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
        given(domainRecordService.getRecordTypes(subDomain, zone)).willReturn(Set.of("A"));
        given(userDomainService.isOwnerOfDomain(user, subDomain, zone)).willReturn(true);
        given(userDomainService.getExpiryDate(user, subDomain, zone)).willReturn(LocalDate.now().plusMonths(6));
        given(userDomainService.getUserDomain(subDomain, zone)).willReturn(Optional.of(userDomain));

        // 기존 A 레코드 엔티티
        DomainRecord oldRecord = DomainRecord.builder()
                .id(100L)
                .userDomain(userDomain)
                .recordType("A")
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        given(domainRecordService.getActiveRecordsByDomain(subDomain, zone)).willReturn(List.of(oldRecord));

        // 신규 CNAME 엔티티
        DomainRecord newCname = DomainRecord.builder()
                .id(200L)
                .userDomain(userDomain)
                .recordType("CNAME")
                .content("target.example.com.")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();
        given(domainRecordService.createRecord(eq(userDomain), eq("CNAME"), any(), anyInt(), eq(Status.ADD_PENDING)))
                .willReturn(newCname);

        // 복원될 A 레코드 엔티티
        DomainRecord restoredRecord = DomainRecord.builder()
                .id(300L)
                .userDomain(userDomain)
                .recordType("A")
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();
        given(domainRecordService.createRecord(eq(userDomain), eq("A"), eq("1.2.3.4"), anyInt(), eq(Status.ADD_PENDING)))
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
        assertThatThrownBy(() -> pdnsService.addRecord(subDomain, zone, "CNAME", "target.example.com", userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("PowerDNS 레코드 반영에 실패했습니다.");

        // 검증:
        // 1. 기존 레코드 삭제 호출 확인
        verify(domainRecordService).deleteRecords(List.of(oldRecord));
        // 2. 실패한 신규 CNAME 엔티티 삭제 확인
        verify(domainRecordService).deleteRecord(newCname);
        // 3. 기존 A 레코드 복원 생성 호출 확인
        verify(domainRecordService).createRecord(eq(userDomain), eq("A"), eq("1.2.3.4"), eq(3600), eq(Status.ADD_PENDING));
        // 4. 복원된 엔티티 상태 ACTIVE 전환 확인
        verify(domainRecordService).setStatusActive(List.of(restoredRecord));
    }

    @Test
    @DisplayName("기존 A 레코드가 있는 상태에서 CNAME 등록 시 PowerDNS 반영에 성공하면, 기존 A 레코드는 정상 삭제되고 신규 CNAME이 ACTIVE로 확정된다")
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
        given(domainRecordService.getRecordTypes(subDomain, zone)).willReturn(Set.of("A"));
        given(userDomainService.isOwnerOfDomain(user, subDomain, zone)).willReturn(true);
        given(userDomainService.getExpiryDate(user, subDomain, zone)).willReturn(LocalDate.now().plusMonths(6));
        given(userDomainService.getUserDomain(subDomain, zone)).willReturn(Optional.of(userDomain));

        // 기존 A 레코드 엔티티
        DomainRecord oldRecord = DomainRecord.builder()
                .id(100L)
                .userDomain(userDomain)
                .recordType("A")
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();
        given(domainRecordService.getActiveRecordsByDomain(subDomain, zone)).willReturn(List.of(oldRecord));

        // 신규 CNAME 엔티티
        DomainRecord newCname = DomainRecord.builder()
                .id(200L)
                .userDomain(userDomain)
                .recordType("CNAME")
                .content("target.example.com.")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();
        given(domainRecordService.createRecord(eq(userDomain), eq("CNAME"), any(), anyInt(), eq(Status.ADD_PENDING)))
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
        pdnsService.addRecord(subDomain, zone, "CNAME", "target.example.com", userId);

        // then 검증:
        // 1. 기존 레코드 삭제 호출 확인
        verify(domainRecordService).deleteRecords(List.of(oldRecord));
        // 2. 신규 CNAME 엔티티 ACTIVE 확정 확인
        verify(domainRecordService).setStatusActive(newCname);
        // 3. 복원 로직은 절대 호출되지 않았어야 함
        verify(domainRecordService, never()).createRecord(eq(userDomain), eq("A"), any(), anyInt(), any());
    }

    @Test
    @DisplayName("Issue 3: 레코드가 0개인 고아 UserDomain이 존재할 때 타인이 addRecord 호출 시 isNewDomain=false로 판단해 SecurityException을 던진다")
    void addRecord_WhenOrphanUserDomainExists_ChecksOwnershipAndThrowsSecurityException() {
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
        given(userDomainService.getUserDomain("orphan", "nulldns.top")).willReturn(Optional.of(orphanDomain));
        given(domainRecordService.getRecordTypes("orphan", "nulldns.top")).willReturn(Set.of());
        given(userDomainService.isOwnerOfDomain(attacker, "orphan", "nulldns.top")).willReturn(false);

        // when & then
        assertThatThrownBy(() -> pdnsService.addRecord("orphan", "nulldns.top", "A", "1.2.3.4", attackerId))
                .isInstanceOf(SecurityException.class);
        verify(userDomainService, never()).createUserDomain(any(), anyString(), anyString(), any(), any());
    }

    @Test
    @DisplayName("Issue 3: 레코드가 0개인 ADD_PENDING 소유 UserDomain에 addRecord 성공 시 기존 도메인을 재사용하고 ACTIVE로 복구한다")
    void addRecord_WhenExistingNonActiveOrphanDomainOwnedByUser_ReusesAndActivatesDomain() {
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
                .recordType("A")
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain("orphan", "nulldns.top")).willReturn(Optional.of(orphanDomain));
        given(domainRecordService.getRecordTypes("orphan", "nulldns.top")).willReturn(Set.of());
        given(userDomainService.isOwnerOfDomain(owner, "orphan", "nulldns.top")).willReturn(true);
        given(domainRecordService.createRecord(eq(orphanDomain), eq("A"), eq("1.2.3.4"), eq(3600), eq(Status.ADD_PENDING)))
                .willReturn(newA);

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top./notify"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK));

        // when
        pdnsService.addRecord("orphan", "nulldns.top", "A", "1.2.3.4", userId);

        // then
        verify(userDomainService, never()).createUserDomain(any(), anyString(), anyString(), any(), any());
        verify(domainRecordService).setStatusActive(newA);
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
                .recordType("A")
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
                .recordType("A")
                .content("1.2.3.4")
                .status(Status.DELETE_PENDING)
                .build();
        DomainRecord remainingRecord = DomainRecord.builder()
                .id(703L)
                .userDomain(domain)
                .recordType("TXT")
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
                .recordType("A")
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
                .recordType("A")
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
                .recordType("A")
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
    @DisplayName("BUG-S2-03: addRecord에 null 또는 blank 파라미터 전달 시 락 획득 전 IllegalArgumentException을 던진다")
    void addRecord_NullOrBlankParams_ThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> pdnsService.addRecord(null, "nulldns.top", "A", "1.2.3.4", 1L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pdnsService.addRecord("sub", "  ", "A", "1.2.3.4", 1L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pdnsService.addRecord("sub", "nulldns.top", null, "1.2.3.4", 1L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pdnsService.addRecord("sub", "nulldns.top", "A", null, 1L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pdnsService.addRecord("sub", "nulldns.top", "A", "1.2.3.4", null))
                .isInstanceOf(IllegalArgumentException.class);

        verify(lockService, never()).lock(anyString());
    }

    @Test
    @DisplayName("BUG-S2-03: DELETE_PENDING 상태의 소유 도메인에 addRecord 호출 시 IllegalStateException으로 차단한다")
    void addRecord_DeletePendingDomain_ThrowsIllegalStateException() {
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
        given(userDomainService.getUserDomain("deleting", "nulldns.top")).willReturn(Optional.of(deletingDomain));
        given(domainRecordService.getRecordTypes("deleting", "nulldns.top")).willReturn(Set.of());
        given(userDomainService.isOwnerOfDomain(owner, "deleting", "nulldns.top")).willReturn(true);

        assertThatThrownBy(() -> pdnsService.addRecord("deleting", "nulldns.top", "A", "1.2.3.4", userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 도메인");

        verify(domainRecordService, never()).createRecord(any(), anyString(), anyString(), anyInt(), any());
        verify(userDomainService, never()).setStatusActive(any(UserDomain.class));
    }

    @Test
    @DisplayName("BUG-S2-03: CNAME 전환 중 기존 레코드 PDNS 삭제 실패 시 CNAME 생성을 중단하고 기존 레코드 상태를 원복한다")
    void addRecord_CnameCoexistDeleteFails_RestoresOriginalStatusAndAborts() {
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
                .recordType("A")
                .content("1.2.3.4")
                .ttl(3600)
                .status(Status.ACTIVE)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain("cnametest", "nulldns.top")).willReturn(Optional.of(domain));
        given(domainRecordService.getRecordTypes("cnametest", "nulldns.top")).willReturn(Set.of("A"));
        given(userDomainService.isOwnerOfDomain(owner, "cnametest", "nulldns.top")).willReturn(true);
        given(domainRecordService.getActiveRecordsByDomain("cnametest", "nulldns.top")).willReturn(List.of(existingA));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> pdnsService.addRecord("cnametest", "nulldns.top", "CNAME", "target.example.com", userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("기존 레코드 삭제에 실패");

        verify(domainRecordService).updateStatus(existingA, Status.ACTIVE);
        verify(domainRecordService, never()).deleteRecords(any());
        verify(domainRecordService, never()).createRecord(any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("BUG-S2-03: 기존 미반영(ADD_PENDING) 레코드 수정 중 PDNS 실패 시 이전 내용과 이전 상태(ADD_PENDING)를 복원한다")
    void addRecord_ContentUpdateFails_RestoresPreviousPendingStatus() {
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
                .recordType("A")
                .content("1.1.1.1")
                .ttl(3600)
                .status(Status.ADD_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain("updtest", "nulldns.top")).willReturn(Optional.of(domain));
        given(domainRecordService.getRecordTypes("updtest", "nulldns.top")).willReturn(Set.of("A"));
        given(userDomainService.isOwnerOfDomain(owner, "updtest", "nulldns.top")).willReturn(true);
        given(domainRecordService.getRecord(domain, "A")).willReturn(Optional.of(pendingA));

        mockServer.expect(requestTo("http://mock-pdns:8081/api/v1/servers/localhost/zones/nulldns.top."))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> pdnsService.addRecord("updtest", "nulldns.top", "A", "2.2.2.2", userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("PowerDNS 레코드 반영에 실패했습니다.");

        verify(domainRecordService).updateContentAndStatus(pendingA, "1.1.1.1", Status.ADD_PENDING);
        verify(domainRecordService, never()).setStatusActive(pendingA);
    }

    @Test
    @DisplayName("BUG-S2-03: 신규 도메인 createUserDomain 후 createRecord 실패 시 고아 UserDomain을 보상 삭제한다")
    void addRecord_CreateRecordThrowsOnNewDomain_DeletesOrphanUserDomain() {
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
        given(userDomainService.getUserDomain("newsub", "nulldns.top")).willReturn(Optional.empty());
        given(domainRecordService.getRecordTypes("newsub", "nulldns.top")).willReturn(Set.of());
        given(userDomainService.getOwnedDomainCount(userId)).willReturn(0);
        given(expirationDomainDateService.getDomainExpiryDate("nulldns.top")).willReturn(LocalDate.now().plusYears(1));
        given(userDomainService.createUserDomain(eq(owner), eq("newsub"), eq("nulldns.top"), any(LocalDate.class), eq(Status.ADD_PENDING)))
                .willReturn(newDomain);
        given(domainRecordService.createRecord(eq(newDomain), eq("A"), eq("1.2.3.4"), eq(3600), eq(Status.ADD_PENDING)))
                .willThrow(new RuntimeException("DB save error"));

        assertThatThrownBy(() -> pdnsService.addRecord("newsub", "nulldns.top", "A", "1.2.3.4", userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("DB save error");

        verify(userDomainService).deleteUserDomain(newDomain);
    }

    @Test
    @DisplayName("BUG-S1-07: 동일 타입의 DELETE_PENDING 레코드가 존재하면 재등록을 차단하고 IllegalStateException을 던진다")
    void addRecord_SameTypeDeletePendingRecordExists_ThrowsIllegalStateException() {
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
                .recordType("A")
                .content("1.2.3.4")
                .status(Status.DELETE_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain("delrec", "nulldns.top")).willReturn(Optional.of(domain));
        given(domainRecordService.getRecordTypes("delrec", "nulldns.top")).willReturn(Set.of());
        given(userDomainService.isOwnerOfDomain(owner, "delrec", "nulldns.top")).willReturn(true);
        given(domainRecordService.getRecordsByDomainAndStatus(domain, Status.DELETE_PENDING))
                .willReturn(List.of(deletePendingA));

        assertThatThrownBy(() -> pdnsService.addRecord("delrec", "nulldns.top", "A", "5.6.7.8", userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 레코드");

        verify(domainRecordService, never()).createRecord(any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("BUG-S1-07: 다른 타입의 DELETE_PENDING 레코드가 존재할 때 CNAME 등록을 차단한다")
    void addRecord_CnameWhenOtherRecordDeletePending_ThrowsIllegalStateException() {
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
                .recordType("A")
                .content("1.2.3.4")
                .status(Status.DELETE_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain("delcname", "nulldns.top")).willReturn(Optional.of(domain));
        given(domainRecordService.getRecordTypes("delcname", "nulldns.top")).willReturn(Set.of());
        given(userDomainService.isOwnerOfDomain(owner, "delcname", "nulldns.top")).willReturn(true);
        given(domainRecordService.getRecordsByDomainAndStatus(domain, Status.DELETE_PENDING))
                .willReturn(List.of(deletePendingA));

        assertThatThrownBy(() -> pdnsService.addRecord("delcname", "nulldns.top", "CNAME", "target.example.com", userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 레코드");

        verify(domainRecordService, never()).createRecord(any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("BUG-S1-07: CNAME 레코드가 DELETE_PENDING 상태일 때 다른 타입 레코드 등록을 차단한다")
    void addRecord_OtherTypeWhenCnameDeletePending_ThrowsIllegalStateException() {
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
                .recordType("CNAME")
                .content("target.example.com.")
                .status(Status.DELETE_PENDING)
                .build();

        given(userService.getUserById(userId)).willReturn(owner);
        given(checkAdminService.isAdmin(userId)).willReturn(false);
        given(userDomainService.getUserDomain("delcnameother", "nulldns.top")).willReturn(Optional.of(domain));
        given(domainRecordService.getRecordTypes("delcnameother", "nulldns.top")).willReturn(Set.of());
        given(userDomainService.isOwnerOfDomain(owner, "delcnameother", "nulldns.top")).willReturn(true);
        given(domainRecordService.getRecordsByDomainAndStatus(domain, Status.DELETE_PENDING))
                .willReturn(List.of(deletePendingCname));

        assertThatThrownBy(() -> pdnsService.addRecord("delcnameother", "nulldns.top", "A", "1.2.3.4", userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("삭제 대기 중인 레코드");

        verify(domainRecordService, never()).createRecord(any(), anyString(), anyString(), anyInt(), any());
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
                .recordType("A")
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
                .recordType("A")
                .content("1.1.1.1")
                .status(Status.ADD_PENDING)
                .build();
        DomainRecord rec2 = DomainRecord.builder()
                .id(7102L)
                .userDomain(addPendingDomain)
                .recordType("TXT")
                .content("\"v=1\"")
                .status(Status.ADD_PENDING)
                .build();
        DomainRecord rec3 = DomainRecord.builder()
                .id(7201L)
                .userDomain(activeDomain)
                .recordType("A")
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
                .recordType("A")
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
    @DisplayName("NEW-08: 비활성(DELETE_PENDING/BANNED) 사용자의 addRecord 요청 시 도메인 락 전에 SecurityException을 던진다")
    void addRecord_InactiveUser_ThrowsSecurityException() {
        Long userId = 1L;
        User deletingUser = User.builder().id(userId).status(UserStatus.DELETE_PENDING).maxDomains(10).build();
        given(userService.getUserById(userId)).willReturn(deletingUser);

        assertThatThrownBy(() -> pdnsService.addRecord("sub", "nulldns.top", "A", "1.2.3.4", userId))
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

        assertThatThrownBy(() -> pdnsService.deleteSubRecord(sessionUser, "sub", "nulldns.top"))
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
        DomainRecord okRecord = DomainRecord.builder().id(1001L).userDomain(okDomain).recordType("A").content("1.2.3.4").status(Status.ACTIVE).build();
        DomainRecord failRecord = DomainRecord.builder().id(1002L).userDomain(failDomain).recordType("A").content("5.6.7.8").status(Status.ACTIVE).build();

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
}
