package top.nulldns.subdns.dto;

import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.config.finalconfig.Status;

public record SubDomainDto(
        String fullDomain,
        RecordType type,
        String content,
        Integer ttl,
        Status status
) { }