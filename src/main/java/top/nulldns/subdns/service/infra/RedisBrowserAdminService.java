package top.nulldns.subdns.service.infra;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.api.async.RedisKeyAsyncCommands;
import io.lettuce.core.api.async.RedisServerAsyncCommands;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.DataType;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.connection.zset.Tuple;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.types.Expiration;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.dto.AdminSystemDto;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class RedisBrowserAdminService {

    private static final String SESSION_PREFIX = "spring:session:";
    private static final String LOCK_PREFIX = "lock:";
    private static final String SYSTEM_PREFIX = "system:";
    private static final String STATUS_PREFIX = "status:";
    private static final String METRICS_UV_PREFIX = "metrics:uv:";

    private static final int DEFAULT_SCAN_COUNT = 50;
    private static final int MIN_SCAN_COUNT = 1;
    private static final int MAX_SCAN_COUNT = 200;
    private static final int MAX_SCAN_ROUNDS = 10;
    private static final int MAX_COLLECTION_ITEMS = 200;
    private static final int PREVIEW_MAX_LENGTH = 80;
    private static final long ASYNC_TIMEOUT_SECONDS = 5L;

    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectProvider<MaintenanceModeService> maintenanceModeServiceProvider;

    /**
     * Redis 요약 정보 조회 (DBSIZE, INFO memory, CONFIG GET save/appendonly)
     */
    public AdminSystemDto.RedisSummaryResponse getSummary() {
        return stringRedisTemplate.execute((RedisCallback<AdminSystemDto.RedisSummaryResponse>) connection -> {
            Long dbSizeObj = connection.serverCommands().dbSize();
            long dbSize = dbSizeObj != null ? dbSizeObj : 0L;

            Properties memInfo = connection.serverCommands().info("memory");
            Long usedMemoryBytes = parseLongProp(memInfo, "used_memory");
            String usedMemoryHuman = readStringProp(memInfo, "used_memory_human", "-");
            Long maxMemoryBytes = parseLongProp(memInfo, "maxmemory");
            String maxMemoryHuman = readStringProp(memInfo, "maxmemory_human", "무제한");
            if (maxMemoryBytes != null && maxMemoryBytes == 0L) {
                maxMemoryHuman = "무제한";
            }
            String maxMemoryPolicy = readStringProp(memInfo, "maxmemory_policy", "-");

            Double usedRatioPercent = null;
            if (usedMemoryBytes != null && maxMemoryBytes != null && maxMemoryBytes > 0L) {
                usedRatioPercent = Math.round((usedMemoryBytes * 10000.0) / maxMemoryBytes) / 100.0;
            }

            String rdbSave = safeConfigGet(connection, "save", true);
            String aofEnabled = safeConfigGet(connection, "appendonly", false);

            return AdminSystemDto.RedisSummaryResponse.builder()
                    .dbSize(dbSize)
                    .usedMemoryBytes(usedMemoryBytes)
                    .usedMemoryHuman(usedMemoryHuman)
                    .maxMemoryBytes(maxMemoryBytes)
                    .maxMemoryHuman(maxMemoryHuman)
                    .usedRatioPercent(usedRatioPercent)
                    .maxMemoryPolicy(maxMemoryPolicy)
                    .rdbSave(rdbSave)
                    .aofEnabled(aofEnabled)
                    .build();
        });
    }

    /**
     * Stateless 커서 기반 SCAN 페이징 조회 (Lettuce RedisKeyAsyncCommands 네이티브 사용)
     */
    @SuppressWarnings("unchecked")
    public AdminSystemDto.RedisScanResponse scanKeys(String pattern, String cursor, int count) {
        String normalizedPattern = (pattern == null || pattern.isBlank()) ? "*" : pattern.trim();
        String normalizedCursor = (cursor == null || cursor.isBlank()) ? "0" : cursor.trim();
        int clampedCount = clampCount(count);

        return stringRedisTemplate.execute((RedisCallback<AdminSystemDto.RedisScanResponse>) connection -> {
            Map<String, byte[]> collectedKeys = new LinkedHashMap<>();
            String nextCursor = "0";
            boolean finished = true;

            Object nativeConn = connection.getNativeConnection();
            if (nativeConn instanceof RedisKeyAsyncCommands<?, ?> rawAsync) {
                RedisKeyAsyncCommands<byte[], byte[]> keyAsync = (RedisKeyAsyncCommands<byte[], byte[]>) rawAsync;
                String currentCursor = normalizedCursor;
                finished = false;

                for (int round = 0; round < MAX_SCAN_ROUNDS && collectedKeys.size() < clampedCount && !finished; round++) {
                    KeyScanCursor<byte[]> scanResult = executeNativeScan(keyAsync, currentCursor, normalizedPattern, clampedCount);
                    if (scanResult == null) {
                        finished = true;
                        currentCursor = "0";
                        break;
                    }
                    if (scanResult.getKeys() != null) {
                        for (byte[] rawKey : scanResult.getKeys()) {
                            if (rawKey == null) {
                                continue;
                            }
                            String keyStr = new String(rawKey, StandardCharsets.UTF_8);
                            collectedKeys.putIfAbsent(keyStr, rawKey);
                        }
                    }
                    currentCursor = (scanResult.getCursor() != null) ? scanResult.getCursor() : "0";
                    finished = scanResult.isFinished() || "0".equals(currentCursor);
                }
                nextCursor = currentCursor;
            } else {
                // 비-Lettuce 폴백
                ScanOptions options = ScanOptions.scanOptions()
                        .match(normalizedPattern)
                        .count(clampedCount)
                        .build();
                try (Cursor<byte[]> fallbackCursor = connection.keyCommands().scan(options)) {
                    while (fallbackCursor != null && fallbackCursor.hasNext() && collectedKeys.size() < clampedCount) {
                        byte[] rawKey = fallbackCursor.next();
                        String keyStr = new String(rawKey, StandardCharsets.UTF_8);
                        collectedKeys.putIfAbsent(keyStr, rawKey);
                    }
                }
            }

            List<AdminSystemDto.RedisKeyItem> items = new ArrayList<>(collectedKeys.size());
            for (Map.Entry<String, byte[]> entry : collectedKeys.entrySet()) {
                String keyStr = entry.getKey();
                byte[] keyBytes = entry.getValue();
                DataType type = connection.keyCommands().type(keyBytes);
                if (type == null || type == DataType.NONE) {
                    continue;
                }
                Long ttlObj = connection.keyCommands().ttl(keyBytes);
                long ttl = ttlObj != null ? ttlObj : -1L;

                items.add(AdminSystemDto.RedisKeyItem.builder()
                        .key(keyStr)
                        .type(type.code().toUpperCase(Locale.ROOT))
                        .ttl(ttl)
                        .preview(buildPreview(connection, keyStr, keyBytes, type))
                        .namespace(resolveNamespace(keyStr))
                        .protectedKey(isProtectedKey(keyStr))
                        .readOnly(isReadOnlyKey(keyStr))
                        .build());
            }

            return AdminSystemDto.RedisScanResponse.builder()
                    .pattern(normalizedPattern)
                    .cursor(normalizedCursor)
                    .nextCursor(nextCursor)
                    .finished(finished)
                    .items(items)
                    .build();
        });
    }

    /**
     * Redis 키 단건 상세 조회 (TYPE, TTL, MEMORY USAGE, 타입별 값 최대 200건)
     */
    public AdminSystemDto.RedisKeyDetailResponse getKeyDetail(String key) {
        String normalizedKey = requireKey(key);
        byte[] keyBytes = utf8(normalizedKey);

        return stringRedisTemplate.execute((RedisCallback<AdminSystemDto.RedisKeyDetailResponse>) connection -> {
            DataType type = connection.keyCommands().type(keyBytes);
            if (type == null || type == DataType.NONE) {
                throw new NoSuchElementException("키를 찾을 수 없습니다: " + normalizedKey);
            }

            Long ttlObj = connection.keyCommands().ttl(keyBytes);
            long ttl = ttlObj != null ? ttlObj : -1L;
            Long memoryBytes = safeMemoryUsage(connection, keyBytes);

            AdminSystemDto.RedisKeyDetailResponse.RedisKeyDetailResponseBuilder builder =
                    AdminSystemDto.RedisKeyDetailResponse.builder()
                            .key(normalizedKey)
                            .type(type.code().toUpperCase(Locale.ROOT))
                            .ttl(ttl)
                            .memoryBytes(memoryBytes)
                            .namespace(resolveNamespace(normalizedKey))
                            .protectedKey(isProtectedKey(normalizedKey))
                            .readOnly(isReadOnlyKey(normalizedKey))
                            .protectedNote(resolveProtectedNote(normalizedKey));

            switch (type) {
                case STRING -> {
                    byte[] rawVal = connection.stringCommands().get(keyBytes);
                    FormattedValue formatted = formatSafeValue(rawVal);
                    if (formatted.binary()) {
                        builder.readOnly(true);
                    }
                    builder.stringValue(formatted.text())
                            .totalLength(rawVal != null ? rawVal.length : 0L)
                            .truncated(false);
                }
                case HASH -> {
                    Map<byte[], byte[]> rawMap = connection.hashCommands().hGetAll(keyBytes);
                    List<AdminSystemDto.HashEntry> entries = new ArrayList<>();
                    long total = rawMap != null ? rawMap.size() : 0L;
                    if (rawMap != null) {
                        List<Map.Entry<String, byte[]>> sorted = new ArrayList<>(rawMap.size());
                        for (Map.Entry<byte[], byte[]> e : rawMap.entrySet()) {
                            sorted.add(Map.entry(new String(e.getKey(), StandardCharsets.UTF_8), e.getValue()));
                        }
                        sorted.sort(Comparator.comparing(Map.Entry::getKey));
                        int limit = Math.min(sorted.size(), MAX_COLLECTION_ITEMS);
                        for (int i = 0; i < limit; i++) {
                            Map.Entry<String, byte[]> e = sorted.get(i);
                            FormattedValue fv = formatSafeValue(e.getValue());
                            entries.add(AdminSystemDto.HashEntry.builder()
                                    .field(e.getKey())
                                    .value(fv.text())
                                    .binary(fv.binary())
                                    .build());
                        }
                    }
                    builder.hashEntries(entries)
                            .totalLength(total)
                            .truncated(total > MAX_COLLECTION_ITEMS);
                }
                case SET -> {
                    Set<byte[]> rawSet = connection.setCommands().sMembers(keyBytes);
                    List<AdminSystemDto.SetMember> members = new ArrayList<>();
                    long total = rawSet != null ? rawSet.size() : 0L;
                    if (rawSet != null) {
                        int count = 0;
                        for (byte[] raw : rawSet) {
                            if (count >= MAX_COLLECTION_ITEMS) {
                                break;
                            }
                            FormattedValue fv = formatSafeValue(raw);
                            members.add(AdminSystemDto.SetMember.builder()
                                    .value(fv.text())
                                    .binary(fv.binary())
                                    .build());
                            count++;
                        }
                    }
                    builder.setMembers(members)
                            .totalLength(total)
                            .truncated(total > MAX_COLLECTION_ITEMS);
                }
                case LIST -> {
                    Long lenObj = connection.listCommands().lLen(keyBytes);
                    long total = lenObj != null ? lenObj : 0L;
                    List<byte[]> rawList = connection.listCommands().lRange(keyBytes, 0, MAX_COLLECTION_ITEMS - 1L);
                    List<AdminSystemDto.ListItem> items = new ArrayList<>();
                    if (rawList != null) {
                        for (int i = 0; i < rawList.size(); i++) {
                            FormattedValue fv = formatSafeValue(rawList.get(i));
                            items.add(AdminSystemDto.ListItem.builder()
                                    .index(i)
                                    .value(fv.text())
                                    .build());
                        }
                    }
                    builder.listItems(items)
                            .totalLength(total)
                            .truncated(total > MAX_COLLECTION_ITEMS);
                }
                case ZSET -> {
                    Long cardObj = connection.zSetCommands().zCard(keyBytes);
                    long total = cardObj != null ? cardObj : 0L;
                    Set<Tuple> tuples = connection.zSetCommands().zRangeWithScores(keyBytes, 0, MAX_COLLECTION_ITEMS - 1L);
                    List<AdminSystemDto.ZSetMember> members = new ArrayList<>();
                    if (tuples != null) {
                        for (Tuple tuple : tuples) {
                            FormattedValue fv = formatSafeValue(tuple.getValue());
                            members.add(AdminSystemDto.ZSetMember.builder()
                                    .member(fv.text())
                                    .score(tuple.getScore() != null ? tuple.getScore() : 0.0)
                                    .build());
                        }
                    }
                    builder.zsetMembers(members)
                            .totalLength(total)
                            .truncated(total > MAX_COLLECTION_ITEMS);
                }
                default -> builder.totalLength(0L).truncated(false);
            }

            return builder.build();
        });
    }

    /**
     * 신규 Redis 키 생성 (중복 키 및 spring:session:* 접두사 생성 차단)
     */
    public AdminSystemDto.CreateKeyResponse createKey(AdminSystemDto.CreateKeyRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("요청 본문이 비어 있습니다.");
        }
        String key = requireKey(request.getKey());
        if (isReadOnlyKey(key)) {
            throw new IllegalStateException("spring:session:* 네임스페이스에는 직접 키를 생성할 수 없습니다.");
        }
        String type = request.getType() != null ? request.getType().trim().toUpperCase(Locale.ROOT) : "";
        Long ttl = request.getTtl();
        if (ttl != null && ttl != -1L && ttl < 1L) {
            throw new IllegalArgumentException("TTL은 -1(영구) 또는 1초 이상이어야 합니다.");
        }

        byte[] keyBytes = utf8(key);
        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            if (Boolean.TRUE.equals(connection.keyCommands().exists(keyBytes))) {
                throw new IllegalStateException("이미 존재하는 키입니다: " + key);
            }

            switch (type) {
                case "STRING" -> {
                    String val = request.getStringValue() != null ? request.getStringValue() : "";
                    connection.stringCommands().set(keyBytes, utf8(val));
                }
                case "HASH" -> {
                    String field = requireNonBlank(request.getHashField(), "HASH 필드 이름을 입력해야 합니다.");
                    String val = request.getHashValue() != null ? request.getHashValue() : "";
                    connection.hashCommands().hSet(keyBytes, utf8(field), utf8(val));
                }
                case "SET" -> {
                    byte[][] members = requireNonEmptyItems(request.getItems(), "SET 멤버를 1개 이상 입력해야 합니다.");
                    connection.setCommands().sAdd(keyBytes, members);
                }
                case "LIST" -> {
                    byte[][] items = requireNonEmptyItems(request.getItems(), "LIST 항목을 1개 이상 입력해야 합니다.");
                    connection.listCommands().rPush(keyBytes, items);
                }
                case "ZSET" -> {
                    String member = requireNonBlank(request.getZsetMember(), "ZSET 멤버를 입력해야 합니다.");
                    if (request.getZsetScore() == null || Double.isNaN(request.getZsetScore()) || Double.isInfinite(request.getZsetScore())) {
                        throw new IllegalArgumentException("유효한 ZSET 점수를 입력해야 합니다.");
                    }
                    connection.zSetCommands().zAdd(keyBytes, request.getZsetScore(), utf8(member));
                }
                default -> throw new IllegalArgumentException("지원하지 않는 Redis 타입입니다: " + type);
            }

            if (ttl != null && ttl > 0L) {
                connection.keyCommands().expire(keyBytes, ttl);
            }
            return null;
        });

        notifyMaintenanceIfNeeded(key);
        return AdminSystemDto.CreateKeyResponse.builder().key(key).type(type).build();
    }

    /**
     * STRING 값 수정 (기존 TTL 유지: SET ... KEEPTTL)
     */
    public void updateString(String key, String value) {
        String normalizedKey = requireWritableKey(key);
        byte[] keyBytes = utf8(normalizedKey);
        byte[] valBytes = utf8(value != null ? value : "");

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.STRING);
            byte[] existing = connection.stringCommands().get(keyBytes);
            if (existing != null && formatSafeValue(existing).binary()) {
                throw new IllegalStateException("바이너리 값은 수정할 수 없습니다.");
            }
            connection.stringCommands().set(keyBytes, valBytes, Expiration.keepTtl(), RedisStringCommands.SetOption.UPSERT);
            return null;
        });
        notifyMaintenanceIfNeeded(normalizedKey);
    }

    /**
     * HASH 필드 추가/수정 (HSET)
     */
    public void putHashField(String key, String field, String value) {
        String normalizedKey = requireWritableKey(key);
        String normalizedField = requireNonBlank(field, "HASH 필드 이름을 입력해야 합니다.");
        byte[] keyBytes = utf8(normalizedKey);

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.HASH);
            connection.hashCommands().hSet(keyBytes, utf8(normalizedField), utf8(value != null ? value : ""));
            return null;
        });
        notifyMaintenanceIfNeeded(normalizedKey);
    }

    /**
     * HASH 필드 삭제 (HDEL, 마지막 필드 삭제 시 keyDeleted=true)
     */
    public AdminSystemDto.KeyDeletedResponse deleteHashField(String key, String field) {
        String normalizedKey = requireWritableKey(key);
        String normalizedField = requireNonBlank(field, "삭제할 HASH 필드 이름을 입력해야 합니다.");
        byte[] keyBytes = utf8(normalizedKey);

        boolean keyDeleted = Boolean.TRUE.equals(stringRedisTemplate.execute((RedisCallback<Boolean>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.HASH);
            connection.hashCommands().hDel(keyBytes, utf8(normalizedField));
            return !Boolean.TRUE.equals(connection.keyCommands().exists(keyBytes));
        }));
        notifyMaintenanceIfNeeded(normalizedKey);
        return AdminSystemDto.KeyDeletedResponse.builder().keyDeleted(keyDeleted).build();
    }

    /**
     * SET 멤버 추가 (SADD)
     */
    public void addSetMember(String key, String member) {
        String normalizedKey = requireWritableKey(key);
        String normalizedMember = requireNonBlank(member, "추가할 SET 멤버를 입력해야 합니다.");
        byte[] keyBytes = utf8(normalizedKey);

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.SET);
            connection.setCommands().sAdd(keyBytes, utf8(normalizedMember));
            return null;
        });
        notifyMaintenanceIfNeeded(normalizedKey);
    }

    /**
     * SET 멤버 삭제 (SREM, 마지막 멤버 삭제 시 keyDeleted=true)
     */
    public AdminSystemDto.KeyDeletedResponse removeSetMember(String key, String member) {
        String normalizedKey = requireWritableKey(key);
        String normalizedMember = requireNonBlank(member, "삭제할 SET 멤버를 입력해야 합니다.");
        byte[] keyBytes = utf8(normalizedKey);

        boolean keyDeleted = Boolean.TRUE.equals(stringRedisTemplate.execute((RedisCallback<Boolean>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.SET);
            connection.setCommands().sRem(keyBytes, utf8(normalizedMember));
            return !Boolean.TRUE.equals(connection.keyCommands().exists(keyBytes));
        }));
        notifyMaintenanceIfNeeded(normalizedKey);
        return AdminSystemDto.KeyDeletedResponse.builder().keyDeleted(keyDeleted).build();
    }

    /**
     * LIST 항목 추가 (LPUSH / RPUSH)
     */
    public void pushListItem(String key, String value, String direction) {
        String normalizedKey = requireWritableKey(key);
        if (value == null) {
            throw new IllegalArgumentException("추가할 LIST 값을 입력해야 합니다.");
        }
        boolean left = isLeftDirection(direction);
        byte[] keyBytes = utf8(normalizedKey);

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.LIST);
            if (left) {
                connection.listCommands().lPush(keyBytes, utf8(value));
            } else {
                connection.listCommands().rPush(keyBytes, utf8(value));
            }
            return null;
        });
        notifyMaintenanceIfNeeded(normalizedKey);
    }

    /**
     * LIST 항목 꺼내기 (LPOP / RPOP)
     */
    public AdminSystemDto.ListPopResponse popListItem(String key, String direction) {
        String normalizedKey = requireWritableKey(key);
        boolean left = isLeftDirection(direction);
        byte[] keyBytes = utf8(normalizedKey);

        AdminSystemDto.ListPopResponse response = stringRedisTemplate.execute((RedisCallback<AdminSystemDto.ListPopResponse>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.LIST);
            byte[] popped = left ? connection.listCommands().lPop(keyBytes) : connection.listCommands().rPop(keyBytes);
            boolean keyDeleted = !Boolean.TRUE.equals(connection.keyCommands().exists(keyBytes));
            String poppedValue = popped != null ? formatSafeValue(popped).text() : null;
            return AdminSystemDto.ListPopResponse.builder()
                    .poppedValue(poppedValue)
                    .keyDeleted(keyDeleted)
                    .build();
        });
        notifyMaintenanceIfNeeded(normalizedKey);
        return response;
    }

    /**
     * LIST 인덱스 값 수정 (LSET)
     */
    public void setListItem(String key, long index, String value) {
        String normalizedKey = requireWritableKey(key);
        if (value == null) {
            throw new IllegalArgumentException("수정할 LIST 값을 입력해야 합니다.");
        }
        byte[] keyBytes = utf8(normalizedKey);

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.LIST);
            Long lenObj = connection.listCommands().lLen(keyBytes);
            long len = lenObj != null ? lenObj : 0L;
            if (index < 0 || index >= len) {
                throw new IllegalArgumentException("리스트 인덱스가 범위를 벗어났습니다 (0 ~ " + Math.max(0, len - 1) + ").");
            }
            List<byte[]> existingItem = connection.listCommands().lRange(keyBytes, index, index);
            if (existingItem != null && !existingItem.isEmpty() && formatSafeValue(existingItem.get(0)).binary()) {
                throw new IllegalStateException("바이너리 값은 수정할 수 없습니다.");
            }
            connection.listCommands().lSet(keyBytes, index, utf8(value));
            return null;
        });
        notifyMaintenanceIfNeeded(normalizedKey);
    }

    /**
     * LIST 값 1건 삭제 (LREM count=1)
     */
    public AdminSystemDto.ListRemoveResponse removeListItem(String key, String value) {
        String normalizedKey = requireWritableKey(key);
        if (value == null) {
            throw new IllegalArgumentException("삭제할 LIST 값을 입력해야 합니다.");
        }
        byte[] keyBytes = utf8(normalizedKey);

        AdminSystemDto.ListRemoveResponse response = stringRedisTemplate.execute((RedisCallback<AdminSystemDto.ListRemoveResponse>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.LIST);
            Long removed = connection.listCommands().lRem(keyBytes, 1L, utf8(value));
            boolean keyDeleted = !Boolean.TRUE.equals(connection.keyCommands().exists(keyBytes));
            return AdminSystemDto.ListRemoveResponse.builder()
                    .removedCount(removed != null ? removed : 0L)
                    .keyDeleted(keyDeleted)
                    .build();
        });
        notifyMaintenanceIfNeeded(normalizedKey);
        return response;
    }

    /**
     * ZSET 멤버 추가/점수 수정 (ZADD)
     */
    public void putZsetMember(String key, String member, Double score) {
        String normalizedKey = requireWritableKey(key);
        String normalizedMember = requireNonBlank(member, "ZSET 멤버를 입력해야 합니다.");
        if (score == null || Double.isNaN(score) || Double.isInfinite(score)) {
            throw new IllegalArgumentException("유효한 ZSET 점수를 입력해야 합니다.");
        }
        byte[] keyBytes = utf8(normalizedKey);

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.ZSET);
            connection.zSetCommands().zAdd(keyBytes, score, utf8(normalizedMember));
            return null;
        });
        notifyMaintenanceIfNeeded(normalizedKey);
    }

    /**
     * ZSET 멤버 삭제 (ZREM)
     */
    public AdminSystemDto.KeyDeletedResponse removeZsetMember(String key, String member) {
        String normalizedKey = requireWritableKey(key);
        String normalizedMember = requireNonBlank(member, "삭제할 ZSET 멤버를 입력해야 합니다.");
        byte[] keyBytes = utf8(normalizedKey);

        boolean keyDeleted = Boolean.TRUE.equals(stringRedisTemplate.execute((RedisCallback<Boolean>) connection -> {
            requireKeyType(connection, keyBytes, normalizedKey, DataType.ZSET);
            connection.zSetCommands().zRem(keyBytes, utf8(normalizedMember));
            return !Boolean.TRUE.equals(connection.keyCommands().exists(keyBytes));
        }));
        notifyMaintenanceIfNeeded(normalizedKey);
        return AdminSystemDto.KeyDeletedResponse.builder().keyDeleted(keyDeleted).build();
    }

    /**
     * TTL 변경 (-1이면 PERSIST, >=1이면 EXPIRE; spring:session:* 포함 허용)
     */
    public void updateTtl(String key, long ttl) {
        String normalizedKey = requireKey(key);
        if (ttl != -1L && ttl < 1L) {
            throw new IllegalArgumentException("TTL은 -1(영구) 또는 1초 이상이어야 합니다.");
        }
        byte[] keyBytes = utf8(normalizedKey);

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            if (!Boolean.TRUE.equals(connection.keyCommands().exists(keyBytes))) {
                throw new NoSuchElementException("키를 찾을 수 없습니다: " + normalizedKey);
            }
            if (ttl == -1L) {
                connection.keyCommands().persist(keyBytes);
            } else {
                connection.keyCommands().expire(keyBytes, ttl);
            }
            return null;
        });
        notifyMaintenanceIfNeeded(normalizedKey);
    }

    /**
     * 키 이름 변경 (RENAMENX; 보호 키 및 spring:session:* 대상 차단)
     */
    public AdminSystemDto.RenameKeyResponse renameKey(String key, String newKey) {
        String oldKey = requireKey(key);
        if (isProtectedKey(oldKey)) {
            throw new IllegalStateException("보호 네임스페이스 키는 이름을 변경할 수 없습니다: " + oldKey);
        }
        String targetKey = requireKey(newKey);
        if (isProtectedKey(targetKey)) {
            throw new IllegalStateException("보호 네임스페이스로 이름을 변경할 수 없습니다: " + targetKey);
        }
        if (oldKey.equals(targetKey)) {
            throw new IllegalArgumentException("기존 키 이름과 동일합니다.");
        }

        byte[] oldBytes = utf8(oldKey);
        byte[] newBytes = utf8(targetKey);

        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            if (!Boolean.TRUE.equals(connection.keyCommands().exists(oldBytes))) {
                throw new NoSuchElementException("키를 찾을 수 없습니다: " + oldKey);
            }
            Boolean renamed = connection.keyCommands().renameNX(oldBytes, newBytes);
            if (!Boolean.TRUE.equals(renamed)) {
                throw new IllegalStateException("대상 키가 이미 존재합니다: " + targetKey);
            }
            return null;
        });
        notifyMaintenanceIfNeeded(targetKey);
        return AdminSystemDto.RenameKeyResponse.builder().key(targetKey).build();
    }

    /**
     * 키 삭제 (UNLINK; spring:session:* 포함 허용)
     */
    public AdminSystemDto.DeleteKeyResponse deleteKey(String key) {
        String normalizedKey = requireKey(key);
        byte[] keyBytes = utf8(normalizedKey);

        Long unlinked = stringRedisTemplate.execute((RedisCallback<Long>) connection ->
                connection.keyCommands().unlink(keyBytes)
        );
        boolean deleted = unlinked != null && unlinked > 0L;
        if (deleted) {
            notifyMaintenanceIfNeeded(normalizedKey);
        }
        return AdminSystemDto.DeleteKeyResponse.builder().deleted(deleted).build();
    }

    // --- 내부 유틸리티 ---

    private KeyScanCursor<byte[]> executeNativeScan(
            RedisKeyAsyncCommands<byte[], byte[]> keyAsync,
            String cursor,
            String pattern,
            int count) {
        try {
            ScanArgs args = ScanArgs.Builder.matches(pattern).limit(count);
            return keyAsync.scan(ScanCursor.of(cursor), args).get(ASYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Redis SCAN 대기 중 인터럽트가 발생했습니다.", e);
        } catch (Exception e) {
            throw new IllegalStateException("Redis SCAN 실행에 실패했습니다: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private Long safeMemoryUsage(RedisConnection connection, byte[] keyBytes) {
        Object nativeConn = connection.getNativeConnection();
        if (!(nativeConn instanceof RedisServerAsyncCommands<?, ?> rawAsync)) {
            return null;
        }
        try {
            RedisServerAsyncCommands<byte[], byte[]> serverAsync = (RedisServerAsyncCommands<byte[], byte[]>) rawAsync;
            return serverAsync.memoryUsage(keyBytes).get(ASYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.debug("MEMORY USAGE 조회 실패 (폴백 null): {}", e.toString());
            return null;
        }
    }

    private String safeConfigGet(RedisConnection connection, String param, boolean emptyMeansDisabled) {
        try {
            Properties props = connection.serverCommands().getConfig(param);
            if (props == null) {
                return "확인 불가";
            }
            String value = props.getProperty(param);
            if (value == null) {
                return "확인 불가";
            }
            if (emptyMeansDisabled && value.isBlank()) {
                return "비활성";
            }
            return value;
        } catch (Exception e) {
            log.debug("CONFIG GET {} 실패 (폴백): {}", param, e.toString());
            return "확인 불가";
        }
    }

    private String buildPreview(RedisConnection connection, String key, byte[] keyBytes, DataType type) {
        if (isReadOnlyKey(key)) {
            return switch (type) {
                case HASH -> {
                    Long len = connection.hashCommands().hLen(keyBytes);
                    yield "Spring Session (" + (len != null ? len : 0L) + "개 필드 · 바이너리)";
                }
                case STRING -> "Spring Session 만료 감시 키";
                case SET -> {
                    Long card = connection.setCommands().sCard(keyBytes);
                    yield "Spring Session 인덱스/만료 (" + (card != null ? card : 0L) + "개)";
                }
                default -> "Spring Session 내부 키";
            };
        }

        return switch (type) {
            case STRING -> {
                byte[] raw = connection.stringCommands().getRange(keyBytes, 0, 127);
                if (raw == null) {
                    raw = connection.stringCommands().get(keyBytes);
                }
                FormattedValue fv = formatSafeValue(raw);
                String singleLine = fv.text().replace("\r", " ").replace("\n", " ");
                yield singleLine.length() > PREVIEW_MAX_LENGTH
                        ? singleLine.substring(0, PREVIEW_MAX_LENGTH) + "…"
                        : singleLine;
            }
            case HASH -> {
                Long len = connection.hashCommands().hLen(keyBytes);
                yield (len != null ? len : 0L) + "개 필드";
            }
            case SET -> {
                Long card = connection.setCommands().sCard(keyBytes);
                yield (card != null ? card : 0L) + "개 멤버";
            }
            case LIST -> {
                Long len = connection.listCommands().lLen(keyBytes);
                yield (len != null ? len : 0L) + "개 항목";
            }
            case ZSET -> {
                Long card = connection.zSetCommands().zCard(keyBytes);
                yield (card != null ? card : 0L) + "개 멤버";
            }
            default -> type.code().toUpperCase(Locale.ROOT);
        };
    }

    private FormattedValue formatSafeValue(byte[] raw) {
        if (raw == null) {
            return new FormattedValue("", false);
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xAC && (raw[1] & 0xFF) == 0xED) {
            return new FormattedValue("[Java 직렬화 바이너리 · " + raw.length + " B]", true);
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer decoded = decoder.decode(ByteBuffer.wrap(raw));
            String text = decoded.toString();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') {
                    return new FormattedValue("[바이너리 · " + raw.length + " B]", true);
                }
            }
            return new FormattedValue(text, false);
        } catch (CharacterCodingException e) {
            return new FormattedValue("[바이너리 · " + raw.length + " B]", true);
        }
    }

    private void requireKeyType(RedisConnection connection, byte[] keyBytes, String key, DataType expected) {
        DataType actual = connection.keyCommands().type(keyBytes);
        if (actual == null || actual == DataType.NONE) {
            throw new NoSuchElementException("키를 찾을 수 없습니다: " + key);
        }
        if (actual != expected) {
            throw new IllegalStateException("키 타입이 일치하지 않습니다 (예상: " + expected.code() + ", 실제: " + actual.code() + ").");
        }
    }

    private String requireWritableKey(String key) {
        String normalized = requireKey(key);
        if (isReadOnlyKey(normalized)) {
            throw new IllegalStateException("읽기 전용 보호 키는 값을 수정할 수 없습니다: " + normalized);
        }
        return normalized;
    }

    private String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Redis 키 이름을 입력해야 합니다.");
        }
        return key;
    }

    private String requireNonBlank(String value, String errorMessage) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(errorMessage);
        }
        return value;
    }

    private byte[][] requireNonEmptyItems(List<String> items, String errorMessage) {
        if (items == null) {
            throw new IllegalArgumentException(errorMessage);
        }
        List<byte[]> nonBlank = items.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(this::utf8)
                .toList();
        if (nonBlank.isEmpty()) {
            throw new IllegalArgumentException(errorMessage);
        }
        return nonBlank.toArray(new byte[0][]);
    }

    private boolean isLeftDirection(String direction) {
        if (direction == null || direction.isBlank() || "RIGHT".equalsIgnoreCase(direction.trim())) {
            return false;
        }
        if ("LEFT".equalsIgnoreCase(direction.trim())) {
            return true;
        }
        throw new IllegalArgumentException("방향은 LEFT 또는 RIGHT여야 합니다.");
    }

    private boolean isReadOnlyKey(String key) {
        return key.startsWith(SESSION_PREFIX);
    }

    private boolean isProtectedKey(String key) {
        return key.startsWith(SESSION_PREFIX)
                || key.startsWith(LOCK_PREFIX)
                || key.startsWith(SYSTEM_PREFIX)
                || key.startsWith(STATUS_PREFIX);
    }

    private String resolveNamespace(String key) {
        if (key.startsWith(SESSION_PREFIX)) {
            return "spring:session";
        }
        if (key.startsWith(METRICS_UV_PREFIX)) {
            return "metrics:uv";
        }
        int colon = key.indexOf(':');
        return colon > 0 ? key.substring(0, colon) : "other";
    }

    private String resolveProtectedNote(String key) {
        if (key.startsWith(SESSION_PREFIX)) {
            return "Spring Session 내부 키입니다. 바이너리 손상 방지를 위해 값 수정과 이름 변경이 차단되어 있으며, TTL 변경과 키 삭제만 허용됩니다.";
        }
        if (MaintenanceModeService.REDIS_KEY.equals(key)) {
            return "서비스 점검 모드 설정 키입니다. 수정·삭제·TTL 변경 시 전체 서버 점검 캐시가 즉시 동기화됩니다. (이름 변경 차단)";
        }
        if (key.startsWith(LOCK_PREFIX)) {
            return "분산 락 보호 키입니다. 임의 수정·삭제 시 동시성 제어가 깨질 수 있습니다. (이름 변경 차단)";
        }
        if (key.startsWith(SYSTEM_PREFIX) || key.startsWith(STATUS_PREFIX)) {
            return "시스템 내부 상태 키입니다. 이름 변경(RENAMENX)이 차단되어 있습니다.";
        }
        return null;
    }

    private void notifyMaintenanceIfNeeded(String key) {
        if (!MaintenanceModeService.REDIS_KEY.equals(key)) {
            return;
        }
        MaintenanceModeService maintenanceModeService = maintenanceModeServiceProvider.getIfAvailable();
        if (maintenanceModeService != null) {
            maintenanceModeService.refreshMaintenance(true);
        }
    }

    private int clampCount(int count) {
        if (count <= 0) {
            return DEFAULT_SCAN_COUNT;
        }
        return Math.max(MIN_SCAN_COUNT, Math.min(MAX_SCAN_COUNT, count));
    }

    private Long parseLongProp(Properties props, String key) {
        if (props == null) {
            return null;
        }
        String raw = props.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String readStringProp(Properties props, String key, String fallback) {
        if (props == null) {
            return fallback;
        }
        String raw = props.getProperty(key);
        return (raw != null && !raw.isBlank()) ? raw.trim() : fallback;
    }

    private byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private record FormattedValue(String text, boolean binary) {}
}
