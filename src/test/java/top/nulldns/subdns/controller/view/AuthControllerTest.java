package top.nulldns.subdns.controller.view;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.ui.ConcurrentModel;
import org.springframework.ui.Model;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.domain.UserService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthControllerTest {

    @Mock
    private UserService userService;

    @Mock
    private MaintenanceModeService maintenanceModeService;

    @Mock
    private CheckAdminService checkAdminService;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("점검 ON 시 비관리자 /run-login은 세션 무효화 및 컨텍스트 초기화 후 /maintenance?denied=login으로 이동한다")
    void runLogin_MaintenanceOnBlocksNonAdmin() {
        OAuth2AuthenticationToken token = mockOAuth2Token("github", "1001");
        SecurityContextHolder.getContext().setAuthentication(token);
        User user = mockActiveUser(10L, "github", "1001");
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);
        when(userService.findUser("github", "1001")).thenReturn(user);
        when(checkAdminService.isAdmin(10L)).thenReturn(false);

        AuthController controller = new AuthController(userService, maintenanceModeService, checkAdminService);
        MockHttpSession session = new MockHttpSession();
        Model model = new ConcurrentModel();

        String view = controller.loginSuccess(token, session, model);

        assertThat(view).isEqualTo("redirect:/maintenance?denied=login");
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("점검 ON 시 미가입자 /run-login은 signup을 노출하지 않고 세션 무효화 후 /maintenance?denied=login으로 이동한다")
    void runLogin_MaintenanceOnBlocksUnregisteredUser() {
        OAuth2AuthenticationToken token = mockOAuth2Token("github", "2002");
        SecurityContextHolder.getContext().setAuthentication(token);
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);
        when(userService.findUser("github", "2002")).thenReturn(null);

        AuthController controller = new AuthController(userService, maintenanceModeService, checkAdminService);
        MockHttpSession session = new MockHttpSession();
        Model model = new ConcurrentModel();

        String view = controller.loginSuccess(token, session, model);

        assertThat(view).isEqualTo("redirect:/maintenance?denied=login");
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("점검 ON 시 관리자 /run-login은 세션 설정 후 /admin으로 리다이렉트한다")
    void runLogin_MaintenanceOnAllowsAdminAndRedirectsToAdmin() {
        OAuth2AuthenticationToken token = mockOAuth2Token("github", "9999");
        User adminUser = mockActiveUser(1L, "github", "9999");
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);
        when(userService.findUser("github", "9999")).thenReturn(adminUser);
        when(checkAdminService.isAdmin(1L)).thenReturn(true);

        AuthController controller = new AuthController(userService, maintenanceModeService, checkAdminService);
        MockHttpSession session = new MockHttpSession();
        Model model = new ConcurrentModel();

        String view = controller.loginSuccess(token, session, model);

        assertThat(view).isEqualTo("redirect:/admin");
        assertThat(session.isInvalid()).isFalse();
        assertThat(session.getAttribute("userId")).isEqualTo(1L);
        assertThat(session.getAttribute("id")).isEqualTo("github9999");
    }

    @Test
    @DisplayName("점검 ON 시 POST /signup은 가입을 차단하고 세션 무효화 후 /maintenance?denied=login으로 이동한다")
    void signupPost_MaintenanceOnBlocksSignup() {
        OAuth2AuthenticationToken token = mockOAuth2Token("google", "3003");
        SecurityContextHolder.getContext().setAuthentication(token);
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);

        AuthController controller = new AuthController(userService, maintenanceModeService, checkAdminService);
        MockHttpSession session = new MockHttpSession();

        String view = controller.signupPost(token, session);

        assertThat(view).isEqualTo("redirect:/maintenance?denied=login");
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(userService, never()).signup("google", "3003");
    }

    private OAuth2AuthenticationToken mockOAuth2Token(String provider, String providerId) {
        OAuth2AuthenticationToken token = mock(OAuth2AuthenticationToken.class);
        org.mockito.Mockito.lenient().when(token.getAuthorizedClientRegistrationId()).thenReturn(provider);
        org.mockito.Mockito.lenient().when(token.getName()).thenReturn(providerId);
        return token;
    }

    private User mockActiveUser(Long id, String provider, String providerId) {
        User user = mock(User.class);
        org.mockito.Mockito.lenient().when(user.getId()).thenReturn(id);
        org.mockito.Mockito.lenient().when(user.getProvider()).thenReturn(provider);
        org.mockito.Mockito.lenient().when(user.getProviderId()).thenReturn(providerId);
        org.mockito.Mockito.lenient().when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        return user;
    }
}
