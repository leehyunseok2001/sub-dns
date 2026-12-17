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
    public Status status() {
        return domainStatus;
    }

    public static AdminDomainDto from(UserDomain domain, DomainRecord record) {
        return new AdminDomainDto(
            domain.getId(),
            domain.getUser() != null ? domain.getUser().getId() : null,
            domain.getUser() != null ? domain.getUser().getProviderId() : null,
            domain.getFullDomain(),
            record != null && record.getRecordType() != null ? record.getRecordType().value() : null,
            record != null ? record.getContent() : null,
            domain.getExpiryDate(),
            record != null ? record.getStatus() : domain.getStatus()
        );
    }

    public static AdminDomainDto from(UserDomain domain, List<DomainRecord> records) {
        if (records == null || records.isEmpty()) {
            return new AdminDomainDto(
                domain.getId(),
                domain.getUser() != null ? domain.getUser().getId() : null,
                domain.getUser() != null ? domain.getUser().getProviderId() : null,
                domain.getFullDomain(),
                "-",
                "(레코드 없음)",
                domain.getExpiryDate(),
                domain.getStatus()
            );
        }
        if (records.size() == 1) {
            return from(domain, records.get(0));
        }
        String joinedTypes = records.stream()
                .map(r -> r.getRecordType().value())
                .collect(Collectors.joining(", "));
        String joinedContent = records.stream()
                .map(r -> "[" + r.getRecordType().value() + "] " + r.getContent())
                .collect(Collectors.joining(" | "));
        return new AdminDomainDto(
            domain.getId(),
            domain.getUser() != null ? domain.getUser().getId() : null,
            domain.getUser() != null ? domain.getUser().getProviderId() : null,
            domain.getFullDomain(),
            joinedTypes,
            joinedContent,
            domain.getExpiryDate(),
            domain.getStatus()
        );
    }

    public static AdminDomainDto from(UserDomain domain) {
        return from(domain, (DomainRecord) null);
    }
}
