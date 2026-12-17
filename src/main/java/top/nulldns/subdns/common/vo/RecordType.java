package top.nulldns.subdns.common.vo;

import java.util.Locale;

public enum RecordType {
    A("IPv4 주소"),
    AAAA("IPv6 주소"),
    CNAME("별칭"),
    TXT("텍스트");

    private final String description;

    RecordType(String description) {
        this.description = description;
    }

    public String description() {
        return description;
    }

    public static RecordType of(String value) {
        if (value == null) {
            throw new IllegalArgumentException("레코드 타입은 필수입니다.");
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("레코드 타입은 비어 있을 수 없습니다.");
        }
        return switch (normalized) {
            case "A" -> A;
            case "AAAA" -> AAAA;
            case "CNAME" -> CNAME;
            case "TXT" -> TXT;
            default -> throw new IllegalArgumentException("지원하지 않는 레코드 타입입니다: " + value);
        };
    }

    public boolean isCname() {
        return this == CNAME;
    }

    public String value() {
        return name();
    }
}
