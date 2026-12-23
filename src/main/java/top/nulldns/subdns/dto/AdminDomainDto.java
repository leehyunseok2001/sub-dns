package top.nulldns.subdns.dto;

import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.DomainRecord;
import top.nulldns.subdns.entity.UserDomain;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

public record AdminDomainDto(
    Long id,
    Long userId,
    String providerId,
    String fullDomain,
    String recordType,
    String content,
    LocalDate expiryDate,
    Status domainStatus
) {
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
        Long userId = domain.getUser() != null ? domain.getUser().getId() : null;
        String providerId = domain.getUser() != null ? domain.getUser().getProviderId() : null;

        if (records == null || records.isEmpty()) {
            return new AdminDomainDto(
                domain.getId(),
                userId,
                providerId,
                domain.getFullDomain(),
                "-",
                "(레코드 없음)",
                domain.getExpiryDate(),
                domain.getStatus()
            );
        }
        if (records.size() == 1) {
            DomainRecord single = records.get(0);
            return new AdminDomainDto(
                domain.getId(),
                userId,
                providerId,
                domain.getFullDomain(),
                formatRecordType(single),
                formatRecordContent(single),
                domain.getExpiryDate(),
                domain.getStatus()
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
            providerId,
            domain.getFullDomain(),
            joinedTypes,
            joinedContent,
            domain.getExpiryDate(),
            domain.getStatus()
        );
    }
}
