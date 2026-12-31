package top.nulldns.subdns.util;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;
import top.nulldns.subdns.common.vo.DomainLabel;
import top.nulldns.subdns.common.vo.RecordType;

public class PDNSRecordValidator {

    private static final Pattern IPV4_PATTERN = Pattern.compile(
            "^(([0-9]|[1-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-5])\\.){3}([0-9]|[1-9][0-9]|1[0-9]{2}|2[0-4][0-9]|25[0-5])$");
    private static final Pattern DOMAIN_PATTERN = Pattern.compile(  // CNAME용 (최소 2라벨, 각 라벨 하이픈 시작/끝 금지)
            "^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$"
    );
    private static final Pattern LABEL_PATTERN = Pattern.compile(
            "^(?!-)(?!.*--)[a-z0-9-]{4,63}(?<!-)$"
    );
    private static final Set<String> EXACT_BLOCK_WORDS = Set.of(
            // 기본 서비스
            "www", "api", "dns", "dns1", "dns2", "dns3", "dns4",
            "ns", "ns1", "ns2", "ns3", "ns4", "ns-1", "ns-2", "ns-3", "ns-4",
            "nameserver", "nameserver1", "nameserver2",
            "mx", "mail", "email", "webmail", "smtp", "imap", "pop", "ftp", "sftp", "ssh",
            "dev", "stg", "prod", "test", "demo",

            // 보안 및 인증 (중요)
            "_acme-challenge", "_domainconnect", "ssl", "cert", ".well-known", "mta-sts", "dmarc", "domainkey",
            "auth", "login", "signin", "signup", "register", "password", "security", "verify",

            // 피싱 방지
            "account", "bank", "wallet", "pay", "payment", "billing", "token", "secure",
            "official", "support", "help", "helpdesk", "abuse", "noreply",

            // 인프라 및 네트워크
            "db", "sql", "server", "client", "cloud", "network", "vpn", "internal",
            "gateway", "proxy", "monitor", "status", "update", "cdn", "static", "media",
            "wpad", "autodiscover", "autoconfig", "isatap", "local", "localhost", "host",

            // 플랫폼 및 기업
            "dashboard", "config", "manage", "m", "mobile", "app", "site",
            "google", "naver", "kakao", "aws", "azure", "apple", "microsoft",
            "legal", "terms", "privacy", "policy", "jobs", "contact",
            "service", "public", "private"
    );
    private static final Set<String> CONTAINS_BLOCK_WORDS = Set.of(
            "admin", "administrator", "root", "system", "sysadmin",
            "master", "webmaster", "hostmaster", "postmaster",
            "nulldns", "subdns", "official"
    );
    private static final Set<String> BLOCKED_CNAME_TARGETS = Set.of(
            "googlehosted.com", "verify.microsoft.com", "github.io", "gitlab.io",
            "awsapps.com", "acm-validations.aws", "pages.dev", "vercel-dns.com",
            "netlify.app", "herokuapp.com", "amazonses.com", "sendgrid.net",
            "mailgun.org", "firebaseapp.com", "supabase.co", "atlassian.net"
    );

    /**
     * 서브도메인 라벨 유효성 검증 (예약어·금지어·4~63자 형식 체크)
     */
    public static boolean isValidLabel(DomainLabel label) {
        String value = label.value();
        if (EXACT_BLOCK_WORDS.contains(value)) {
            return false;
        }
        for (String banWord : CONTAINS_BLOCK_WORDS) {
            if (value.contains(banWord)) {
                return false;
            }
        }
        return LABEL_PATTERN.matcher(value).matches();
    }


    /**
     * 레코드 타입별 값 유효성 검증
     * @param isAdmin true면 CNAME 차단 대상(블랙리스트) 검사만 생략하고 도메인 형식은 그대로 검증
     */
    public static boolean validate(RecordType type, String content, boolean isAdmin) {
        return switch (type) {
            case A -> isIPv4(content);
            case AAAA -> isIPv6(content);
            case CNAME -> isAdmin ? isValidDomainSyntax(content) : isValidDomainName(content);
            case TXT -> isValidTxt(content);
        };
    }

    /**
     * IPv4 주소 형식 검증
     */
    public static boolean isIPv4(String ip) {
        return IPV4_PATTERN.matcher(ip).matches();
    }

    /**
     * IPv6 주소 형식 검증 (대괄호·스코프 ID·공백 불가)
     */
    public static boolean isIPv6(String ip) {
        if (!ip.contains(":") || ip.contains("[") || ip.contains("]") || ip.contains("%")) {
            return false;
        }
        if (ip.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        try {
            return InetAddress.getByName(ip) instanceof Inet6Address;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * CNAME 대상 도메인 문법 형식 검증 (길이 1~253, 최소 2라벨, 슬래시·스킴·공백 불가)
     */
    public static boolean isValidDomainSyntax(String content) {
        String normalized = content.endsWith(".") ? content.substring(0, content.length() - 1) : content;
        if (normalized.isEmpty() || normalized.length() > 253) {
            return false;
        }
        return DOMAIN_PATTERN.matcher(normalized).matches();
    }

    /**
     * CNAME 대상 도메인 형식 및 차단 호스트 여부 검증
     */
    public static boolean isValidDomainName(String content) {
        if (!isValidDomainSyntax(content)) {
            return false;
        }

        String normalized = content.endsWith(".") ? content.substring(0, content.length() - 1) : content;
        String lowerContent = normalized.toLowerCase();
        for (String blocked : BLOCKED_CNAME_TARGETS) {
            if (lowerContent.equals(blocked) || lowerContent.endsWith("." + blocked)) {
                return false;
            }
        }

        return true;
    }

    /**
     * TXT 레코드 값 검증 (제어문자 차단, 포맷 후 255바이트 이내)
     */
    public static boolean isValidTxt(String txt) {
        String raw = stripOuterQuotes(txt);
        if (raw.isEmpty()) {
            return false;
        }

        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
        }

        // 저장·전송 시 감싸지는 따옴표와 이스케이프까지 포함한 길이가 VARCHAR(255) 및 DNS 255B 제한 이내인지 검증
        String formatted = "\"" + escapeTxt(raw) + "\"";
        return formatted.length() <= 255 && formatted.getBytes(StandardCharsets.UTF_8).length <= 255;
    }

    private static String escapeTxt(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // 외곽에 중첩된 큰따옴표(")나 작은따옴표(')를 원문만 남을 때까지 제거
    private static String stripOuterQuotes(String value) {
        String trimmed = value;
        while ((trimmed.startsWith("\"") && trimmed.endsWith("\"")) ||
               (trimmed.startsWith("'") && trimmed.endsWith("'"))) {
            if (trimmed.length() < 2) {
                break;
            }
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    /**
     * 타입에 따른 content 정규화 및 포맷팅
     * @param type    A, CNAME, TXT 등
     * @param content 레코드 값
     * @return String 포맷팅된 레코드 값
     */
    public static String formatContentByType(RecordType type, String content) {
        return switch (type) {
            case TXT -> {
                String raw = stripOuterQuotes(content);
                yield "\"" + escapeTxt(raw) + "\"";
            }
            case CNAME -> content.endsWith(".") ? content : content + ".";
            case A, AAAA -> content;
        };
    }

}
