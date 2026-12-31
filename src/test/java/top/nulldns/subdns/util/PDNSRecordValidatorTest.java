package top.nulldns.subdns.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import top.nulldns.subdns.common.vo.DomainLabel;
import top.nulldns.subdns.common.vo.RecordType;

import static org.assertj.core.api.Assertions.assertThat;

class PDNSRecordValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "dns1", "dns2", "dns3", "dns4",
            "ns-1", "ns-2", "ns-3", "ns-4",
            "nameserver", "nameserver1", "nameserver2",
            "mta-sts", "autoconfig", "webmail",
            "dmarc", "domainkey"
    })
    @DisplayName("네임서버 글루 레코드 및 핵심 프로토콜 예약어는 일반 사용자 등록이 차단되어야 한다")
    void shouldBlockNameserverAndProtocolWords(String label) {
        boolean valid = PDNSRecordValidator.isValidLabel(DomainLabel.of(label));
        assertThat(valid).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "www", "api", "login", "admin", "nulldns", "_acme-challenge"
    })
    @DisplayName("기존 차단 단어 및 언더스코어는 여전히 차단되어야 한다")
    void shouldBlockExistingKeywords(String label) {
        boolean valid = PDNSRecordValidator.isValidLabel(DomainLabel.of(label));
        assertThat(valid).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "myblog", "my-server", "helloworld", "developer"
    })
    @DisplayName("일반적인 유효 서브도메인은 허용되어야 한다")
    void shouldAllowValidLabels(String label) {
        boolean valid = PDNSRecordValidator.isValidLabel(DomainLabel.of(label));
        assertThat(valid).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "MYAPP.GITHUB.IO",
            "test.PAGES.DEV",
            "service.Vercel-Dns.Com",
            "api.HEROKUAPP.COM",
            "sub.atlassian.net",
            "example.AMAZONSES.COM"
    })
    @DisplayName("CNAME 대상이 대소문자 혼합 또는 대문자여도 블랙리스트 대상이면 차단되어야 한다")
    void shouldBlockBlockedCnameTargetsCaseInsensitively(String cnameTarget) {
        boolean valid = PDNSRecordValidator.isValidDomainName(cnameTarget);
        assertThat(valid).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "mycustomdomain.com",
            "sub.external-service.org"
    })
    @DisplayName("정상적인 외부 도메인 CNAME 대상은 허용되어야 한다")
    void shouldAllowValidCnameTargets(String cnameTarget) {
        boolean valid = PDNSRecordValidator.isValidDomainName(cnameTarget);
        assertThat(valid).isTrue();
    }

    @Test
    @DisplayName("TXT 레코드 - 일반 URL 주소는 큰따옴표로 포맷팅되어야 한다")
    void shouldFormatPlainTxtValue() {
        String input = "https://github.com/publicsuffix/list/pull/1234";
        String formatted = PDNSRecordValidator.formatContentByType(RecordType.TXT, input);
        assertThat(formatted).isEqualTo("\"https://github.com/publicsuffix/list/pull/1234\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"https://github.com/publicsuffix/list/pull/1234\"",
            "'https://github.com/publicsuffix/list/pull/1234'",
            "\"'https://github.com/publicsuffix/list/pull/1234'\"",
            "'\"https://github.com/publicsuffix/list/pull/1234\"'",
            "\"'\"https://github.com/publicsuffix/list/pull/1234\"'\"",
            "\"\"https://github.com/publicsuffix/list/pull/1234\"\""
    })
    @DisplayName("TXT 레코드 - 다양한 형태의 중첩/외곽 따옴표는 모두 벗겨내고 단일 큰따옴표로 정규화되어야 한다")
    void shouldNormalizeNestedQuotesForTxt(String input) {
        String formatted = PDNSRecordValidator.formatContentByType(RecordType.TXT, input);
        assertThat(formatted).isEqualTo("\"https://github.com/publicsuffix/list/pull/1234\"");
    }

    @Test
    @DisplayName("TXT 레코드 - 내용물 내부에 큰따옴표가 포함되어 있으면 백슬래시로 이스케이프되어야 한다")
    void shouldEscapeInternalDoubleQuotesInTxt() {
        String input = "some \"custom\" value";
        String formatted = PDNSRecordValidator.formatContentByType(RecordType.TXT, input);
        assertThat(formatted).isEqualTo("\"some \\\"custom\\\" value\"");
    }

    @Test
    @DisplayName("CNAME 레코드 - 끝에 점(.)이 없으면 자동으로 추가되어야 한다")
    void shouldAppendDotForCname() {
        String input = "example.com";
        String formatted = PDNSRecordValidator.formatContentByType(RecordType.CNAME, input);
        assertThat(formatted).isEqualTo("example.com.");
    }

    @Test
    @DisplayName("CNAME 레코드 - 이미 끝에 점(.)이 있으면 그대로 유지되어야 한다")
    void shouldKeepDotForCnameIfAlreadyPresent() {
        String input = "example.com.";
        String formatted = PDNSRecordValidator.formatContentByType(RecordType.CNAME, input);
        assertThat(formatted).isEqualTo("example.com.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"WWW", "Api", "AdminUser", "NULLDNS", "MyOfficialSite"})
    @DisplayName("대문자 예약어/금지어도 isValidLabel(DomainLabel)에서 차단되어야 한다")
    void shouldBlockUppercaseReservedWords(String label) {
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of(label))).isFalse();
    }

    @Test
    @DisplayName("DomainLabel VO는 일반 사용자 라벨 정책을 정확히 판별한다")
    void shouldValidateDomainLabelVo() {
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("MyBlog"))).isTrue();
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("WWW"))).isFalse();
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("myadmin"))).isFalse();
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("a"))).isFalse();

        // 일반 사용자는 다단계·와일드카드·하이픈 시작/끝을 여전히 차단해야 한다
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("a.b"))).isFalse();
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("*"))).isFalse();
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("*.sub"))).isFalse();
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("-myblog"))).isFalse();
        assertThat(PDNSRecordValidator.isValidLabel(DomainLabel.of("myblog-"))).isFalse();
    }

    @Test
    @DisplayName("validate(RecordType, content, isAdmin): 타입별 유효성 검증을 수행한다")
    void validate_WithRecordType_ValidatesPerType() {
        assertThat(PDNSRecordValidator.validate(RecordType.A, "1.2.3.4", false)).isTrue();
        assertThat(PDNSRecordValidator.validate(RecordType.A, "invalid-ip", false)).isFalse();

        assertThat(PDNSRecordValidator.validate(RecordType.AAAA, "::1", false)).isTrue();
        assertThat(PDNSRecordValidator.validate(RecordType.AAAA, "1.2.3.4", false)).isFalse();

        assertThat(PDNSRecordValidator.validate(RecordType.CNAME, "mycustomdomain.com", false)).isTrue();
        assertThat(PDNSRecordValidator.validate(RecordType.CNAME, "app.github.io", false)).isFalse();
        assertThat(PDNSRecordValidator.validate(RecordType.CNAME, "app.github.io", true)).isTrue();

        assertThat(PDNSRecordValidator.validate(RecordType.TXT, "a".repeat(253), false)).isTrue();
        assertThat(PDNSRecordValidator.validate(RecordType.TXT, "a".repeat(254), false)).isFalse();
    }

    @Test
    @DisplayName("formatContentByType(RecordType, content): 타입별 content 포맷팅을 수행한다")
    void formatContentByType_WithRecordType_FormatsCorrectly() {
        assertThat(PDNSRecordValidator.formatContentByType(RecordType.TXT, "some \"custom\" value"))
                .isEqualTo("\"some \\\"custom\\\" value\"");
        assertThat(PDNSRecordValidator.formatContentByType(RecordType.CNAME, "example.com"))
                .isEqualTo("example.com.");
        assertThat(PDNSRecordValidator.formatContentByType(RecordType.CNAME, "example.com."))
                .isEqualTo("example.com.");
        assertThat(PDNSRecordValidator.formatContentByType(RecordType.A, "1.2.3.4"))
                .isEqualTo("1.2.3.4");
        assertThat(PDNSRecordValidator.formatContentByType(RecordType.AAAA, "::1"))
                .isEqualTo("::1");
    }

    @Test
    @DisplayName("BUG-S1-14~17: IPv6 특수 표기 거부, TXT UTF-8/제어문자/이스케이프, 도메인 호스트 경계 검증")
    void shouldValidateEdgeCasesForIpv6TxtAndCname() {
        // IPv6 특수 표기([ ], %, 공백) 거부 및 정상 IPv6 허용
        assertThat(PDNSRecordValidator.isIPv6("[2001:db8::1]")).isFalse();
        assertThat(PDNSRecordValidator.isIPv6("fe80::1%eth0")).isFalse();
        assertThat(PDNSRecordValidator.isIPv6("2001:db8::1 ")).isFalse();
        assertThat(PDNSRecordValidator.isIPv6("2001:db8::1")).isTrue();

        // TXT: 빈 값/따옴표만/제어문자/포맷 후 VARCHAR(255)·UTF-8 255B 초과 차단, 백슬래시+따옴표 이스케이프 순서 검증
        assertThat(PDNSRecordValidator.isValidTxt("")).isFalse();
        assertThat(PDNSRecordValidator.isValidTxt("\"\"")).isFalse();
        assertThat(PDNSRecordValidator.isValidTxt("line1\nline2")).isFalse();
        assertThat(PDNSRecordValidator.isValidTxt("가".repeat(85))).isFalse(); // 포맷 후 257 bytes
        assertThat(PDNSRecordValidator.isValidTxt("가".repeat(84))).isTrue();  // 포맷 후 254 bytes
        assertThat(PDNSRecordValidator.isValidTxt("a".repeat(252) + "\"")).isFalse(); // 포맷 후 256자 (이스케이프 포함)
        assertThat(PDNSRecordValidator.formatContentByType(RecordType.TXT, "a\\b\"c"))
                .isEqualTo("\"a\\\\b\\\"c\"");

        // CNAME 도메인: 단일 라벨/하이픈 시작·끝 차단, 퓨니코드·호스트 경계 외 유사 문자열 허용
        assertThat(PDNSRecordValidator.isValidDomainName("localhost")).isFalse();
        assertThat(PDNSRecordValidator.isValidDomainName("sub.-bad.com")).isFalse();
        assertThat(PDNSRecordValidator.isValidDomainName("sub.bad-.com")).isFalse();
        assertThat(PDNSRecordValidator.isValidDomainName("xn--example.com.")).isTrue();
        assertThat(PDNSRecordValidator.isValidDomainName("mygithub.io.example.com")).isTrue();
        assertThat(PDNSRecordValidator.isValidDomainName("github.io")).isFalse();
        assertThat(PDNSRecordValidator.isValidDomainName("app.github.io.")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "github.com/leehyunseok2001",
            "https://github.com/leehyunseok2001",
            "http://example.com",
            "example.com/path",
            "invalid domain.com",
            "localhost",
            "-bad.example.com",
            ""
    })
    @DisplayName("관리자라도 슬래시·스킴·공백 등 도메인 문법에 어긋나는 CNAME 값은 차단되어야 한다")
    void validate_AdminStillRejectsInvalidCnameSyntax(String invalidCname) {
        assertThat(PDNSRecordValidator.validate(RecordType.CNAME, invalidCname, true)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "leehyunseok2001.github.io",
            "leehyunseok2001.github.io.",
            "sub.pages.dev",
            "mycustomdomain.com"
    })
    @DisplayName("관리자는 유효한 도메인 형식이라면 차단 대상 호스트(github.io 등) CNAME도 등록할 수 있다")
    void validate_AdminAllowsValidSyntaxEvenForBlockedTargets(String validCname) {
        assertThat(PDNSRecordValidator.validate(RecordType.CNAME, validCname, true)).isTrue();
    }
}
