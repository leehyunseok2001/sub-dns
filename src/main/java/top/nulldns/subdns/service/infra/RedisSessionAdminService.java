package top.nulldns.subdns.service.infra;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.dto.AdminSystemDto;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class RedisSessionAdminService {

    private static final String SESSION_ALL_PATTERN = "spring:session:*";
    private static final String SESSION_KEY_PREFIX = "spring:session:sessions:";
    private static final String SESSION_EXPIRES_PREFIX = "spring:session:sessions:expires:";
    private static final String SESSION_KEY_PATTERN = SESSION_KEY_PREFIX + "*";
    private static final int SCAN_COUNT = 500;
    private static final int UNLINK_BATCH_SIZE = 500;

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * 현재 활성 Spring Session 수 집계 (spring:session:sessions:expires:* 제외, 역직렬화 없음)
     */
    public long countActiveSessions() {
        Long count = stringRedisTemplate.execute((RedisCallback<Long>) connection -> {
            Set<String> sessionKeys = new HashSet<>();
            ScanOptions options = ScanOptions.scanOptions()
                    .match(SESSION_KEY_PATTERN)
                    .count(SCAN_COUNT)
                    .build();
            try (Cursor<byte[]> cursor = connection.keyCommands().scan(options)) {
                while (cursor != null && cursor.hasNext()) {
                    String key = new String(cursor.next(), StandardCharsets.UTF_8);
                    if (isSessionHashKey(key)) {
                        sessionKeys.add(key);
                    }
                }
            }
            return (long) sessionKeys.size();
        });
        return count != null ? count : 0L;
    }

    /**
     * Spring Session 키 일괄 UNLINK 삭제
     * @param excludeCurrent   true면 현재 관리자 세션(sessions:<id>, sessions:expires:<id>) 제외
     * @param currentSessionId 현재 요청의 세션 ID
     */
    public AdminSystemDto.SessionClearResult clearSessions(boolean excludeCurrent, String currentSessionId) {
        if (excludeCurrent && (currentSessionId == null || currentSessionId.isBlank())) {
            throw new IllegalArgumentException("현재 세션 ID를 확인할 수 없어 본인 제외 초기화를 수행할 수 없습니다.");
        }

        String currentSessionKey = excludeCurrent ? SESSION_KEY_PREFIX + currentSessionId : null;
        String currentExpiresKey = excludeCurrent ? SESSION_EXPIRES_PREFIX + currentSessionId : null;
        String pattern = excludeCurrent ? SESSION_KEY_PATTERN : SESSION_ALL_PATTERN;

        AdminSystemDto.SessionClearResult result = stringRedisTemplate.execute(
                (RedisCallback<AdminSystemDto.SessionClearResult>) connection -> {
                    Set<String> seenKeys = new HashSet<>();
                    List<byte[]> batch = new ArrayList<>(UNLINK_BATCH_SIZE);
                    long deletedSessions = 0L;
                    long deletedKeys = 0L;

                    ScanOptions options = ScanOptions.scanOptions()
                            .match(pattern)
                            .count(SCAN_COUNT)
                            .build();
                    try (Cursor<byte[]> cursor = connection.keyCommands().scan(options)) {
                        while (cursor != null && cursor.hasNext()) {
                            byte[] rawKey = cursor.next();
                            String key = new String(rawKey, StandardCharsets.UTF_8);

                            if (excludeCurrent && (key.equals(currentSessionKey) || key.equals(currentExpiresKey))) {
                                continue;
                            }
                            if (!seenKeys.add(key)) {
                                continue;
                            }
                            if (isSessionHashKey(key)) {
                                deletedSessions++;
                            }

                            batch.add(rawKey);
                            if (batch.size() >= UNLINK_BATCH_SIZE) {
                                deletedKeys += unlinkBatch(connection, batch);
                                batch.clear();
                            }
                        }
                    }

                    if (!batch.isEmpty()) {
                        deletedKeys += unlinkBatch(connection, batch);
                    }

                    return AdminSystemDto.SessionClearResult.builder()
                            .deletedSessions(deletedSessions)
                            .deletedKeys(deletedKeys)
                            .excludedCurrent(excludeCurrent)
                            .build();
                }
        );

        return result != null ? result : AdminSystemDto.SessionClearResult.builder()
                .deletedSessions(0L)
                .deletedKeys(0L)
                .excludedCurrent(excludeCurrent)
                .build();
    }

    private boolean isSessionHashKey(String key) {
        return key.startsWith(SESSION_KEY_PREFIX) && !key.startsWith(SESSION_EXPIRES_PREFIX);
    }

    private long unlinkBatch(org.springframework.data.redis.connection.RedisConnection connection, List<byte[]> batch) {
        Long unlinked = connection.keyCommands().unlink(batch.toArray(new byte[0][]));
        return unlinked != null ? unlinked : 0L;
    }
}
