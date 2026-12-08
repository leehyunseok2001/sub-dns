package top.nulldns.subdns.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

        verify(userDomainService).renewDate(user, "test", "nulldns.top");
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

        verify(pdnsService).deleteSubRecord(user, "test", "nulldns.top");
    }

    @Test
    @DisplayName("deleteRecord: 도메인이 없으면 403 반환")
    void deleteRecord_NoSuchElementException_ReturnsForbidden() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        willThrow(new NoSuchElementException()).given(pdnsService).deleteSubRecord(user, "test", "nulldns.top");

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
        given(userDomainService.isOwnerOfDomain(user, "sub", "nulldns.top")).willReturn(true);

        List<SubDomainDto> records = List.of(
                new SubDomainDto("sub.nulldns.top", "A", "1.2.3.4")
        );
        given(domainRecordService.getRecordDTOs("sub", "nulldns.top")).willReturn(records);

        mockMvc.perform(get("/api/get-records/Sub/NullDNS.Top").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].fullDomain").value("sub.nulldns.top"))
                .andExpect(jsonPath("$[0].type").value("A"))
                .andExpect(jsonPath("$[0].content").value("1.2.3.4"));
    }

    @Test
    @DisplayName("getRecords: 소유자가 아니고 허용되지 않은 zone이면 400 반환")
    void getRecords_NotOwner_InvalidZone_ReturnsBadRequest() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.isOwnerOfDomain(user, "sub", "invalid.zone")).willReturn(false);
        given(pdnsService.getCachedZoneNames()).willReturn(Set.of(
                PDNSDto.ZoneName.builder().name("nulldns.top").build()
        ));

        mockMvc.perform(get("/api/get-records/sub/invalid.zone").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("getRecords: 소유자가 아니지만 허용된 zone이고 등록 가능하면 빈 리스트 반환")
    void getRecords_NotOwner_CanAdd_ReturnsEmptyList() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.isOwnerOfDomain(user, "available", "nulldns.top")).willReturn(false);
        given(pdnsService.getCachedZoneNames()).willReturn(Set.of(
                PDNSDto.ZoneName.builder().name("nulldns.top").build()
        ));
        given(userDomainService.canAddSubDomain("available", "nulldns.top")).willReturn(true);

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
        given(userDomainService.isOwnerOfDomain(user, "taken", "nulldns.top")).willReturn(false);
        given(pdnsService.getCachedZoneNames()).willReturn(Set.of(
                PDNSDto.ZoneName.builder().name("nulldns.top").build()
        ));
        given(userDomainService.canAddSubDomain("taken", "nulldns.top")).willReturn(false);

        mockMvc.perform(get("/api/get-records/taken/nulldns.top").session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("availableDomains: 도메인 추가 가능 여부 반환")
    void availableDomains_ReturnsCapability() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.getCachedZoneNames()).willReturn(Set.of(
                PDNSDto.ZoneName.builder().name("nulldns.top").build()
        ));
        given(userDomainService.canAddSubDomain("mycoolservice", "nulldns.top")).willReturn(true);

        mockMvc.perform(get("/api/available-domains/mycoolservice").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subDomain").value("mycoolservice"))
                .andExpect(jsonPath("$.zones[0].name").value("nulldns.top"))
                .andExpect(jsonPath("$.zones[0].canAdd").value(true));
    }

    @Test
    @DisplayName("addRecord: 미로그인 시 401 반환")
    void addRecord_NotLoggedIn_ReturnsUnauthorized() throws Exception {
        PDNSDto.AddRecordRequest request = new PDNSDto.AddRecordRequest();
        request.setSubDomain("myhost");
        request.setZone("nulldns.top");
        request.setType("A");
        request.setContent("1.1.1.1");

        mockMvc.perform(post("/api/add-record")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("addRecord: 정상 등록 시 201 Created 반환")
    void addRecord_LoggedIn_ReturnsCreated() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        PDNSDto.AddRecordRequest request = new PDNSDto.AddRecordRequest();
        request.setSubDomain("myhost");
        request.setZone("nulldns.top");
        request.setType("A");
        request.setContent("1.1.1.1");

        mockMvc.perform(post("/api/add-record")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());

        verify(pdnsService).addRecord("myhost", "nulldns.top", "A", "1.1.1.1", 1L);
    }
}
