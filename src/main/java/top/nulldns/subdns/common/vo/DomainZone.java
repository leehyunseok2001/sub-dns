package top.nulldns.subdns.common.vo;

import java.util.Locale;
import java.util.regex.Pattern;

public record DomainZone(String value) {

    private static final int MAX_LENGTH = 253;
    private static final Pattern ZONE_PATTERN = Pattern.compile(
            "^[a-z0-9_-]{1,63}(\\.[a-z0-9_-]{1,63})*$"
    );

    public DomainZone {
        if (value == null) {
            throw new IllegalArgumentException("존(zone)은 필수입니다.");
        }
        value = value.trim().toLowerCase(Locale.ROOT);
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            throw new IllegalArgumentException("존(zone)은 비어 있을 수 없습니다.");
        }
        if (value.length() > MAX_LENGTH || !ZONE_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("유효하지 않은 존(zone) 형식입니다: " + value);
        }
    }

    public static DomainZone of(String value) {
        return new DomainZone(value);
    }

    public String toFqdn() {
        return value + ".";
    }

    @Override
    public String toString() {
        return value;
    }
}
