package top.nulldns.subdns.common.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MaintenanceFilterTest {

    @Mock
    private MaintenanceModeService maintenanceModeService;

    @Mock
    private CheckAdminService checkAdminService;

    @Test
    @DisplayName("점검 OFF 시 모든 요청을 통과시킨다")
    void doFilter_PassesThroughWhenMaintenanceDisabled() throws Exception {
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(false);
        MaintenanceFilter filter = new MaintenanceFilter(maintenanceModeService, checkAdminService);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/domains");
        req.addHeader("Accept", "text/html");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(req, res, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(res.getRedirectedUrl()).isNull();
    }

    @Test
    @DisplayName("점검 ON 시 비관리자 HTML 요청은 세션을 생성하지 않고 /maintenance로 리다이렉트한다")
    void doFilter_RedirectsNonAdminHtmlToMaintenanceWithoutCreatingSession() throws Exception {
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);
        MaintenanceFilter filter = new MaintenanceFilter(maintenanceModeService, checkAdminService);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/domains");
        req.addHeader("Accept", "text/html,application/xhtml+xml");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(req, res, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(res.getStatus()).isEqualTo(302);
        assertThat(res.getRedirectedUrl()).isEqualTo("/maintenance");
        assertThat(req.getSession(false)).isNull();
    }

    @Test
    @DisplayName("점검 ON 시 비관리자 API 요청은 503 UTF-8 JSON과 Retry-After 헤더를 반환한다")
    void doFilter_Returns503JsonForNonAdminApi() throws Exception {
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);
        when(maintenanceModeService.getState()).thenReturn(
                new MaintenanceModeService.MaintenanceState(true, "시스템 점검 중", "2026-12-27T04:00")
        );
        MaintenanceFilter filter = new MaintenanceFilter(maintenanceModeService, checkAdminService);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/my-domains");
        req.addHeader("Accept", "application/json");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(req, res, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(res.getStatus()).isEqualTo(503);
        assertThat(res.getHeader("Retry-After")).isEqualTo("300");
        assertThat(res.getContentType()).isEqualTo("application/json;charset=UTF-8");
        assertThat(res.getContentAsString())
                .contains("\"error\":\"Service Unavailable\"")
                .contains("\"message\":\"시스템 점검 중\"")
                .contains("\"expectedEnd\":\"2026-12-27 04:00 (KST)\"");
        assertThat(req.getSession(false)).isNull();
    }

    @Test
    @DisplayName("점검 ON 시 관리자 세션 요청은 정상 통과한다")
    void doFilter_AllowsAdminSession() throws Exception {
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);
        when(checkAdminService.isAdmin(10L)).thenReturn(true);
        MaintenanceFilter filter = new MaintenanceFilter(maintenanceModeService, checkAdminService);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/admin");
        req.addHeader("Accept", "text/html");
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("userId", 10L);
        req.setSession(session);
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(req, res, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(res.getRedirectedUrl()).isNull();
    }

    @Test
    @DisplayName("점검 ON 시 예외 경로(/maintenance, /health, /login, OAuth2, 정적 리소스 등)는 통과시킨다")
    void doFilter_AllowsExcludedPaths() throws Exception {
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);
        MaintenanceFilter filter = new MaintenanceFilter(maintenanceModeService, checkAdminService);

        String[] allowedUris = {
                "/maintenance",
                "/health",
                "/login",
                "/oauth2/authorization/github",
                "/login/oauth2/code/github",
                "/run-login",
                "/logout",
                "/error",
                "/favicon.ico",
                "/css/style.css",
                "/js/app.js",
                "/assets/logo.png",
                "/ObS/css/style.css",
                "/robots.txt",
                "/sitemap.xml",
                "/naver114d2366f4787248382a17a44f17b76b.html"
        };

        for (String uri : allowedUris) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
            req.addHeader("Accept", "text/html");
            MockHttpServletResponse res = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(req, res, chain);

            assertThat(chain.getRequest())
                    .as("예외 경로는 통과해야 함: %s", uri)
                    .isNotNull();
        }
    }
}
