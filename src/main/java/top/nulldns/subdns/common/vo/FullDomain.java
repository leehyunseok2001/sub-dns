package top.nulldns.subdns.common.vo;

public record FullDomain(DomainLabel label, DomainZone zone) {

    private static final int MAX_LENGTH = 253;

    public FullDomain {
        if (label == null) {
            throw new IllegalArgumentException("서브도메인 라벨은 필수입니다.");
        }
        if (zone == null) {
            throw new IllegalArgumentException("존(zone)은 필수입니다.");
        }
        if (label.value().length() + 1 + zone.value().length() > MAX_LENGTH) {
            throw new IllegalArgumentException("전체 도메인 길이는 253자를 초과할 수 없습니다.");
        }
    }

    public static FullDomain of(String label, String zone) {
        return new FullDomain(DomainLabel.of(label), DomainZone.of(zone));
    }

    public static FullDomain of(DomainLabel label, DomainZone zone) {
        return new FullDomain(label, zone);
    }

    public String value() {
        return label.value() + "." + zone.value();
    }

    public String toFqdn() {
        return value() + ".";
    }

    public String labelValue() {
        return label.value();
    }

    public String zoneValue() {
        return zone.value();
    }

    @Override
    public String toString() {
        return value();
    }
}
