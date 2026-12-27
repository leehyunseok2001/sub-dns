package top.nulldns.subdns.service.infra;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisKeyCommands;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import top.nulldns.subdns.dto.AdminSystemDto;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisSessionAdminServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private RedisConnection redisConnection;

    @Mock
    private RedisKeyCommands keyCommands;

    private RedisSessionAdminService service;

    @BeforeEach
    void setUp() {
        service = new RedisSessionAdminService(stringRedisTemplate);
        lenient().when(redisConnection.keyCommands()).thenReturn(keyCommands);
        lenient().when(stringRedisTemplate.execute(any(RedisCallback.class))).thenAnswer(invocation -> {
            RedisCallback<?> callback = invocation.getArgument(0);
            return callback.doInRedis(redisConnection);
        });
    }

    @Test
    @DisplayName("countActiveSessions: spring:session:sessions:expires:* 키를 제외하고 중복 없이 활성 세션 수만 집계한다")
    void countActiveSessions_ExcludesExpiresKeys() {
        Cursor<byte[]> cursor = mockCursor(List.of(
                "spring:session:sessions:s1",
                "spring:session:sessions:expires:s1",
                "spring:session:sessions:s2",
                "spring:session:sessions:expires:s2",
                "spring:session:sessions:s2"
        ));
        when(keyCommands.scan(any(ScanOptions.class))).thenReturn(cursor);

        long count = service.countActiveSessions();

        assertThat(count).isEqualTo(2L);
        ArgumentCaptor<ScanOptions> optionsCaptor = ArgumentCaptor.forClass(ScanOptions.class);
        verify(keyCommands).scan(optionsCaptor.capture());
        assertThat(optionsCaptor.getValue().getPattern()).isEqualTo("spring:session:sessions:*");
    }

    @Test
    @DisplayName("clearSessions(excludeCurrent=true): 본인 sessions:<id>와 sessions:expires:<id>를 제외하고 UNLINK 삭제한다")
    void clearSessions_ExcludeCurrent_SkipsCurrentSessionKeys() {
        Cursor<byte[]> cursor = mockCursor(List.of(
                "spring:session:sessions:cur-id",
                "spring:session:sessions:expires:cur-id",
                "spring:session:sessions:other-1",
                "spring:session:sessions:expires:other-1",
                "spring:session:sessions:other-2"
        ));
        when(keyCommands.scan(any(ScanOptions.class))).thenReturn(cursor);
        List<String> unlinked = new ArrayList<>();
        when(keyCommands.unlink(any(byte[][].class))).thenAnswer(inv -> {
            for (Object arg : inv.getArguments()) {
                unlinked.add(new String((byte[]) arg, StandardCharsets.UTF_8));
            }
            return (long) inv.getArguments().length;
        });

        AdminSystemDto.SessionClearResult result = service.clearSessions(true, "cur-id");

        assertThat(result.isExcludedCurrent()).isTrue();
        assertThat(result.getDeletedSessions()).isEqualTo(2L);
        assertThat(result.getDeletedKeys()).isEqualTo(3L);
        assertThat(unlinked).containsExactlyInAnyOrder(
                "spring:session:sessions:other-1",
                "spring:session:sessions:expires:other-1",
                "spring:session:sessions:other-2"
        );
    }

    @Test
    @DisplayName("clearSessions(excludeCurrent=true): currentSessionId가 비어 있으면 예외를 던지고 삭제하지 않는다")
    void clearSessions_ExcludeCurrentWithoutSessionId_Throws() {
        assertThatThrownBy(() -> service.clearSessions(true, "  "))
                .isInstanceOf(IllegalArgumentException.class);
        verify(keyCommands, never()).unlink(any(byte[][].class));
    }

    @Test
    @DisplayName("clearSessions(excludeCurrent=false): spring:session:* 전체를 500건 배치로 UNLINK하고 다른 네임스페이스는 건드리지 않는다")
    void clearSessions_IncludeAll_BatchesBy500() {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            keys.add("spring:session:sessions:id-" + i);
        }
        keys.add("spring:session:expirations:1700000000000");
        keys.add("spring:session:index:principal:admin");

        Cursor<byte[]> cursor = mockCursor(keys);
        when(keyCommands.scan(any(ScanOptions.class))).thenReturn(cursor);
        when(keyCommands.unlink(any(byte[][].class))).thenAnswer(inv -> (long) inv.getArguments().length);

        AdminSystemDto.SessionClearResult result = service.clearSessions(false, null);

        assertThat(result.isExcludedCurrent()).isFalse();
        assertThat(result.getDeletedSessions()).isEqualTo(600L);
        assertThat(result.getDeletedKeys()).isEqualTo(602L);

        ArgumentCaptor<ScanOptions> optionsCaptor = ArgumentCaptor.forClass(ScanOptions.class);
        verify(keyCommands).scan(optionsCaptor.capture());
        assertThat(optionsCaptor.getValue().getPattern()).isEqualTo("spring:session:*");
        verify(keyCommands, times(2)).unlink(any(byte[][].class));
    }

    @SuppressWarnings("unchecked")
    private Cursor<byte[]> mockCursor(List<String> keys) {
        List<byte[]> rawKeys = keys.stream()
                .map(k -> k.getBytes(StandardCharsets.UTF_8))
                .toList();
        Iterator<byte[]> iterator = rawKeys.iterator();
        Cursor<byte[]> cursor = mock(Cursor.class);
        when(cursor.hasNext()).thenAnswer(inv -> iterator.hasNext());
        when(cursor.next()).thenAnswer(inv -> iterator.next());
        return cursor;
    }
}
