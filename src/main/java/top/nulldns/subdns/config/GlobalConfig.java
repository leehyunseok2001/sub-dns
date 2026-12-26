package top.nulldns.subdns.config;

import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import top.nulldns.subdns.service.domain.CheckAdminService;

@ControllerAdvice(basePackages = "top.nulldns.subdns.controller.view")
public class GlobalConfig {

    private static final String DEFAULT_APP_VERSION = "dev";

    private final CheckAdminService checkAdminService;
    private final StorageProperties storageProperties;
    private final String appVersion;

    public GlobalConfig(
            CheckAdminService checkAdminService,
            StorageProperties storageProperties,
            ObjectProvider<BuildProperties> buildPropertiesProvider
    ) {
        this.checkAdminService = checkAdminService;
        this.storageProperties = storageProperties;
        BuildProperties buildProperties = buildPropertiesProvider.getIfAvailable();
        String version = buildProperties != null ? buildProperties.getVersion() : null;
        this.appVersion = (version != null && !version.isBlank()) ? version : DEFAULT_APP_VERSION;
    }

    @ModelAttribute("staticUrl")
    public String staticUrl() {
        return storageProperties.getStaticUrl();
    }

    @ModelAttribute("appVersion")
    public String appVersion() {
        return appVersion;
    }

    /**
     * 세션 로그인 여부 확인
     */
    @ModelAttribute("isLoggedIn")
    public boolean isLoggedIn(HttpSession session) {
        return session.getAttribute("userId") != null;
    }

    /**
     * 세션 로그인 사용자 ID (미로그인 시 null)
     */
    @ModelAttribute("userId")
    public String userId(HttpSession session) {
        return (String) session.getAttribute("id");
    }

    /**
     * 세션 사용자의 관리자 여부 확인
     */
    @ModelAttribute("isAdmin")
    public boolean isAdmin(HttpSession session) {
        Long userId = (Long) session.getAttribute("userId");
        if (userId == null) {
            return false;
        }
        return checkAdminService.isAdmin(userId);
    }
}