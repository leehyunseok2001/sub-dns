package top.nulldns.subdns.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import top.nulldns.subdns.service.domain.CheckAdminService;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
}
