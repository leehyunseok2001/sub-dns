package top.nulldns.subdns.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.security.servlet.PathRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.web.filter.OncePerRequestFilter;
import top.nulldns.subdns.common.filter.MaintenanceFilter;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.infra.MaintenanceModeService;

import java.io.IOException;
import java.net.URI;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {
    private final StorageProperties storageProperties;
    private final ObjectProvider<MaintenanceModeService> maintenanceModeServiceProvider;
    private final ObjectProvider<CheckAdminService> checkAdminServiceProvider;

    /**
     * Spring Security 필터 체인 구성 (CSRF·OAuth2·경로 인가·CSP 필터)
     */
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        CsrfTokenRequestAttributeHandler requestHandler = new CsrfTokenRequestAttributeHandler();
        
        http
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                // 사용자 발급 서브도메인(*.nulldns.top)에 HTTPS가 강제 전파되지 않도록 includeSubDomains 비활성화
                .headers(headers -> headers
                        .httpStrictTransportSecurity(hsts -> hsts
                                .includeSubDomains(false)
                                .maxAgeInSeconds(31536000)
                        )
                )
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(requestHandler)
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PathRequest.toStaticResources().atCommonLocations()).permitAll()
                        .requestMatchers("/", "/login", "/banned", "/maintenance", "/health", "/guide", "/faq", "/terms", "/privacy", "/error").permitAll()
                        .requestMatchers("/api/available-domains/**", "/api/me").permitAll()
                        .requestMatchers("/robots.txt", "/sitemap.xml", "/ads.txt").permitAll()
                        .requestMatchers("/naver114d2366f4787248382a17a44f17b76b.html", "/naver114d2366f4787248382a17a44f17b76b").permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint((request, response, authException) -> {
                            String acceptHeader = request.getHeader("Accept");

                            // 브라우저를 통한 직접 접근 (HTML을 요구하는 경우)
                            if (acceptHeader != null && acceptHeader.contains("text/html")) {
                                response.sendRedirect("/login");
                            } else {
                                // API (Fetch/Ajax) 요청인 경우 401 반환
                                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                                response.setContentType("application/json;charset=UTF-8");
                                response.getWriter().write("{\"error\": \"Unauthorized\", \"message\": \"로그인이 필요합니다.\"}");
                            }
                        })
                )
                .oauth2Login(oauth2 -> oauth2
                        .defaultSuccessUrl("/run-login", true) // 로그인 성공 시 메인으로
                )
                .logout(logout -> logout
                        .logoutUrl("/logout")
                        .logoutSuccessUrl("/")
                        .invalidateHttpSession(true)
                        .clearAuthentication(true)
                        .deleteCookies("JSESSIONID")
                )
                .addFilterBefore(
                        new MaintenanceFilter(
                                maintenanceModeServiceProvider.getIfAvailable(),
                                checkAdminServiceProvider.getIfAvailable()
                        ),
                        AuthorizationFilter.class
                )
                .addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class)
                .addFilterAfter(new CspHeaderFilter(extractOrigin(storageProperties.getStaticUrl())), CsrfCookieFilter.class);

        return http.build();
    }

    /**
     * staticUrl에서 scheme://host[:port] 출처만 추출 (CSP 소스용)
     */
    static String extractOrigin(String staticUrl) {
        if (staticUrl == null || staticUrl.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(staticUrl.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return "";
            }
            int port = uri.getPort();
            return uri.getScheme() + "://" + uri.getHost() + (port > 0 ? ":" + port : "");
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    // 경로별 CSP 헤더 적용 (/admin/** 엄격 적용, 일반 페이지는 AdSense 고려해 Report-Only 적용)
    private static final class CspHeaderFilter extends OncePerRequestFilter {
        private final String adminCsp;
        private final String publicReportOnlyCsp;

        private CspHeaderFilter(String staticOrigin) {
            String originPart = (staticOrigin != null && !staticOrigin.isBlank()) ? " " + staticOrigin : "";
            this.adminCsp = "default-src 'self'; "
                    + "script-src 'self'" + originPart + "; "
                    + "style-src 'self'" + originPart + "; "
                    + "img-src 'self'" + originPart + " data:; "
                    + "connect-src 'self'; "
                    + "object-src 'none'; base-uri 'self'; frame-ancestors 'none'";

            this.publicReportOnlyCsp = "default-src 'self'; "
                    + "script-src 'self'" + originPart
                    + " https://pagead2.googlesyndication.com https://googleads.g.doubleclick.net"
                    + " https://ep1.adtrafficquality.google https://ep2.adtrafficquality.google; "
                    + "style-src 'self' 'unsafe-inline'" + originPart + "; "
                    + "img-src 'self'" + originPart
                    + " data: https://pagead2.googlesyndication.com https://googleads.g.doubleclick.net https://tpc.googlesyndication.com; "
                    + "frame-src 'self' https://googleads.g.doubleclick.net https://tpc.googlesyndication.com https://ep2.adtrafficquality.google; "
                    + "connect-src 'self' https://pagead2.googlesyndication.com https://ep1.adtrafficquality.google; "
                    + "object-src 'none'; base-uri 'self'; frame-ancestors 'self'";
        }

        /**
         * 요청 경로별 CSP 헤더 설정 (/admin 엄격, 일반 Report-Only)
         */
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
                throws ServletException, IOException {
            String uri = request.getRequestURI();
            if (uri != null && (uri.equals("/admin") || uri.startsWith("/admin/"))) {
                response.setHeader("Content-Security-Policy", adminCsp);
            } else {
                response.setHeader("Content-Security-Policy-Report-Only", publicReportOnlyCsp);
            }
            filterChain.doFilter(request, response);
        }
    }

    private static final class CsrfCookieFilter extends OncePerRequestFilter {
        /**
         * 지연 로딩된 CSRF 토큰을 평가해 XSRF-TOKEN 쿠키 발급 보장
         */
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
                throws ServletException, IOException {
            CsrfToken csrfToken = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
            if (csrfToken != null) {
                csrfToken.getToken();
            }
            filterChain.doFilter(request, response);
        }
    }
}