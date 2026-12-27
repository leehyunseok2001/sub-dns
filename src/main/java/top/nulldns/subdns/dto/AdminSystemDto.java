package top.nulldns.subdns.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

// 관리자 시스템 점검·세션·Redis 브라우저 API DTO
public class AdminSystemDto {

    // --- 서비스 점검 ---

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MaintenanceResponse {
        private boolean enabled;
        private String message;
        private String expectedEnd;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MaintenanceUpdateRequest {
        private boolean enabled;
        private String message;
        private String expectedEnd;
        private boolean clearOtherSessions;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MaintenanceUpdateResponse {
        private boolean enabled;
        private String message;
        private String expectedEnd;
        private long clearedSessions;
    }

    // --- Redis 세션 관리 ---

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionCountResponse {
        private long activeSessions;
        private boolean currentSessionIncluded;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionClearRequest {
        private boolean excludeCurrent;
        private String confirmCode;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionClearResult {
        private long deletedSessions;
        private long deletedKeys;
        private boolean excludedCurrent;
    }

    // --- Redis 브라우저 조회 ---

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RedisSummaryResponse {
        private long dbSize;
        private Long usedMemoryBytes;
        private String usedMemoryHuman;
        private Long maxMemoryBytes;
        private String maxMemoryHuman;
        private Double usedRatioPercent;
        private String maxMemoryPolicy;
        private String rdbSave;
        private String aofEnabled;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RedisKeyItem {
        private String key;
        private String type;
        private long ttl;
        private String preview;
        private String namespace;
        private boolean protectedKey;
        private boolean readOnly;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RedisScanResponse {
        private String pattern;
        private String cursor;
        private String nextCursor;
        private boolean finished;
        private List<RedisKeyItem> items;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HashEntry {
        private String field;
        private String value;
        private boolean binary;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SetMember {
        private String value;
        private boolean binary;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ListItem {
        private long index;
        private String value;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ZSetMember {
        private String member;
        private double score;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RedisKeyDetailResponse {
        private String key;
        private String type;
        private long ttl;
        private Long memoryBytes;
        private String namespace;
        private boolean protectedKey;
        private boolean readOnly;
        private String protectedNote;
        private boolean truncated;
        private long totalLength;
        private String stringValue;
        private List<HashEntry> hashEntries;
        private List<SetMember> setMembers;
        private List<ListItem> listItems;
        private List<ZSetMember> zsetMembers;
    }

    // --- Redis 브라우저 변경 요청/응답 ---

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CreateKeyRequest {
        private String key;
        private String type;
        private Long ttl;
        private String stringValue;
        private String hashField;
        private String hashValue;
        private List<String> items;
        private String zsetMember;
        private Double zsetScore;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CreateKeyResponse {
        private String key;
        private String type;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class KeyOnlyRequest {
        private String key;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DeleteKeyResponse {
        private boolean deleted;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpdateStringRequest {
        private String key;
        private String value;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HashPutRequest {
        private String key;
        private String field;
        private String value;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HashDeleteRequest {
        private String key;
        private String field;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class KeyDeletedResponse {
        private boolean keyDeleted;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SetMemberRequest {
        private String key;
        private String member;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ListPushRequest {
        private String key;
        private String value;
        private String direction;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ListPopRequest {
        private String key;
        private String direction;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ListPopResponse {
        private String poppedValue;
        private boolean keyDeleted;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ListSetRequest {
        private String key;
        private long index;
        private String value;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ListRemoveRequest {
        private String key;
        private String value;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ListRemoveResponse {
        private long removedCount;
        private boolean keyDeleted;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ZSetPutRequest {
        private String key;
        private String member;
        private Double score;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ZSetDeleteRequest {
        private String key;
        private String member;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpdateTtlRequest {
        private String key;
        private long ttl;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RenameKeyRequest {
        private String key;
        private String newKey;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RenameKeyResponse {
        private String key;
    }
}
