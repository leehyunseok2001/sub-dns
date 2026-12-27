package top.nulldns.subdns.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import top.nulldns.subdns.common.interceptor.AdminInterceptor;
import top.nulldns.subdns.common.interceptor.BannedInterceptor;
import top.nulldns.subdns.common.interceptor.VisitTrackingInterceptor;

@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final BannedInterceptor bannedInterceptor;
    private final AdminInterceptor adminInterceptor;
    private final VisitTrackingInterceptor visitTrackingInterceptor;

    /**
     * 정지 유저 차단·관리자 권한 검증·방문자 집계 인터셉터 경로별 등록
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(bannedInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns("/banned", "/maintenance", "/health", "/login", "/run-login", "/signup", "/logout", "/error", "/css/**", "/js/**", "/assets/**", "/*.txt", "/*.xml", "/*.html", "/terms", "/privacy");

        registry.addInterceptor(adminInterceptor)
                .addPathPatterns("/admin/**", "/test", "/test/**");

        registry.addInterceptor(visitTrackingInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns(
                        "/admin/**", "/api/**", "/test", "/test/**",
                        "/maintenance", "/health",
                        "/css/**", "/js/**", "/assets/**", "/ObS/**",
                        "/error", "/favicon.ico", "/oauth2/**", "/login/oauth2/**", "/logout",
                        "/*.txt", "/*.xml", "/*.ico", "/*.css", "/*.js", "/*.png", "/*.svg"
                );
    }
}
