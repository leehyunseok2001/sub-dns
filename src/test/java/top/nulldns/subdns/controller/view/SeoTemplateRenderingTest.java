package top.nulldns.subdns.controller.view;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class SeoTemplateRenderingTest {

    private static final Pattern H1_OPEN_TAG = Pattern.compile("<h1\\b", Pattern.CASE_INSENSITIVE);

    private SpringTemplateEngine templateEngine;

    @BeforeEach
    void setUp() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        resolver.setTemplateMode("HTML");

        templateEngine = new SpringTemplateEngine();
        templateEngine.setTemplateResolver(resolver);
    }

    private String render(String templateName, Map<String, Object> extraModel) {
        MockServletContext servletContext = new MockServletContext();
        JakartaServletWebApplication app = JakartaServletWebApplication.buildApplication(servletContext);
        WebContext context = new WebContext(
                app.buildExchange(new MockHttpServletRequest(), new MockHttpServletResponse()),
                Locale.KOREAN
        );
        context.setVariable("staticUrl", "https://static.nulldns.top/");
        context.setVariable("appVersion", "1.2.3");
        context.setVariable("isLoggedIn", false);
        context.setVariable("userId", null);
        context.setVariable("isAdmin", false);
        extraModel.forEach(context::setVariable);
        return templateEngine.process(templateName, context);
    }

    private int countH1(String html) {
        Matcher matcher = H1_OPEN_TAG.matcher(html);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    @Test
    @DisplayName("메인(index) 페이지는 canonical, index/follow, OG/Twitter, JSON-LD, 단일 h1, AdSense, 시맨틱 로고·푸터를 렌더링한다")
    void indexPage_RendersFullSeoMetadataAndSingleH1() {
        String html = render("index", Map.of());

        assertThat(html)
                .contains("<meta name=\"robots\" content=\"index, follow\">")
                .contains("<link rel=\"canonical\" href=\"https://nulldns.top/\">")
                .contains("<meta property=\"og:site_name\" content=\"NullDNS\">")
                .contains("<meta property=\"og:url\" content=\"https://nulldns.top/\">")
                .contains("<meta name=\"twitter:card\" content=\"summary_large_image\">")
                .contains("pagead2.googlesyndication.com/pagead/js/adsbygoogle.js")
                .contains("type=\"application/ld+json\"")
                .contains("\"@type\": \"WebSite\"")
                .contains("\"@type\": \"WebApplication\"")
                .contains("<a href=\"/\" class=\"brand-logo\">")
                .contains("<footer class=\"service-info\">")
                .contains("href=\"/guide\"")
                .contains("href=\"/faq\"")
                .doesNotContain("<h1 data-href=\"/\">");
        assertThat(countH1(html)).isEqualTo(1);
    }

    @Test
    @DisplayName("가이드(guide) 페이지는 전용 canonical, TechArticle JSON-LD, 단일 h1을 렌더링하고 차단 호스트(github.io)를 일반 가이드 예시로 안내하지 않는다")
    void guidePage_RendersSeoMetadataAndPolicyAlignedExamples() {
        String html = render("guide", Map.of());

        assertThat(html)
                .contains("<meta name=\"robots\" content=\"index, follow\">")
                .contains("<link rel=\"canonical\" href=\"https://nulldns.top/guide\">")
                .contains("<meta property=\"og:url\" content=\"https://nulldns.top/guide\">")
                .contains("type=\"application/ld+json\"")
                .contains("\"@type\": \"TechArticle\"")
                .contains("A")
                .contains("AAAA")
                .contains("CNAME")
                .contains("TXT")
                .doesNotContain("github.io");
        assertThat(countH1(html)).isEqualTo(1);
    }

    @Test
    @DisplayName("FAQ(faq) 페이지는 전용 canonical, FAQPage JSON-LD, details 아코디언, 단일 h1을 렌더링한다")
    void faqPage_RendersFaqPageJsonLdAndSingleH1() {
        String html = render("faq", Map.of());

        assertThat(html)
                .contains("<meta name=\"robots\" content=\"index, follow\">")
                .contains("<link rel=\"canonical\" href=\"https://nulldns.top/faq\">")
                .contains("<meta property=\"og:url\" content=\"https://nulldns.top/faq\">")
                .contains("type=\"application/ld+json\"")
                .contains("\"@type\": \"FAQPage\"")
                .contains("<details");
        assertThat(countH1(html)).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({
            "terms, https://nulldns.top/terms",
            "privacy, https://nulldns.top/privacy"
    })
    @DisplayName("약관·개인정보 페이지는 페이지별 canonical, index/follow 및 단일 h1을 렌더링한다")
    void policyPages_RenderPageSpecificCanonicalAndSingleH1(String template, String expectedCanonical) {
        String html = render(template, Map.of());

        assertThat(html)
                .contains("<meta name=\"robots\" content=\"index, follow\">")
                .contains("<link rel=\"canonical\" href=\"" + expectedCanonical + "\">")
                .contains("<meta property=\"og:url\" content=\"" + expectedCanonical + "\">");
        assertThat(countH1(html)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"login", "signup", "banned", "maintenance", "domainList", "domainDetail", "admin"})
    @DisplayName("인증·계정·점검·회원전용·관리자 페이지는 noindex/nofollow, canonical 생략 및 단일 h1을 렌더링한다")
    void nonIndexablePages_RenderNoindexAndSingleH1(String template) {
        Map<String, Object> model = switch (template) {
            case "signup" -> Map.of("provider", "github", "providerId", "12345");
            case "maintenance" -> Map.of(
                    "maintenanceMessage", "점검 안내",
                    "maintenanceExpectedEnd", "2026-12-31 05:00 (KST)",
                    "loginDenied", false
            );
            case "domainDetail" -> Map.of("subDomain", "myserver", "zone", "nulldns.top", "isNew", false);
            default -> Map.of();
        };

        String html = render(template, model);

        assertThat(html)
                .contains("<meta name=\"robots\" content=\"noindex, nofollow\">")
                .doesNotContain("<link rel=\"canonical\"")
                .doesNotContain("오로직");
        assertThat(countH1(html)).isEqualTo(1);
    }

    @Test
    @DisplayName("robots.txt는 내부·API·회원 경로 크롤링을 차단하고 noindex 페이지(/login, /banned, /maintenance)는 크롤러가 메타를 읽을 수 있게 열어둔다")
    void robotsTxt_BlocksInternalPathsAndKeepsNoindexPagesReadable() throws Exception {
        String robots = new ClassPathResource("static/robots.txt")
                .getContentAsString(StandardCharsets.UTF_8);

        assertThat(robots)
                .contains("User-agent: *")
                .contains("Allow: /")
                .contains("Disallow: /admin")
                .contains("Disallow: /api/")
                .contains("Disallow: /domains")
                .contains("Disallow: /oauth2/")
                .contains("Disallow: /run-login")
                .contains("Disallow: /signup")
                .contains("Disallow: /logout")
                .contains("Disallow: /health")
                .contains("Disallow: /error")
                .contains("Sitemap: https://nulldns.top/sitemap.xml")
                .doesNotContain("Disallow: /login")
                .doesNotContain("Disallow: /banned")
                .doesNotContain("Disallow: /maintenance");
    }

    @Test
    @DisplayName("sitemap.xml은 유효한 XML이며 공개 색인 URL 5개(/, /guide, /faq, /terms, /privacy)를 모두 포함한다")
    void sitemapXml_IsValidXmlAndContainsAllPublicUrls() throws Exception {
        ClassPathResource resource = new ClassPathResource("static/sitemap.xml");
        Document doc;
        try (InputStream in = resource.getInputStream()) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            doc = factory.newDocumentBuilder().parse(in);
        }

        NodeList locs = doc.getElementsByTagNameNS("http://www.sitemaps.org/schemas/sitemap/0.9", "loc");
        List<String> urls = new ArrayList<>();
        for (int i = 0; i < locs.getLength(); i++) {
            urls.add(locs.item(i).getTextContent().trim());
        }

        assertThat(urls).containsExactlyInAnyOrder(
                "https://nulldns.top/",
                "https://nulldns.top/guide",
                "https://nulldns.top/faq",
                "https://nulldns.top/terms",
                "https://nulldns.top/privacy"
        );
    }

    @Test
    @DisplayName("style.css는 시맨틱 로고(.brand-logo), 단일 제목(h1.page-heading), 푸터(.service-info h2) 및 가이드·FAQ 스타일을 포함한다")
    void styleCss_ContainsSemanticAndGuideFaqSelectors() throws Exception {
        String css = Files.readString(
                Path.of("src/main/resources/static/ObS/css/style.css"),
                StandardCharsets.UTF_8
        );

        assertThat(css)
                .contains("header .brand-logo")
                .contains("h1.page-heading")
                .contains(".service-info h2")
                .contains(".guide-toc")
                .contains(".faq-item");
    }
}
