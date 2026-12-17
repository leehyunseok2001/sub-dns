package top.nulldns.subdns.dto;

import top.nulldns.subdns.common.vo.RecordType;

public record SubDomainDto(String fullDomain, RecordType type, String content) {
}