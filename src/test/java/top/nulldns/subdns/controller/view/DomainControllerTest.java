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
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.UserDomainService;
import top.nulldns.subdns.service.domain.UserService;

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
    @DisplayName("domainDetail: 파라미터 없을 때 isNew=true 로 뷰 반환")
    void domainDetail_NoParams_ReturnsDetailView() throws Exception {
        mockMvc.perform(get("/domains/detail"))
                .andExpect(status().isOk())
                .andExpect(view().name("domainDetail"))
                .andExpect(model().attribute("isNew", true));
    }

    @Test
    @DisplayName("domainDetail: 파라미터 있고 미로그인 시 /login 으로 리다이렉트")
    void domainDetail_NotLoggedIn_RedirectsLogin() throws Exception {
        mockMvc.perform(get("/domains/detail")
                        .param("subDomain", "test")
                        .param("zone", "nulldns.top"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    @Test
    @DisplayName("domainDetail: 소유자인 경우 isNew=false 로 뷰 반환")
    void domainDetail_IsOwner_ReturnsDetailViewWithIsNewFalse() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.isOwnerOfDomain(user, "test", "nulldns.top")).willReturn(true);
        given(userDomainService.canAddSubDomain("test", "nulldns.top")).willReturn(false);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "test")
                        .param("zone", "nulldns.top"))
                .andExpect(status().isOk())
                .andExpect(view().name("domainDetail"))
                .andExpect(model().attribute("isNew", false))
                .andExpect(model().attribute("subDomain", "test"))
                .andExpect(model().attribute("zone", "nulldns.top"));
    }

    @Test
    @DisplayName("domainDetail: 신규 도메인인 경우 isNew=true 로 뷰 반환")
    void domainDetail_CanAdd_ReturnsDetailViewWithIsNewTrue() throws Exception {
        MockHttpSession session = createLoggedInSession(1L);
        User user = User.builder().id(1L).build();
        given(userService.getUserById(1L)).willReturn(user);
        given(userDomainService.isOwnerOfDomain(user, "test", "nulldns.top")).willReturn(false);
        given(userDomainService.canAddSubDomain("test", "nulldns.top")).willReturn(true);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "test")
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
        given(userDomainService.isOwnerOfDomain(user, "taken", "nulldns.top")).willReturn(false);
        given(userDomainService.canAddSubDomain("taken", "nulldns.top")).willReturn(false);

        mockMvc.perform(get("/domains/detail")
                        .session(session)
                        .param("subDomain", "taken")
                        .param("zone", "nulldns.top"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/domains"));
    }
}
