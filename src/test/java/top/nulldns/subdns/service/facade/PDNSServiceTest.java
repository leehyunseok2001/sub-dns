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
import org.springframework.web.client.RestClient;
import top.nulldns.subdns.config.PdnsProperties;
import top.nulldns.subdns.dao.HaveSubDomain;
import top.nulldns.subdns.dao.Member;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.dto.SubDomainDto;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.HaveSubDomainService;
import top.nulldns.subdns.service.domain.MemberService;
import top.nulldns.subdns.service.infra.InstanceIdProvider;
import top.nulldns.subdns.service.infra.LockService;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
    private MemberService memberService;
    @Mock
    private HaveSubDomainService haveSubDomainService;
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
                memberService,
                haveSubDomainService,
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
        Long memberId = 1L;
        String subDomain = "testsub";
        String zone = "nulldns.top";
        String fullDomain = "testsub.nulldns.top";

        Member member = Member.builder().id(memberId).build();
        given(memberService.getMemberById(memberId)).willReturn(member);
        given(checkAdminService.isAdmin(memberId)).willReturn(false);

        // 기존에 A 레코드가 존재함
        given(haveSubDomainService.getSubDomainDTOs(fullDomain)).willReturn(List.of(
                new SubDomainDto(fullDomain, "A", "1.2.3.4")
        ));
        given(haveSubDomainService.isOwnerOfDomain(member, fullDomain)).willReturn(true);
        given(haveSubDomainService.getExpiryDate(member, fullDomain)).willReturn(LocalDate.now().plusMonths(6));

        // 기존 A 레코드 엔티티
        HaveSubDomain oldRecord = HaveSubDomain.builder()
                .id(100L)
                .member(member)
                .fullDomain(fullDomain)
                .recordType("A")
                .content("1.2.3.4")
                .expiryDate(LocalDate.now().plusMonths(6))
                .build();
        given(haveSubDomainService.getMemberSubDomainsByFullDomain(member, fullDomain)).willReturn(List.of(oldRecord));

        // 신규 CNAME 엔티티
        HaveSubDomain newCname = HaveSubDomain.builder()
                .id(200L)
                .member(member)
                .fullDomain(fullDomain)
                .recordType("CNAME")
                .content("target.example.com.")
                .expiryDate(LocalDate.now().plusMonths(6))
                .build();
        doReturn(newCname).when(haveSubDomainService)
                .newHaveSubDomain(any(), any(), eq("CNAME"), any(), any());

        // 복원될 A 레코드 엔티티
        HaveSubDomain restoredRecord = HaveSubDomain.builder()
                .id(300L)
                .member(member)
                .fullDomain(fullDomain)
                .recordType("A")
                .content("1.2.3.4")
                .expiryDate(LocalDate.now().plusMonths(6))
                .build();
        doReturn(restoredRecord).when(haveSubDomainService)
                .newHaveSubDomain(any(), any(), eq("A"), any(), any());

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
        assertThatThrownBy(() -> pdnsService.addRecord(subDomain, zone, "CNAME", "target.example.com", memberId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("PowerDNS 레코드 반영에 실패했습니다.");

        // 검증:
        // 1. 기존 레코드 삭제 호출 확인
        verify(haveSubDomainService).deleteSubDomains(List.of(oldRecord));
        // 2. 실패한 신규 CNAME 엔티티 삭제 확인
        verify(haveSubDomainService).deleteSubDomains(List.of(newCname));
        // 3. 기존 A 레코드 복원 생성 호출 확인 (newHaveSubDomain with 'A', '1.2.3.4')
        verify(haveSubDomainService).newHaveSubDomain(eq(member), eq(fullDomain), eq("A"), eq("1.2.3.4"), any());
        // 4. 복원된 엔티티 상태 ACTIVE 전환 확인
        verify(haveSubDomainService).setStatusActivity(List.of(restoredRecord));
    }

    @Test
    @DisplayName("기존 A 레코드가 있는 상태에서 CNAME 등록 시 PowerDNS 반영에 성공하면, 기존 A 레코드는 정상 삭제되고 신규 CNAME이 ACTIVE로 확정된다")
    void cnameConflictSuccessTest() {
        // given
        Long memberId = 1L;
        String subDomain = "testsub";
        String zone = "nulldns.top";
        String fullDomain = "testsub.nulldns.top";

        Member member = Member.builder().id(memberId).build();
        given(memberService.getMemberById(memberId)).willReturn(member);
        given(checkAdminService.isAdmin(memberId)).willReturn(false);

        // 기존에 A 레코드가 존재함
        given(haveSubDomainService.getSubDomainDTOs(fullDomain)).willReturn(List.of(
                new SubDomainDto(fullDomain, "A", "1.2.3.4")
        ));
        given(haveSubDomainService.isOwnerOfDomain(member, fullDomain)).willReturn(true);
        given(haveSubDomainService.getExpiryDate(member, fullDomain)).willReturn(LocalDate.now().plusMonths(6));

        // 기존 A 레코드 엔티티
        HaveSubDomain oldRecord = HaveSubDomain.builder()
                .id(100L)
                .member(member)
                .fullDomain(fullDomain)
                .recordType("A")
                .content("1.2.3.4")
                .expiryDate(LocalDate.now().plusMonths(6))
                .build();
        given(haveSubDomainService.getMemberSubDomainsByFullDomain(member, fullDomain)).willReturn(List.of(oldRecord));

        // 신규 CNAME 엔티티
        HaveSubDomain newCname = HaveSubDomain.builder()
                .id(200L)
                .member(member)
                .fullDomain(fullDomain)
                .recordType("CNAME")
                .content("target.example.com.")
                .expiryDate(LocalDate.now().plusMonths(6))
                .build();
        doReturn(newCname).when(haveSubDomainService)
                .newHaveSubDomain(any(), any(), eq("CNAME"), any(), any());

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
        pdnsService.addRecord(subDomain, zone, "CNAME", "target.example.com", memberId);

        // then 검증:
        // 1. 기존 레코드 삭제 호출 확인
        verify(haveSubDomainService).deleteSubDomains(List.of(oldRecord));
        // 2. 신규 CNAME 엔티티 ACTIVE 확정 확인
        verify(haveSubDomainService).setStatusActivity(newCname);
        // 3. 복원 로직(newHaveSubDomain with 'A')은 절대 호출되지 않았어야 함
        verify(haveSubDomainService, never()).newHaveSubDomain(eq(member), eq(fullDomain), eq("A"), any(), any());
    }
}
