package top.nulldns.subdns.dto;

import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.User;
import top.nulldns.subdns.entity.UserDomain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

public record AdminDomainDto(
    Long id,
    Long userId,
    String provider,
    String providerId,
    UserStatus ownerStatus,
    long ownerDomainCount,
    String fullDomain,
    String zone,
    String recordType,
    String content,
    LocalDate expiryDate,
    LocalDateTime createdAt,
    Status domainStatus,
    List<AdminRecordItemDto> records
) {
    public record AdminRecordItemDto(
        Long id,
        String recordType,
        String content,
        Integer ttl,
        Status status
    ) {
    }

    // 레코드 타입을 안전하게 문자열로 변환 (null 시 "-" 반환)
    private static String formatRecordType(DomainRecord record) {
        return (record != null && record.getRecordType() != null)
                ? record.getRecordType().value()
                : "-";
    }

    // 레코드 내용을 null-safe 문자열로 변환
    private static String formatRecordContent(DomainRecord record) {
        return (record != null && record.getContent() != null)
                ? record.getContent()
                : "";
    }

    public static AdminDomainDto from(UserDomain domain, List<DomainRecord> records) {
        return from(domain, records, 0L);
    }

    public static AdminDomainDto from(UserDomain domain, List<DomainRecord> records, long ownerDomainCount) {
        User owner = domain.getUser();
        Long userId = owner != null ? owner.getId() : null;
        String provider = owner != null ? owner.getProvider() : null;
        String providerId = owner != null ? owner.getProviderId() : null;
        UserStatus ownerStatus = owner != null ? owner.getStatus() : null;

        List<AdminRecordItemDto> recordItems = (records == null || records.isEmpty())
                ? List.of()
                : records.stream()
                        .map(r -> new AdminRecordItemDto(
                                r.getId(),
                                formatRecordType(r),
                                formatRecordContent(r),
                                r.getTtl(),
                                r.getStatus()
                        ))
                        .toList();

        if (records == null || records.isEmpty()) {
            return new AdminDomainDto(
                domain.getId(),
                userId,
                provider,
                providerId,
                ownerStatus,
                ownerDomainCount,
                domain.getFullDomain(),
                domain.getZone(),
                "-",
                "(레코드 없음)",
                domain.getExpiryDate(),
                domain.getCreatedAt(),
                domain.getStatus(),
                recordItems
            );
        }
        if (records.size() == 1) {
            DomainRecord single = records.get(0);
            return new AdminDomainDto(
                domain.getId(),
                userId,
                provider,
                providerId,
                ownerStatus,
                ownerDomainCount,
                domain.getFullDomain(),
                domain.getZone(),
                formatRecordType(single),
                formatRecordContent(single),
                domain.getExpiryDate(),
                domain.getCreatedAt(),
                domain.getStatus(),
                recordItems
            );
        }
        String joinedTypes = records.stream()
                .map(AdminDomainDto::formatRecordType)
                .collect(Collectors.joining(", "));
        String joinedContent = records.stream()
                .map(r -> "[" + formatRecordType(r) + "] " + formatRecordContent(r))
                .collect(Collectors.joining(" | "));
        return new AdminDomainDto(
            domain.getId(),
            userId,
            provider,
            providerId,
            ownerStatus,
            ownerDomainCount,
            domain.getFullDomain(),
            domain.getZone(),
            joinedTypes,
            joinedContent,
            domain.getExpiryDate(),
            domain.getCreatedAt(),
            domain.getStatus(),
            recordItems
        );
    }
}
