package top.nulldns.subdns.config;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletPath;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;

import java.lang.reflect.Constructor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SecurityConfigTest {

    @Test
    @DisplayName("단계19: extractOrigin은 staticUrl에서 scheme://host[:port] 출처만 추출한다")
    void extractOrigin_ParsesOriginSafely() {
        assertThat(SecurityConfig.extractOrigin("https://objectstorage.ap-chuncheon-1.oraclecloud.com/n/ns/b/bucket/o/"))
                .isEqualTo("https://objectstorage.ap-chuncheon-1.oraclecloud.com");
        assertThat(SecurityConfig.extractOrigin("http://localhost:8080/static/"))
                .isEqualTo("http://localhost:8080");
        assertThat(SecurityConfig.extractOrigin("")).isEmpty();
        assertThat(SecurityConfig.extractOrigin(null)).isEmpty();
    }

    @Test
    @DisplayName("단계19: CspHeaderFilter는 /admin에 엄격 CSP, 일반 페이지에 Report-Only CSP를 적용한다")
    void cspHeaderFilter_AppliesStrictOnAdminAndReportOnlyOnPublic() throws Exception {
        Class<?> filterClass = Class.forName("top.nulldns.subdns.config.SecurityConfig$CspHeaderFilter");
        Constructor<?> ctor = filterClass.getDeclaredConstructor(String.class);
        ctor.setAccessible(true);
        Filter filter = (Filter) ctor.newInstance("https://cdn.example.com");

        MockHttpServletRequest adminReq = new MockHttpServletRequest("GET", "/admin");
        MockHttpServletResponse adminRes = new MockHttpServletResponse();
        filter.doFilter(adminReq, adminRes, new MockFilterChain());

        assertThat(adminRes.getHeader("Content-Security-Policy"))
                .contains("script-src 'self' https://cdn.example.com")
                .doesNotContain("unsafe-inline");
        assertThat(adminRes.getHeader("Content-Security-Policy-Report-Only")).isNull();

        MockHttpServletRequest homeReq = new MockHttpServletRequest("GET", "/");
        MockHttpServletResponse homeRes = new MockHttpServletResponse();
        filter.doFilter(homeReq, homeRes, new MockFilterChain());

        assertThat(homeRes.getHeader("Content-Security-Policy")).isNull();
        assertThat(homeRes.getHeader("Content-Security-Policy-Report-Only"))
                .contains("https://pagead2.googlesyndication.com");
    }

    @Test
    @DisplayName("구 /test 예외 제거: /test는 일반 Report-Only CSP를 받고 /admin/integration-tests/**는 엄격 CSP 및 비인증 차단 적용")
    void removedTestExemption_AppliesReportOnlyOnTestAndStrictAuthOnAdminIntegrationTests() throws Exception {
        Class<?> filterClass = Class.forName("top.nulldns.subdns.config.SecurityConfig$CspHeaderFilter");
        Constructor<?> ctor = filterClass.getDeclaredConstructor(String.class);
        ctor.setAccessible(true);
        Filter filter = (Filter) ctor.newInstance("https://cdn.example.com");

        MockHttpServletRequest testReq = new MockHttpServletRequest("GET", "/test");
        MockHttpServletResponse testRes = new MockHttpServletResponse();
        filter.doFilter(testReq, testRes, new MockFilterChain());
        assertThat(testRes.getHeader("Content-Security-Policy")).isNull();
        assertThat(testRes.getHeader("Content-Security-Policy-Report-Only"))
                .contains("default-src 'self'");

        MockHttpServletRequest adminItReq = new MockHttpServletRequest("GET", "/admin/integration-tests/meta");
        MockHttpServletResponse adminItRes = new MockHttpServletResponse();
        filter.doFilter(adminItReq, adminItRes, new MockFilterChain());
        assertThat(adminItRes.getHeader("Content-Security-Policy"))
                .contains("script-src 'self' https://cdn.example.com")
                .doesNotContain("unsafe-inline");
        assertThat(adminItRes.getHeader("Content-Security-Policy-Report-Only")).isNull();

        try (AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(MinimalSecurityTestConfig.class, SecurityConfig.class);
            context.refresh();

            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context)
                    .apply(springSecurity())
                    .build();

            mockMvc.perform(get("/test").accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(get("/admin/integration-tests/meta").accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    @DisplayName("비로그인 상태에서 보호·미허용 경로 접근 시 RequestCache가 새 HttpSession을 생성하지 않는다")
    void anonymousProtectedPathRequest_DoesNotCreateSession() throws Exception {
        try (AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(MinimalSecurityTestConfig.class, SecurityConfig.class);
            context.refresh();

            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context)
                    .apply(springSecurity())
                    .build();

            MvcResult htmlResult = mockMvc.perform(get("/wp-login.php").accept(MediaType.TEXT_HTML))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/login"))
                    .andReturn();
            assertThat(htmlResult.getRequest().getSession(false)).isNull();

            MvcResult apiResult = mockMvc.perform(get("/api/my-domains").accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isUnauthorized())
                    .andReturn();
            assertThat(apiResult.getRequest().getSession(false)).isNull();
        }
    }

    @Test
    @DisplayName("점검 ON 시 MaintenanceFilter가 AuthorizationFilter보다 먼저 동작해 보호 경로도 /maintenance·503으로 차단하고 세션을 생성하지 않는다")
    void maintenanceModeOn_BlocksProtectedPathsBeforeAuthorizationWithoutCreatingSession() throws Exception {
        try (AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(MaintenanceSecurityTestConfig.class, SecurityConfig.class);
            context.refresh();

            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context)
                    .apply(springSecurity())
                    .build();

            MvcResult htmlResult = mockMvc.perform(get("/domains").accept(MediaType.TEXT_HTML))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/maintenance"))
                    .andReturn();
            assertThat(htmlResult.getRequest().getSession(false)).isNull();

            MvcResult apiResult = mockMvc.perform(get("/api/my-domains").accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isServiceUnavailable())
                    .andReturn();
            assertThat(apiResult.getRequest().getSession(false)).isNull();
        }
    }

    @Test
    @DisplayName("HTTPS 요청 시 HSTS 헤더는 nulldns.top 본체에만 적용되고 includeSubDomains는 포함하지 않는다")
    void httpsRequest_SetsHstsWithoutIncludeSubDomains() throws Exception {
        try (AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(MinimalSecurityTestConfig.class, SecurityConfig.class, DummyPublicRoutesController.class);
            context.refresh();

            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context)
                    .apply(springSecurity())
                    .build();

            MvcResult result = mockMvc.perform(get("/").secure(true).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isOk())
                    .andReturn();

            String hsts = result.getResponse().getHeader("Strict-Transport-Security");
            assertThat(hsts)
                    .isNotNull()
                    .contains("max-age=31536000")
                    .doesNotContainIgnoringCase("includeSubDomains");
        }
    }

    @Test
    @DisplayName("비로그인 사용자도 공개 SEO 페이지(/guide, /faq)에 세션 생성 없이 접근할 수 있다")
    void anonymousUser_CanAccessGuideAndFaqWithoutSession() throws Exception {
        try (AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(MinimalSecurityTestConfig.class, SecurityConfig.class, DummyPublicRoutesController.class);
            context.refresh();

            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context)
                    .apply(springSecurity())
                    .build();

            MvcResult guideResult = mockMvc.perform(get("/guide").accept(MediaType.TEXT_HTML))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(guideResult.getRequest().getSession(false)).isNull();

            MvcResult faqResult = mockMvc.perform(get("/faq").accept(MediaType.TEXT_HTML))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(faqResult.getRequest().getSession(false)).isNull();
        }
    }

    @RestController
    static class DummyPublicRoutesController {
        @GetMapping("/")
        String home() {
            return "home";
        }

        @GetMapping("/guide")
        String guide() {
            return "guide";
        }

        @GetMapping("/faq")
        String faq() {
            return "faq";
        }
    }

    @Configuration
    @EnableWebMvc
    static class MaintenanceSecurityTestConfig extends MinimalSecurityTestConfig {
        @Bean
        MaintenanceModeService maintenanceModeService() {
            MaintenanceModeService mockService = mock(MaintenanceModeService.class);
            when(mockService.isMaintenanceEnabled()).thenReturn(true);
            when(mockService.getState()).thenReturn(
                    new MaintenanceModeService.MaintenanceState(true, "점검 중", "2026-12-27T04:00")
            );
            return mockService;
        }

        @Bean
        CheckAdminService checkAdminService() {
            return mock(CheckAdminService.class);
        }
    }

    @Configuration
    @EnableWebMvc
    static class MinimalSecurityTestConfig {
        @Bean
        StorageProperties storageProperties() {
            return new StorageProperties();
        }

        @Bean
        ClientRegistrationRepository clientRegistrationRepository() {
            return mock(ClientRegistrationRepository.class);
        }

        @Bean
        DispatcherServletPath dispatcherServletPath() {
            return () -> "/";
        }
    }
}
