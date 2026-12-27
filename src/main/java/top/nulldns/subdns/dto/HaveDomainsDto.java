package top.nulldns.subdns.dto;

import top.nulldns.subdns.config.finalconfig.Status;

import java.time.LocalDate;

public record HaveDomainsDto(
        String subDomain,
        String zone,
        LocalDate expirationDate,
        Status status
) { }
