package top.nulldns.subdns.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import top.nulldns.subdns.common.interceptor.AdminInterceptor;
import top.nulldns.subdns.common.interceptor.BannedInterceptor;
import top.nulldns.subdns.common.interceptor.VisitTrackingInterceptor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WebConfigTest {

    @Test
    @DisplayName("공개 안내 페이지(/guide, /faq, /terms, /privacy)는 BannedInterceptor 제외 경로이고 /domains는 검증 대상이다")
    void bannedInterceptor_ExcludesPublicGuideAndFaqRoutes() throws Exception {
        try (AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(TestWebMvcConfig.class, WebConfig.class, DummyController.class);
            context.refresh();

            BannedInterceptor bannedInterceptor = context.getBean(BannedInterceptor.class);
            when(bannedInterceptor.preHandle(any(), any(), any())).thenReturn(true);

            VisitTrackingInterceptor visitTrackingInterceptor = context.getBean(VisitTrackingInterceptor.class);
            when(visitTrackingInterceptor.preHandle(any(), any(), any())).thenReturn(true);

            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();

            mockMvc.perform(get("/guide")).andExpect(status().isOk());
            mockMvc.perform(get("/faq")).andExpect(status().isOk());
            mockMvc.perform(get("/terms")).andExpect(status().isOk());
            mockMvc.perform(get("/privacy")).andExpect(status().isOk());

            verify(bannedInterceptor, never()).preHandle(any(), any(), any());

            mockMvc.perform(get("/domains")).andExpect(status().isOk());
            verify(bannedInterceptor, times(1)).preHandle(any(), any(), any());
        }
    }

    @Configuration
    @EnableWebMvc
    static class TestWebMvcConfig {
        @Bean
        BannedInterceptor bannedInterceptor() {
            return mock(BannedInterceptor.class);
        }

        @Bean
        AdminInterceptor adminInterceptor() {
            return mock(AdminInterceptor.class);
        }

        @Bean
        VisitTrackingInterceptor visitTrackingInterceptor() {
            return mock(VisitTrackingInterceptor.class);
        }
    }

    @RestController
    static class DummyController {
        @GetMapping({"/guide", "/faq", "/terms", "/privacy", "/domains"})
        String ok() {
            return "ok";
        }
    }
}
