package top.nulldns.subdns.common.vo;

import java.util.Locale;
import java.util.regex.Pattern;

public record DomainLabel(String value) {

    private static final int MAX_LENGTH = 63;
    private static final Pattern STRUCTURAL_PATTERN = Pattern.compile("^(\\*|[a-z0-9_-]+)(\\.[a-z0-9_-]+)*$");

    public DomainLabel {
        if (value == null) {
            throw new IllegalArgumentException("서브도메인 라벨은 필수입니다.");
        }
        value = value.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            throw new IllegalArgumentException("서브도메인 라벨은 비어 있을 수 없습니다.");
        }
        if (value.length() > MAX_LENGTH || !STRUCTURAL_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("유효하지 않은 서브도메인 라벨 형식입니다: " + value);
        }
    }

    public static DomainLabel of(String value) {
        return new DomainLabel(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
