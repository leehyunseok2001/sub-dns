package top.nulldns.subdns.service.infra;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.config.finalconfig.Event;
import top.nulldns.subdns.config.finalconfig.PubSubChannel;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class MaintenanceModeService {

    public static final String REDIS_KEY = "system:maintenance";
    public static final String DEFAULT_MESSAGE = "안정적인 서비스 제공을 위해 시스템 점검을 진행하고 있습니다.\n점검이 완료되는 대로 정상적으로 이용하실 수 있습니다.\n이용에 불편을 드려 죄송합니다.";

    private static final DateTimeFormatter DISPLAY_DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public record MaintenanceState(boolean enabled, String message, String expectedEnd) {}

    private final StringRedisTemplate stringRedisTemplate;
    private final InstanceIdProvider instanceIdProvider;

    private volatile MaintenanceState currentState = new MaintenanceState(false, DEFAULT_MESSAGE, "");

    @PostConstruct
    void init() {
        refreshMaintenance(false);
    }

    /**
     * 현재 서비스 점검 모드 활성화 여부 반환 (로컬 volatile 캐시 조회)
     */
    public boolean isMaintenanceEnabled() {
        return currentState.enabled();
    }

    /**
     * 현재 서비스 점검 상태 스냅샷 반환
     */
    public MaintenanceState getState() {
        return currentState;
    }

    /**
     * Redis HASH(system:maintenance)에 점검 상태를 저장하고 로컬 캐시 갱신 및 Pub/Sub 전파
     */
    public MaintenanceState updateMaintenance(boolean enabled, String message, String expectedEnd) {
        if (stringRedisTemplate == null) {
            throw new IllegalStateException("Redis 연결을 사용할 수 없습니다.");
        }
        HashOperations<String, Object, Object> hashOps = stringRedisTemplate.opsForHash();
        if (hashOps == null) {
            throw new IllegalStateException("Redis HASH 작업을 사용할 수 없습니다.");
        }

        String normalizedMessage = normalizeMessage(message);
        String normalizedExpectedEnd = normalizeExpectedEnd(expectedEnd);

        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("enabled", String.valueOf(enabled));
        payload.put("message", normalizedMessage);
        payload.put("expectedEnd", normalizedExpectedEnd);

        // Redis 저장 실패 시 예외 전파 (로컬 캐시는 갱신하지 않음)
        hashOps.putAll(REDIS_KEY, payload);

        MaintenanceState newState = new MaintenanceState(enabled, normalizedMessage, normalizedExpectedEnd);
        this.currentState = newState;

        publishRefreshEvent();
        return newState;
    }

    /**
     * Redis HASH에서 점검 상태를 재조회하여 로컬 캐시 동기화 (부팅/장애 시 fail-open)
     * @param sendEvent true면 다른 서버에도 REFRESH_MAINTENANCE 이벤트 전파
     */
    public void refreshMaintenance(boolean sendEvent) {
        if (sendEvent) {
            publishRefreshEvent();
        }

        if (stringRedisTemplate == null) {
            log.debug("StringRedisTemplate이 null이므로 점검 상태 기본값 유지");
            return;
        }

        try {
            HashOperations<String, Object, Object> hashOps = stringRedisTemplate.opsForHash();
            if (hashOps == null) {
                log.debug("Redis HashOperations가 null이므로 점검 상태 기본값 유지");
                return;
            }

            Map<Object, Object> entries = hashOps.entries(REDIS_KEY);
            if (entries == null || entries.isEmpty()) {
                this.currentState = new MaintenanceState(false, DEFAULT_MESSAGE, "");
                return;
            }

            boolean enabled = "true".equalsIgnoreCase(stringify(entries.get("enabled")).trim());
            String message = normalizeMessage(stringify(entries.get("message")));
            String expectedEnd = normalizeExpectedEnd(stringify(entries.get("expectedEnd")));

            this.currentState = new MaintenanceState(enabled, message, expectedEnd);
        } catch (Exception e) {
            log.warn("점검 상태 Redis 조회 실패 - 기존/기본 상태 유지 (fail-open): {}", e.toString());
        }
    }

    /**
     * ISO 로컬 일시 문자열("2026-12-27T04:00")을 표시용("2026-12-27 04:00 (KST)")으로 포맷
     */
    public static String formatExpectedEnd(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        try {
            LocalDateTime parsed = LocalDateTime.parse(trimmed);
            return parsed.format(DISPLAY_DATE_TIME_FORMATTER) + " (KST)";
        } catch (DateTimeParseException e) {
            return trimmed;
        }
    }

    private void publishRefreshEvent() {
        if (stringRedisTemplate == null) {
            return;
        }
        try {
            stringRedisTemplate.convertAndSend(
                    PubSubChannel.REFRESH.name(),
                    Event.REFRESH_MAINTENANCE.name() + ":" + instanceIdProvider.getInstanceId()
            );
        } catch (Exception e) {
            log.warn("점검 상태 Pub/Sub 전파 실패: {}", e.toString());
        }
    }

    private static String normalizeMessage(String message) {
        if (message == null || message.isBlank()) {
            return DEFAULT_MESSAGE;
        }
        return message.trim();
    }

    private static String normalizeExpectedEnd(String expectedEnd) {
        return expectedEnd == null ? "" : expectedEnd.trim();
    }

    private static String stringify(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
