package top.nulldns.subdns.service.infra;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class LockServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private LockService lockService;

    @Test
    @DisplayName("lock(key, ttl): 지정한 TTL로 Redis SETNX를 호출하고 토큰을 반환한다")
    void lockWithCustomTtl_AcquiresWithGivenTtl() {
        given(redisTemplate.opsForValue()).willReturn(valueOperations);
        given(valueOperations.setIfAbsent(eq("lock:integration-test:run"), anyString(), eq(Duration.ofSeconds(180))))
                .willReturn(Boolean.TRUE);

        String token = lockService.lock("integration-test:run", Duration.ofSeconds(180));

        assertThat(token).isNotBlank();
        verify(valueOperations).setIfAbsent(eq("lock:integration-test:run"), eq(token), eq(Duration.ofSeconds(180)));
    }

    @Test
    @DisplayName("lock(key, ttl): 이미 점유 중인 키이면 ConcurrencyFailureException을 던진다")
    void lockWithCustomTtl_WhenAlreadyLocked_ThrowsConcurrencyFailure() {
        given(redisTemplate.opsForValue()).willReturn(valueOperations);
        given(valueOperations.setIfAbsent(eq("lock:integration-test:run"), anyString(), eq(Duration.ofSeconds(180))))
                .willReturn(Boolean.FALSE);

        assertThatThrownBy(() -> lockService.lock("integration-test:run", Duration.ofSeconds(180)))
                .isInstanceOf(ConcurrencyFailureException.class);
    }

    @Test
    @DisplayName("lock(key): 기본 TTL(60초)로 Redis SETNX를 호출한다")
    void lockWithDefaultTtl_Uses60Seconds() {
        given(redisTemplate.opsForValue()).willReturn(valueOperations);
        given(valueOperations.setIfAbsent(eq("lock:sample"), anyString(), eq(Duration.ofSeconds(60))))
                .willReturn(Boolean.TRUE);

        String token = lockService.lock("sample");

        assertThat(token).isNotBlank();
        verify(valueOperations).setIfAbsent(eq("lock:sample"), eq(token), eq(Duration.ofSeconds(60)));
    }

    @Test
    @DisplayName("unlock(key, token): Lua 스크립트로 lock: 접두사 키와 토큰을 전달한다")
    void unlock_ExecutesLuaScriptWithPrefixedKey() {
        lockService.unlock("integration-test:run", "tok-123");

        verify(redisTemplate).execute(
                any(DefaultRedisScript.class),
                eq(Collections.singletonList("lock:integration-test:run")),
                eq("tok-123")
        );
    }
}
