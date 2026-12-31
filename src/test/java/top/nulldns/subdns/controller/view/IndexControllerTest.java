package top.nulldns.subdns.controller.view;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.view.InternalResourceViewResolver;
import top.nulldns.subdns.service.infra.MaintenanceModeService;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@ExtendWith(MockitoExtension.class)
class IndexControllerTest {

    @Mock
    private MaintenanceModeService maintenanceModeService;

    @Test
    @DisplayName("GET /health는 200 OK와 {\"status\":\"UP\"} JSON을 반환한다")
    void health_Returns200UpJson() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new IndexController(maintenanceModeService))
                .setViewResolvers(new InternalResourceViewResolver("/templates/", ".html"))
                .build();

        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("점검 OFF 시 GET /maintenance는 홈(/)으로 리다이렉트한다")
    void maintenance_WhenDisabledRedirectsToHome() throws Exception {
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(false);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new IndexController(maintenanceModeService))
                .setViewResolvers(new InternalResourceViewResolver("/templates/", ".html"))
                .build();

        mockMvc.perform(get("/maintenance"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));
    }

    @Test
    @DisplayName("점검 ON 시 GET /maintenance는 503, Retry-After: 300, 모델 속성을 반환한다")
    void maintenance_WhenEnabledReturns503AndModelAttributes() throws Exception {
        when(maintenanceModeService.isMaintenanceEnabled()).thenReturn(true);
        when(maintenanceModeService.getState()).thenReturn(
                new MaintenanceModeService.MaintenanceState(true, "정기 점검 안내", "2026-12-27T04:00")
        );
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new IndexController(maintenanceModeService))
                .setViewResolvers(new InternalResourceViewResolver("/templates/", ".html"))
                .build();

        mockMvc.perform(get("/maintenance").param("denied", "login"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "300"))
                .andExpect(view().name("maintenance"))
                .andExpect(model().attribute("maintenanceMessage", "정기 점검 안내"))
                .andExpect(model().attribute("maintenanceExpectedEnd", "2026-12-27 04:00 (KST)"))
                .andExpect(model().attribute("loginDenied", true));
    }

    @Test
    @DisplayName("GET /guide와 GET /faq는 각각 guide, faq 뷰를 200 OK로 반환한다")
    void guideAndFaq_ReturnExpectedViews() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new IndexController(maintenanceModeService))
                .setViewResolvers(new InternalResourceViewResolver("/templates/", ".html"))
                .build();

        mockMvc.perform(get("/guide"))
                .andExpect(status().isOk())
                .andExpect(view().name("guide"));

        mockMvc.perform(get("/faq"))
                .andExpect(status().isOk())
                .andExpect(view().name("faq"));
    }
}
