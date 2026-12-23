package top.nulldns.subdns.config;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import top.nulldns.subdns.controller.test.TestController;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
    @DisplayName("단계20: TestController는 !prod 프로필로 제한되고 /test/execute는 POST만 허용한다")
    void testController_ExecuteRequiresPostAndRejectsGet() throws Exception {
        Profile profile = TestController.class.getAnnotation(Profile.class);
        assertThat(profile).isNotNull();
        assertThat(profile.value()).containsExactly("!prod");

        Method executeMethod = TestController.class.getDeclaredMethod("executeTests",
                jakarta.servlet.http.HttpSession.class, java.util.List.class);
        assertThat(executeMethod.isAnnotationPresent(PostMapping.class)).isTrue();

        TestController controller = new TestController(null, null, null, null, null, null);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        mockMvc.perform(get("/test/execute"))
                .andExpect(status().isMethodNotAllowed());
    }
}
