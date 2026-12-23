package top.nulldns.subdns.controller.view;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.facade.PDNSService;

import java.util.NoSuchElementException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@ExtendWith(MockitoExtension.class)
class DomainControllerTest {

    private MockMvc mockMvc;

    @Mock
    private UserService userService;

    @Mock
    private UserDomainService userDomainService;

    @Mock
    private PDNSService pdnsService;

    @Mock
    private CheckAdminService checkAdminService;

    @InjectMocks
    private DomainController domainController;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(domainController).build();
    }

    private MockHttpSession createLoggedInSession(Long userId) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("userId", userId);
        session.setAttribute("id", "testuser");
        return session;
    }

    @Test
    @DisplayName("domains: 도메인 목록 뷰 템플릿 반환")
    void domains_ReturnsDomainListView() throws Exception {
        mockMvc.perform(get("/domains"))
                .andExpect(status().isOk())
                .andExpect(view().name("domainList"));
    }

    @Test
    @DisplayName("domainDetail: 미로그인 상태에서 파라미터 없이 접근 시 /login 으로 리다이렉트")
    void domainDetail_NoParamsNotLoggedIn_RedirectsLogin() throws Exception {
        mockMvc.perform(get("/domains/detail"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    @Test
    @DisplayName("domainDetail: 로그인 상태에서 파라미터 없이 접근 시 /domains 로 리다이렉트")
    void domainDetail_NoParamsLoggedIn_RedirectsDomains() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);

        mockMvc.perform(get("/domains/detail").session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/domains"));
    }

    @Test
    @DisplayName("domainDetail: 파라미터 있고 미로그인 시 /login 으로 리다이렉트")
    void domainDetail_NotLoggedIn_RedirectsLogin() throws Exception {
        mockMvc.perform(get("/domains/detail")
                        .param("subDomain", "myhost")
                        .param("zone", "nulldns.top"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    @Test
    @DisplayName("domainDetail: 삭제된 유저이면 세션 무효화 후 /login 으로 리다이렉트")
    void domainDetail_DeletedUser_InvalidatesSessionAndRedirectsLogin() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        given(userService.getUserById(1L)).willThrow(new NoSuchElementException("없는 계정"));

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "myhost")
                        .param("zone", "nulldns.top"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));

        assertTrue(session.isInvalid());
    }

    @Test
    @DisplayName("domainDetail: 소유자인 경우 isNew=false 로 뷰 반환")
    void domainDetail_IsOwner_ReturnsDetailViewWithIsNewFalse() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        UserDomain owned = UserDomain.builder()
                .id(10L).user(user).label("myhost").zone("nulldns.top").status(Status.ACTIVE).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(user, FullDomain.of("myhost", "nulldns.top")))
                .willReturn(Optional.of(owned));

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "myhost")
                        .param("zone", "nulldns.top"))
                .andExpect(status().isOk())
                .andExpect(view().name("domainDetail"))
                .andExpect(model().attribute("isNew", false))
                .andExpect(model().attribute("subDomain", "myhost"))
                .andExpect(model().attribute("zone", "nulldns.top"))
                .andExpect(model().attribute("recordTypes", RecordType.values()));
    }

    @Test
    @DisplayName("domainDetail: 소유 도메인이 DELETE_PENDING 상태이면 /domains 로 리다이렉트")
    void domainDetail_DeletePendingOwned_RedirectsDomains() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        UserDomain deleting = UserDomain.builder()
                .id(10L).user(user).label("myhost").zone("nulldns.top").status(Status.DELETE_PENDING).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(user, FullDomain.of("myhost", "nulldns.top")))
                .willReturn(Optional.of(deleting));

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "myhost")
                        .param("zone", "nulldns.top"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/domains"));
    }

    @Test
    @DisplayName("domainDetail: 신규 도메인인 경우 isNew=true 로 뷰 반환")
    void domainDetail_CanAdd_ReturnsDetailViewWithIsNewTrue() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(user, FullDomain.of("myhost", "nulldns.top")))
                .willReturn(Optional.empty());
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.isAllowZone(DomainZone.of("nulldns.top"))).willReturn(true);
        given(userDomainService.canAddSubDomain(FullDomain.of("myhost", "nulldns.top"))).willReturn(true);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "myhost")
                        .param("zone", "nulldns.top"))
                .andExpect(status().isOk())
                .andExpect(view().name("domainDetail"))
                .andExpect(model().attribute("isNew", true))
                .andExpect(model().attribute("recordTypes", RecordType.values()));
    }

    @Test
    @DisplayName("domainDetail: 비허용 zone 신규 진입 시 /domains 로 리다이렉트")
    void domainDetail_NotAllowedZone_RedirectsDomains() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(user, FullDomain.of("myhost", "invalid.zone")))
                .willReturn(Optional.empty());
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.isAllowZone(DomainZone.of("invalid.zone"))).willReturn(false);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "myhost")
                        .param("zone", "invalid.zone"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/domains"));
    }

    @Test
    @DisplayName("domainDetail: 일반 사용자가 금지어 라벨로 신규 진입 시 /domains 로 리다이렉트")
    void domainDetail_BlockedLabelNormalUser_RedirectsDomains() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(user, FullDomain.of("admin", "nulldns.top")))
                .willReturn(Optional.empty());
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.isAllowZone(DomainZone.of("nulldns.top"))).willReturn(true);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "admin")
                        .param("zone", "nulldns.top"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/domains"));
    }

    @Test
    @DisplayName("domainDetail: 관리자는 금지어/특수 라벨 신규 진입이 허용된다")
    void domainDetail_BlockedLabelAdmin_ReturnsDetailView() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(user, FullDomain.of("admin", "nulldns.top")))
                .willReturn(Optional.empty());
        given(checkAdminService.isAdmin(1L)).willReturn(true);
        given(pdnsService.isAllowZone(DomainZone.of("nulldns.top"))).willReturn(true);
        given(userDomainService.canAddSubDomain(FullDomain.of("admin", "nulldns.top"))).willReturn(true);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "admin")
                        .param("zone", "nulldns.top"))
                .andExpect(status().isOk())
                .andExpect(view().name("domainDetail"))
                .andExpect(model().attribute("isNew", true));
    }

    @Test
    @DisplayName("domainDetail: 타인 소유이고 등록 불가 시 /domains 로 리다이렉트")
    void domainDetail_NotOwnerAndCannotAdd_RedirectsDomains() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(user, FullDomain.of("taken", "nulldns.top")))
                .willReturn(Optional.empty());
        given(checkAdminService.isAdmin(1L)).willReturn(false);
        given(pdnsService.isAllowZone(DomainZone.of("nulldns.top"))).willReturn(true);
        given(userDomainService.canAddSubDomain(FullDomain.of("taken", "nulldns.top"))).willReturn(false);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "taken")
                        .param("zone", "nulldns.top"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/domains"));
    }

    @Test
    @DisplayName("domainDetail: 유효하지 않은 도메인 파라미터 시 /domains 로 리다이렉트")
    void domainDetail_InvalidParams_RedirectsDomains() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "bad!@#")
                        .param("zone", "nulldns.top"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/domains"));
    }

    @Test
    @DisplayName("domainDetail: 대문자 파라미터 시 정규화된 값을 모델에 전달한다")
    void domainDetail_UppercaseParams_PassesNormalizedModelAttributes() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        UserDomain owned = UserDomain.builder()
                .id(10L).user(user).label("myhost").zone("nulldns.top").status(Status.ACTIVE).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.getUserDomain(user, FullDomain.of("myhost", "nulldns.top")))
                .willReturn(Optional.of(owned));

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "MyHost")
                        .param("zone", "NullDNS.Top"))
                .andExpect(status().isOk())
                .andExpect(view().name("domainDetail"))
                .andExpect(model().attribute("subDomain", "myhost"))
                .andExpect(model().attribute("zone", "nulldns.top"));
    }
}
