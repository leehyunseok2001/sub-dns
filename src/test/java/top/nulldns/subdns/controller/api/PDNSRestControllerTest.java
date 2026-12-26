package top.nulldns.subdns.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.dto.PDNSDto;
import top.nulldns.subdns.dto.SubDomainDto;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.DomainRecordService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.facade.PDNSService;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PDNSRestControllerTest {

    private MockMvc mockMvc;

    @Mock
    private PDNSService pdnsService;

    @Mock
    private UserDomainService userDomainService;

    @Mock
    private DomainRecordService domainRecordService;

    @Mock
    private UserService userService;

    @Mock
    private CheckAdminService checkAdminService;

    @InjectMocks
    private PDNSRestController pdnsRestController;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(pdnsRestController).build();
    }

    private MockHttpSession createLoggedInSession(Long userId) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("userId", userId);
        session.setAttribute("id", "testuser");
        return session;
    }

    @Test
    @DisplayName("updateRecord: 미로그인 시 401 반환")
    void updateRecord_NotLoggedIn_ReturnsUnauthorized() throws Exception {
        mockMvc.perform(patch("/api/update-record/test/nulldns.top"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("updateRecord: 로그인 상태에서 정상 갱신 시 200 반환")
    void updateRecord_LoggedIn_ReturnsOk() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);

        mockMvc.perform(patch("/api/update-record/test/nulldns.top").session(session))
                .andExpect(status().isOk());

        verify(userDomainService).renewDate(user, FullDomain.of("test", "nulldns.top"));
    }

    @Test
    @DisplayName("updateRecord: 유효하지 않은 라벨/존이면 400 반환")
    void updateRecord_InvalidDomain_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);

        mockMvc.perform(patch("/api/update-record/{subDomain}/{zone}", "bad!@#", "nulldns.top").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("updateRecord: 만료일 캐시 누락(IllegalArgumentException) 시 400이 아닌 500 반환")
    void updateRecord_ExpiryCacheMissingIllegalArgument_ReturnsInternalServerError() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        willThrow(new IllegalArgumentException("Invalid domain: nulldns.top"))
                .given(userDomainService).renewDate(user, FullDomain.of("test", "nulldns.top"));

        mockMvc.perform(patch("/api/update-record/test/nulldns.top").session(session))
                .andExpect(status().isInternalServerError());
    }

    @Test
    @DisplayName("updateRecord: 갱신 가능 기간 미도래(ResponseStatusException 400)는 400 반환 유지")
    void updateRecord_NotRenewableResponseStatusException_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        willThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "갱신 가능 날짜가 아직 도래하지 않았습니다."))
                .given(userDomainService).renewDate(user, FullDomain.of("test", "nulldns.top"));

        mockMvc.perform(patch("/api/update-record/test/nulldns.top").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("deleteRecord: 미로그인 시 401 반환")
    void deleteRecord_NotLoggedIn_ReturnsUnauthorized() throws Exception {
        mockMvc.perform(delete("/api/delete-record/test/nulldns.top"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("deleteRecord: 정상 삭제 시 204 반환")
    void deleteRecord_LoggedIn_ReturnsNoContent() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);

        mockMvc.perform(delete("/api/delete-record/test/nulldns.top").session(session))
                .andExpect(status().isNoContent());

        verify(pdnsService).deleteSubRecord(user, FullDomain.of("test", "nulldns.top"));
    }

    @Test
    @DisplayName("deleteRecord: 유효하지 않은 라벨/존이면 500이 아닌 400 반환")
    void deleteRecord_InvalidDomain_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);

        mockMvc.perform(delete("/api/delete-record/{subDomain}/{zone}", "bad!@#", "nulldns.top").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("deleteRecord: 도메인이 없으면 403 반환")
    void deleteRecord_NoSuchElementException_ReturnsForbidden() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        willThrow(new NoSuchElementException()).given(pdnsService).deleteSubRecord(user, FullDomain.of("test", "nulldns.top"));

        mockMvc.perform(delete("/api/delete-record/test/nulldns.top").session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("myDomains: 미로그인 시 401 반환")
    void myDomains_NotLoggedIn_ReturnsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/my-domains"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("myDomains: 보유 도메인이 없으면 404 반환")
    void myDomains_Empty_ReturnsNotFound() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(userDomainService.getUserDomains(1L)).willReturn(Collections.emptyList());

        mockMvc.perform(get("/api/my-domains").session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("myDomains: 보유 도메인 목록 정상 반환")
    void myDomains_HasDomains_ReturnsList() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        LocalDate expiry = LocalDate.of(2026, 12, 31);
        List<UserDomain> domains = List.of(
                UserDomain.builder().id(1L).label("sub1").zone("nulldns.top").expiryDate(expiry).status(Status.ACTIVE).build(),
                UserDomain.builder().id(2L).label("sub2").zone("nulldns.top").expiryDate(expiry).status(Status.ACTIVE).build()
        );
        given(userDomainService.getUserDomains(1L)).willReturn(domains);

        mockMvc.perform(get("/api/my-domains").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].subDomain").value("sub1"))
                .andExpect(jsonPath("$[0].zone").value("nulldns.top"))
                .andExpect(jsonPath("$[1].subDomain").value("sub2"));
    }

    @Test
    @DisplayName("getRecords: 미로그인 시 401 반환")
    void getRecords_NotLoggedIn_ReturnsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/get-records/sub/nulldns.top"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("getRecords: 공백 파라미터이면 400 반환")
    void getRecords_BlankParam_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);

        mockMvc.perform(get("/api/get-records/ /nulldns.top").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("getRecords: 삭제된 유저이면 세션 무효화 후 401 반환")
    void getRecords_DeletedUser_ReturnsUnauthorized() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(userService.getUserById(1L)).willThrow(new NoSuchElementException("없는 계정"));

        mockMvc.perform(get("/api/get-records/sub/nulldns.top").session(session))
                .andExpect(status().isUnauthorized());

        assertTrue(session.isInvalid());
    }

    @Test
    @DisplayName("getRecords: 소유자이면 정규화 후 레코드 목록 반환")
    void getRecords_IsOwner_ReturnsRecords() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.isOwnerOfDomain(user, FullDomain.of("sub", "nulldns.top"))).willReturn(true);

        List<SubDomainDto> records = List.of(
                new SubDomainDto("sub.nulldns.top", RecordType.A, "1.2.3.4", 3600, Status.ACTIVE)
        );
        given(domainRecordService.getRecordDTOs(FullDomain.of("sub", "nulldns.top"))).willReturn(records);

        mockMvc.perform(get("/api/get-records/Sub/NullDNS.Top").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].fullDomain").value("sub.nulldns.top"))
                .andExpect(jsonPath("$[0].type").value("A"))
                .andExpect(jsonPath("$[0].content").value("1.2.3.4"))
                .andExpect(jsonPath("$[0].ttl").value(3600))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"));
    }

    @Test
    @DisplayName("getRecords: 소유자가 아니고 허용되지 않은 zone이면 400 반환")
    void getRecords_NotOwner_InvalidZone_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.isOwnerOfDomain(user, FullDomain.of("sub", "invalid.zone"))).willReturn(false);
        given(pdnsService.isAllowZone(DomainZone.of("invalid.zone"))).willReturn(false);

        mockMvc.perform(get("/api/get-records/sub/invalid.zone").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("getRecords: 소유자가 아니지만 허용된 zone이고 등록 가능하면 빈 리스트 반환")
    void getRecords_NotOwner_CanAdd_ReturnsEmptyList() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.isOwnerOfDomain(user, FullDomain.of("available", "nulldns.top"))).willReturn(false);
        given(pdnsService.isAllowZone(DomainZone.of("nulldns.top"))).willReturn(true);
        given(userDomainService.canAddSubDomain(FullDomain.of("available", "nulldns.top"))).willReturn(true);

        mockMvc.perform(get("/api/get-records/available/nulldns.top").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("getRecords: 소유자도 아니고 등록도 불가능하면 403 반환")
    void getRecords_NotOwner_CannotAdd_ReturnsForbidden() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.isOwnerOfDomain(user, FullDomain.of("taken", "nulldns.top"))).willReturn(false);
        given(pdnsService.isAllowZone(DomainZone.of("nulldns.top"))).willReturn(true);
        given(userDomainService.canAddSubDomain(FullDomain.of("taken", "nulldns.top"))).willReturn(false);

        mockMvc.perform(get("/api/get-records/taken/nulldns.top").session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("availableDomains: 도메인 추가 가능 여부 반환")
    void availableDomains_ReturnsCapability() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.getCachedZones()).willReturn(Set.of(DomainZone.of("nulldns.top")));
        given(userDomainService.canAddSubDomain(FullDomain.of("mycoolservice", "nulldns.top"))).willReturn(true);

        mockMvc.perform(get("/api/available-domains/mycoolservice").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subDomain").value("mycoolservice"))
                .andExpect(jsonPath("$.zones[0].name").value("nulldns.top"))
                .andExpect(jsonPath("$.zones[0].canAdd").value(true));
    }

    @Test
    @DisplayName("availableDomains: 비로그인 요청 시 새 HttpSession을 생성하지 않고 가능 여부를 반환한다")
    void availableDomains_AnonymousRequest_ReturnsCapabilityWithoutCreatingSession() throws Exception {
        given(checkAdminService.isAdmin(null)).willReturn(false);
        given(pdnsService.getCachedZones()).willReturn(Set.of(DomainZone.of("nulldns.top")));
        given(userDomainService.canAddSubDomain(FullDomain.of("mycoolservice", "nulldns.top"))).willReturn(true);

        MvcResult result = mockMvc.perform(get("/api/available-domains/mycoolservice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subDomain").value("mycoolservice"))
                .andExpect(jsonPath("$.zones[0].name").value("nulldns.top"))
                .andExpect(jsonPath("$.zones[0].canAdd").value(true))
                .andReturn();

        assertNull(result.getRequest().getSession(false));
    }

    @Test
    @DisplayName("availableDomains: 특수문자 라벨도 400이 아닌 200 OK와 canAdd=false를 반환한다")
    void availableDomains_InvalidLabel_ReturnsOkWithCanAddFalse() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.getCachedZones()).willReturn(Set.of(DomainZone.of("nulldns.top")));

        mockMvc.perform(get("/api/available-domains/my@bad").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subDomain").value("my@bad"))
                .andExpect(jsonPath("$.zones[0].name").value("nulldns.top"))
                .andExpect(jsonPath("$.zones[0].canAdd").value(false));
    }

    @Test
    @DisplayName("availableDomains: 63자 라벨과 긴 존 조합이 253자를 초과해도 200 OK와 canAdd=false를 반환한다")
    void availableDomains_TotalLengthExceeds253_ReturnsOkWithCanAddFalse() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        String label63 = "a".repeat(63);
        String zone190 = "b".repeat(63) + "." + "c".repeat(62) + "." + "d".repeat(63);
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.getCachedZones()).willReturn(Set.of(DomainZone.of(zone190)));

        mockMvc.perform(get("/api/available-domains/" + label63).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zones[0].name").value(zone190))
                .andExpect(jsonPath("$.zones[0].canAdd").value(false));
    }

    @Test
    @DisplayName("availableDomains: 일반 사용자는 다단계/와일드카드 라벨이 200 OK와 canAdd=false로 차단된다")
    void availableDomains_NormalUserMultiLevelOrWildcard_ReturnsCanAddFalse() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.getCachedZones()).willReturn(Set.of(DomainZone.of("nulldns.top")));

        mockMvc.perform(get("/api/available-domains/{subDomain}", "*.sub").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zones[0].canAdd").value(false));

        mockMvc.perform(get("/api/available-domains/{subDomain}", "a.b").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zones[0].canAdd").value(false));
    }

    @Test
    @DisplayName("availableDomains: 관리자는 다단계/와일드카드 라벨이 등록 가능하면 canAdd=true를 반환한다")
    void availableDomains_AdminMultiLevelOrWildcard_ReturnsCanAddTrue() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(checkAdminService.isAdmin(1L)).willReturn(true);
        given(pdnsService.getCachedZones()).willReturn(Set.of(DomainZone.of("nulldns.top")));
        given(userDomainService.canAddSubDomain(FullDomain.of("*.sub", "nulldns.top"))).willReturn(true);
        given(userDomainService.canAddSubDomain(FullDomain.of("a.b", "nulldns.top"))).willReturn(true);

        mockMvc.perform(get("/api/available-domains/{subDomain}", "*.sub").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zones[0].canAdd").value(true));

        mockMvc.perform(get("/api/available-domains/{subDomain}", "a.b").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zones[0].canAdd").value(true));
    }

    @Test
    @DisplayName("syncRecords: 미로그인 시 401 반환")
    void syncRecords_NotLoggedIn_ReturnsUnauthorized() throws Exception {
        PDNSDto.RecordItem item = new PDNSDto.RecordItem();
        item.setType("A");
        item.setContent("1.1.1.1");
        PDNSDto.SyncRecordsRequest request = new PDNSDto.SyncRecordsRequest();
        request.setSubDomain("myhost");
        request.setZone("nulldns.top");
        request.setRecords(List.of(item));

        mockMvc.perform(put("/api/records")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("syncRecords: 소문자·공백 포함 타입도 RecordType으로 정규화되어 200 OK 반환")
    void syncRecords_LowercaseAndTrimmedType_ReturnsOk() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        PDNSDto.RecordItem item = new PDNSDto.RecordItem();
        item.setType(" a ");
        item.setContent("1.1.1.1");
        PDNSDto.SyncRecordsRequest request = new PDNSDto.SyncRecordsRequest();
        request.setSubDomain("myhost");
        request.setZone("nulldns.top");
        request.setRecords(List.of(item));

        mockMvc.perform(put("/api/records")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        verify(pdnsService).syncRecords(
                eq(FullDomain.of("myhost", "nulldns.top")),
                eq(java.util.Map.of(RecordType.A, "1.1.1.1")),
                eq(1L)
        );
    }

    @Test
    @DisplayName("syncRecords: 미지원·공백·null 타입 요청 시 서비스 미호출 및 400 Bad Request 반환")
    void syncRecords_InvalidRecordType_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);

        for (String invalidType : new String[]{"MX", "   ", null}) {
            PDNSDto.RecordItem item = new PDNSDto.RecordItem();
            item.setType(invalidType);
            item.setContent("1.1.1.1");
            PDNSDto.SyncRecordsRequest request = new PDNSDto.SyncRecordsRequest();
            request.setSubDomain("myhost");
            request.setZone("nulldns.top");
            request.setRecords(List.of(item));

            mockMvc.perform(put("/api/records")
                            .session(session)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isBadRequest());
        }

        verifyNoInteractions(pdnsService);
    }

    @Test
    @DisplayName("syncRecords: 유효하지 않은 라벨/존 요청 시 400 Bad Request 반환")
    void syncRecords_InvalidDomain_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        PDNSDto.RecordItem item = new PDNSDto.RecordItem();
        item.setType("A");
        item.setContent("1.1.1.1");
        PDNSDto.SyncRecordsRequest request = new PDNSDto.SyncRecordsRequest();
        request.setSubDomain("bad..label");
        request.setZone("nulldns.top");
        request.setRecords(List.of(item));

        mockMvc.perform(put("/api/records")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("updateRecord: 분산 락 경합(ConcurrencyFailureException) 시 409 Conflict 반환")
    void updateRecord_ConcurrencyFailure_ReturnsConflict() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        willThrow(new ConcurrencyFailureException("lock"))
                .given(userDomainService).renewDate(user, FullDomain.of("test", "nulldns.top"));

        mockMvc.perform(patch("/api/update-record/test/nulldns.top").session(session))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("updateRecord: 삭제된 유저이면 세션 무효화 후 401 반환")
    void updateRecord_DeletedUser_InvalidatesSessionAndReturnsUnauthorized() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(userService.getUserById(1L)).willThrow(new NoSuchElementException("없는 계정"));

        mockMvc.perform(patch("/api/update-record/test/nulldns.top").session(session))
                .andExpect(status().isUnauthorized());

        assertTrue(session.isInvalid());
    }

    @Test
    @DisplayName("deleteRecord: 분산 락 경합(ConcurrencyFailureException) 시 409 Conflict 반환")
    void deleteRecord_ConcurrencyFailure_ReturnsConflict() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        willThrow(new ConcurrencyFailureException("lock"))
                .given(pdnsService).deleteSubRecord(user, FullDomain.of("test", "nulldns.top"));

        mockMvc.perform(delete("/api/delete-record/test/nulldns.top").session(session))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("deleteRecord: 삭제된 유저이면 세션 무효화 후 401 반환")
    void deleteRecord_DeletedUser_InvalidatesSessionAndReturnsUnauthorized() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(userService.getUserById(1L)).willThrow(new NoSuchElementException("없는 계정"));

        mockMvc.perform(delete("/api/delete-record/test/nulldns.top").session(session))
                .andExpect(status().isUnauthorized());

        assertTrue(session.isInvalid());
    }

    @Test
    @DisplayName("syncRecords: 분산 락 경합(ConcurrencyFailureException) 시 409 Conflict 반환")
    void syncRecords_ConcurrencyFailure_ReturnsConflict() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        PDNSDto.RecordItem item = new PDNSDto.RecordItem();
        item.setType("A");
        item.setContent("1.1.1.1");
        PDNSDto.SyncRecordsRequest request = new PDNSDto.SyncRecordsRequest();
        request.setSubDomain("myhost");
        request.setZone("nulldns.top");
        request.setRecords(List.of(item));

        willThrow(new ConcurrencyFailureException("lock"))
                .given(pdnsService).syncRecords(
                        eq(FullDomain.of("myhost", "nulldns.top")),
                        eq(java.util.Map.of(RecordType.A, "1.1.1.1")),
                        eq(1L));

        mockMvc.perform(put("/api/records")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("myDomains: DELETE_PENDING 도메인은 제외하고 반환한다")
    void myDomains_FiltersDeletePendingDomains() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        LocalDate expiry = LocalDate.of(2026, 12, 31);
        List<UserDomain> domains = List.of(
                UserDomain.builder().id(1L).label("active1").zone("nulldns.top").expiryDate(expiry).status(Status.ACTIVE).build(),
                UserDomain.builder().id(2L).label("deleting1").zone("nulldns.top").expiryDate(expiry).status(Status.DELETE_PENDING).build()
        );
        given(userDomainService.getUserDomains(1L)).willReturn(domains);

        mockMvc.perform(get("/api/my-domains").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].subDomain").value("active1"))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"));
    }

    @Test
    @DisplayName("myDomains: 모든 보유 도메인이 DELETE_PENDING이면 404 반환")
    void myDomains_AllDeletePending_ReturnsNotFound() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        LocalDate expiry = LocalDate.of(2026, 12, 31);
        List<UserDomain> domains = List.of(
                UserDomain.builder().id(2L).label("deleting1").zone("nulldns.top").expiryDate(expiry).status(Status.DELETE_PENDING).build()
        );
        given(userDomainService.getUserDomains(1L)).willReturn(domains);

        mockMvc.perform(get("/api/my-domains").session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("syncRecords: 정상 일괄 동기화 요청 시 200 반환")
    void syncRecords_Success_ReturnsOk() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        PDNSDto.RecordItem aItem = new PDNSDto.RecordItem();
        aItem.setType("A");
        aItem.setContent("1.2.3.4");
        PDNSDto.RecordItem txtItem = new PDNSDto.RecordItem();
        txtItem.setType("TXT");
        txtItem.setContent("\"hello\"");

        PDNSDto.SyncRecordsRequest request = new PDNSDto.SyncRecordsRequest();
        request.setSubDomain("sub");
        request.setZone("nulldns.top");
        request.setRecords(List.of(aItem, txtItem));

        mockMvc.perform(put("/api/records")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        verify(pdnsService).syncRecords(
                eq(FullDomain.of("sub", "nulldns.top")),
                eq(java.util.Map.of(RecordType.A, "1.2.3.4", RecordType.TXT, "\"hello\"")),
                eq(1L)
        );
    }

    @Test
    @DisplayName("syncRecords: 중복 타입이 포함되면 400 반환")
    void syncRecords_DuplicateType_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        PDNSDto.RecordItem item1 = new PDNSDto.RecordItem();
        item1.setType("A");
        item1.setContent("1.1.1.1");
        PDNSDto.RecordItem item2 = new PDNSDto.RecordItem();
        item2.setType("A");
        item2.setContent("2.2.2.2");

        PDNSDto.SyncRecordsRequest request = new PDNSDto.SyncRecordsRequest();
        request.setSubDomain("sub");
        request.setZone("nulldns.top");
        request.setRecords(List.of(item1, item2));

        mockMvc.perform(put("/api/records")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());

        verify(pdnsService, never()).syncRecords(any(), any(), any());
    }

    @Test
    @DisplayName("syncRecords: CNAME과 다른 타입이 함께 들어오면 400 반환")
    void syncRecords_CnameWithOtherType_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        PDNSDto.RecordItem item1 = new PDNSDto.RecordItem();
        item1.setType("CNAME");
        item1.setContent("target.example.com");
        PDNSDto.RecordItem item2 = new PDNSDto.RecordItem();
        item2.setType("A");
        item2.setContent("1.1.1.1");

        PDNSDto.SyncRecordsRequest request = new PDNSDto.SyncRecordsRequest();
        request.setSubDomain("sub");
        request.setZone("nulldns.top");
        request.setRecords(List.of(item1, item2));

        willThrow(new IllegalArgumentException("CNAME 레코드는 다른 타입과 공존할 수 없습니다."))
                .given(pdnsService).syncRecords(any(), any(), eq(1L));

        mockMvc.perform(put("/api/records")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }
}
