package top.nulldns.subdns.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

// 관리자 PowerDNS <-> 운영 DB 정합성 점검 및 동기화 DTO
public class AdminSyncDto {

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SyncItem {
        private String fullDomain;
        private String subDomain;
        private String zone;
        private String recordType;
        private String pdnsContent;
        private Integer pdnsTtl;
        private String dbContent;
        private Long domainId;
        private Long recordId;
        private Long ownerId;
        private String ownerProviderId;
        private String dbStatus;
        private String mismatchType; // PDNS_ONLY, DB_ONLY, CONTENT_MISMATCH
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SyncReport {
        private int checkedZones;
        private int pdnsOnlyCount;
        private int dbOnlyCount;
        private int contentMismatchCount;
        private List<SyncItem> items;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SyncActionItem {
        private String fullDomain;
        private String recordType;
        private String pdnsContent;
        private Integer pdnsTtl;
        private Long domainId;
        private Long recordId;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SyncActionRequest {
        private List<SyncActionItem> items;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SyncActionResult {
        private int total;
        private int succeeded;
        private int failed;
        private List<String> errors;
    }
}
