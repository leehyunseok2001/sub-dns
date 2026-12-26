package top.nulldns.subdns.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "storage")
@Getter
@Setter
public class StorageProperties {
    /**
     * 정적 리소스 (Object Storage) URL (항상 끝 '/' 포함 규약)
     */
    private String staticUrl;

    /**
     * 끝 '/'가 1개만 붙도록 정규화된 정적 리소스 기본 URL 반환
     */
    public String getStaticUrl() {
        if (staticUrl == null || staticUrl.isBlank()) {
            return "";
        }
        String trimmed = staticUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed + "/";
    }
}
