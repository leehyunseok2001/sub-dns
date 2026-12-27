package top.nulldns.subdns.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import top.nulldns.subdns.common.vo.RecordType;

import java.util.List;

public class PDNSDto {
    @Data
    public static class RecordItem {
        private String type;
        private String content;
    }

    @Data
    public static class SyncRecordsRequest {
        private String subDomain;
        private String zone;
        private List<RecordItem> records;
    }

    @Data
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Rrset {
        private String name;    // fullDomain
        private RecordType type;

        private Integer ttl;

        @JsonProperty("changetype")
        private String changeType;

        private List<Record> records;
    }

    @Data
    @Builder
    public static class Record {
        private String content;

        @Builder.Default
        private boolean disabled = false;
    }

    @Data
    @Builder
    @JsonIgnoreProperties(ignoreUnknown = true)
    @EqualsAndHashCode
    public static class ZoneName {
        private String name;    // zone domain
    }

    // PowerDNS Zone 상세 조회 응답 (정합성 점검용)
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ZoneDetail {
        private String name;
        private List<ZoneRrset> rrsets;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ZoneRrset {
        private String name;
        private String type;
        private Integer ttl;
        private List<Record> records;
    }

    @Data
    @Builder
    public static class CanAddSubDomainZones {
        private String subDomain;
        private List<ZoneAddCapability> zones;
    }

    @Data
    @Builder
    public static class ZoneAddCapability {
        private String name;    // zone domain
        private boolean canAdd;
    }
}
