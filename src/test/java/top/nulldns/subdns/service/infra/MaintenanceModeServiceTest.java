package top.nulldns.subdns.service.infra;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import top.nulldns.subdns.config.finalconfig.Event;
import top.nulldns.subdns.config.finalconfig.PubSubChannel;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MaintenanceModeServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private HashOperations<String, Object, Object> hashOperations;

    @Mock
    private InstanceIdProvider instanceIdProvider;

    @Test
    @DisplayName("초기화 시 Redis HASH에서 점검 상태를 로드한다")
    void refreshMaintenance_LoadsStateFromRedisHash() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        Map<Object, Object> entries = new HashMap<>();
        entries.put("enabled", "true");
        entries.put("message", "긴급 DB 점검 중입니다.");
        entries.put("expectedEnd", "2026-12-27T04:00");
        when(hashOperations.entries(MaintenanceModeService.REDIS_KEY)).thenReturn(entries);

        MaintenanceModeService service = new MaintenanceModeService(stringRedisTemplate, instanceIdProvider);
        service.refreshMaintenance(false);

        assertThat(service.isMaintenanceEnabled()).isTrue();
        assertThat(service.getState().message()).isEqualTo("긴급 DB 점검 중입니다.");
        assertThat(service.getState().expectedEnd()).isEqualTo("2026-12-27T04:00");
    }

    @Test
    @DisplayName("opsForHash가 null이거나 Redis 예외 발생 시 fail-open(enabled=false)으로 안전하게 동작한다")
    void refreshMaintenance_FailOpenWhenRedisNullOrThrows() {
        when(stringRedisTemplate.opsForHash()).thenReturn(null);

        MaintenanceModeService service = new MaintenanceModeService(stringRedisTemplate, instanceIdProvider);
        service.refreshMaintenance(false);

        assertThat(service.isMaintenanceEnabled()).isFalse();
        assertThat(service.getState().message()).isEqualTo(MaintenanceModeService.DEFAULT_MESSAGE);
        assertThat(service.getState().expectedEnd()).isEmpty();

        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        when(hashOperations.entries(MaintenanceModeService.REDIS_KEY)).thenThrow(new RuntimeException("Redis down"));

        service.refreshMaintenance(false);
        assertThat(service.isMaintenanceEnabled()).isFalse();
    }

    @Test
    @DisplayName("Redis HASH가 비어 있으면 점검 OFF 및 기본 메시지로 초기화한다")
    void refreshMaintenance_EmptyHashResetsToDefault() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        when(hashOperations.entries(MaintenanceModeService.REDIS_KEY)).thenReturn(Collections.emptyMap());

        MaintenanceModeService service = new MaintenanceModeService(stringRedisTemplate, instanceIdProvider);
        service.refreshMaintenance(false);

        assertThat(service.isMaintenanceEnabled()).isFalse();
        assertThat(service.getState().message()).isEqualTo(MaintenanceModeService.DEFAULT_MESSAGE);
        assertThat(service.getState().expectedEnd()).isEmpty();
    }

    @Test
    @DisplayName("updateMaintenance는 Redis HASH 저장, 로컬 캐시 갱신, Pub/Sub 발행을 수행한다")
    @SuppressWarnings("unchecked")
    void updateMaintenance_SavesToRedisUpdatesLocalCacheAndPublishesEvent() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        when(instanceIdProvider.getInstanceId()).thenReturn("inst-1");

        MaintenanceModeService service = new MaintenanceModeService(stringRedisTemplate, instanceIdProvider);
        MaintenanceModeService.MaintenanceState state = service.updateMaintenance(true, "  점검 중  ", "2026-12-27T04:00");

        assertThat(state.enabled()).isTrue();
        assertThat(state.message()).isEqualTo("점검 중");
        assertThat(state.expectedEnd()).isEqualTo("2026-12-27T04:00");
        assertThat(service.isMaintenanceEnabled()).isTrue();

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations).putAll(eq(MaintenanceModeService.REDIS_KEY), captor.capture());
        assertThat(captor.getValue())
                .containsEntry("enabled", "true")
                .containsEntry("message", "점검 중")
                .containsEntry("expectedEnd", "2026-12-27T04:00");

        verify(stringRedisTemplate).convertAndSend(
                PubSubChannel.REFRESH.name(),
                Event.REFRESH_MAINTENANCE.name() + ":inst-1"
        );
    }

    @Test
    @DisplayName("updateMaintenance 중 Redis 저장 실패 시 예외를 전파하고 로컬 캐시를 오염시키지 않는다")
    void updateMaintenance_RedisFailureDoesNotPolluteLocalCache() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        doThrow(new RuntimeException("Redis write failed"))
                .when(hashOperations).putAll(eq(MaintenanceModeService.REDIS_KEY), anyMap());

        MaintenanceModeService service = new MaintenanceModeService(stringRedisTemplate, instanceIdProvider);

        assertThatThrownBy(() -> service.updateMaintenance(true, "점검", "2026-12-27T04:00"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Redis write failed");

        assertThat(service.isMaintenanceEnabled()).isFalse();
        verify(stringRedisTemplate, never()).convertAndSend(eq(PubSubChannel.REFRESH.name()), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    @DisplayName("refreshMaintenance(true)는 Pub/Sub 전파와 함께 Redis에서 상태를 다시 로드한다")
    void refreshMaintenance_WithSendEventPublishesPubSub() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        when(instanceIdProvider.getInstanceId()).thenReturn("inst-2");
        when(hashOperations.entries(MaintenanceModeService.REDIS_KEY)).thenReturn(Map.of("enabled", "true"));

        MaintenanceModeService service = new MaintenanceModeService(stringRedisTemplate, instanceIdProvider);
        service.refreshMaintenance(true);

        verify(stringRedisTemplate).convertAndSend(
                PubSubChannel.REFRESH.name(),
                Event.REFRESH_MAINTENANCE.name() + ":inst-2"
        );
        assertThat(service.isMaintenanceEnabled()).isTrue();
    }

    @Test
    @DisplayName("formatExpectedEnd는 ISO 일시를 KST 포맷으로 변환하고 빈 값은 빈 문자열을 반환한다")
    void formatExpectedEnd_FormatsIsoAndHandlesBlank() {
        assertThat(MaintenanceModeService.formatExpectedEnd("2026-12-27T04:00"))
                .isEqualTo("2026-12-27 04:00 (KST)");
        assertThat(MaintenanceModeService.formatExpectedEnd("2026-12-27T04:30:00"))
                .isEqualTo("2026-12-27 04:30 (KST)");
        assertThat(MaintenanceModeService.formatExpectedEnd("   ")).isEmpty();
        assertThat(MaintenanceModeService.formatExpectedEnd(null)).isEmpty();
        assertThat(MaintenanceModeService.formatExpectedEnd("오늘 오전 4시")).isEqualTo("오늘 오전 4시");
    }
}
