package top.nulldns.subdns.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import top.nulldns.subdns.controller.view.IndexController;
import top.nulldns.subdns.service.domain.CheckAdminService;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalConfigTest {

    @Test
    @DisplayName("BuildProperties가 있으면 build.gradle 버전을 appVersion으로 반환한다")
    void appVersion_ReturnsBuildPropertiesVersion() {
        CheckAdminService checkAdminService = mock(CheckAdminService.class);
        StorageProperties storageProperties = new StorageProperties();
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> provider = mock(ObjectProvider.class);

        Properties props = new Properties();
        props.setProperty("version", "1.1.3");
        when(provider.getIfAvailable()).thenReturn(new BuildProperties(props));

        GlobalConfig globalConfig = new GlobalConfig(checkAdminService, storageProperties, provider);

        assertThat(globalConfig.appVersion()).isEqualTo("1.1.3");
    }

    @Test
    @DisplayName("BuildProperties가 없거나 버전이 비어 있으면 기본값 dev를 반환한다")
    void appVersion_FallsBackToDevWhenMissingOrBlank() {
        CheckAdminService checkAdminService = mock(CheckAdminService.class);
        StorageProperties storageProperties = new StorageProperties();
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> missingProvider = mock(ObjectProvider.class);
        when(missingProvider.getIfAvailable()).thenReturn(null);

        GlobalConfig missingConfig = new GlobalConfig(checkAdminService, storageProperties, missingProvider);
        assertThat(missingConfig.appVersion()).isEqualTo("dev");

        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> blankProvider = mock(ObjectProvider.class);
        Properties blankProps = new Properties();
        blankProps.setProperty("version", "   ");
        when(blankProvider.getIfAvailable()).thenReturn(new BuildProperties(blankProps));

        GlobalConfig blankConfig = new GlobalConfig(checkAdminService, storageProperties, blankProvider);
        assertThat(blankConfig.appVersion()).isEqualTo("dev");
    }

    @Test
    @DisplayName("Gradle buildInfo 설정으로 META-INF/build-info.properties에 프로젝트 버전이 생성된다")
    void buildInfoProperties_ContainsProjectVersion() throws Exception {
        ClassPathResource resource = new ClassPathResource("META-INF/build-info.properties");
        assertThat(resource.exists()).isTrue();

        Properties props = PropertiesLoaderUtils.loadProperties(resource);
        assertThat(props.getProperty("build.version")).isNotBlank();
    }

    @Test
    @DisplayName("비로그인 뷰 요청 시 GlobalConfig ModelAttribute가 새 HttpSession을 생성하지 않는다")
    void anonymousViewRequest_DoesNotCreateSession() throws Exception {
        CheckAdminService checkAdminService = mock(CheckAdminService.class);
        StorageProperties storageProperties = new StorageProperties();
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);

        GlobalConfig globalConfig = new GlobalConfig(checkAdminService, storageProperties, provider);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new IndexController())
                .setControllerAdvice(globalConfig)
                .build();

        MvcResult result = mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("isLoggedIn", false))
                .andExpect(model().attribute("userId", (Object) null))
                .andExpect(model().attribute("isAdmin", false))
                .andReturn();

        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    @DisplayName("로그인 세션이 있는 뷰 요청 시 GlobalConfig ModelAttribute가 로그인·관리자 정보를 반환한다")
    void loggedInViewRequest_PopulatesSessionAttributes() throws Exception {
        CheckAdminService checkAdminService = mock(CheckAdminService.class);
        when(checkAdminService.isAdmin(42L)).thenReturn(true);
        StorageProperties storageProperties = new StorageProperties();
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);

        GlobalConfig globalConfig = new GlobalConfig(checkAdminService, storageProperties, provider);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new IndexController())
                .setControllerAdvice(globalConfig)
                .build();

        MockHttpSession session = new MockHttpSession();
        session.setAttribute("userId", 42L);
        session.setAttribute("id", "github42");

        MvcResult result = mockMvc.perform(get("/").session(session))
                .andExpect(status().isOk())
                .andExpect(model().attribute("isLoggedIn", true))
                .andExpect(model().attribute("userId", "github42"))
                .andExpect(model().attribute("isAdmin", true))
                .andReturn();

        assertThat(result.getRequest().getSession(false)).isSameAs(session);
    }
}
