package top.nulldns.subdns.service.infra;

import lombok.AllArgsConstructor;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import top.nulldns.subdns.common.vo.FullDomain;

import java.time.Duration;
import java.util.UUID;

@Service
@AllArgsConstructor
public class LockService {
    private final StringRedisTemplate redisTemplate;

    private static final String LOCK_KEY_PREFIX = "lock:";
    private static final String DOMAIN_LOCK_KEY_PREFIX = "pdns:";
    private static final Duration DEFAULT_TTL = Duration.ofSeconds(60);

    public static String domainLockKey(FullDomain domain) {
        return DOMAIN_LOCK_KEY_PREFIX + domain.value();
    }

    /**
     * Redis 분산 락 획득 (이미 점유 중이면 ConcurrencyFailureException 발생, 기본 TTL 60초)
     * @param key 락 키 (내부적으로 lock: 접두사 자동 부착)
     * @return String unlock 시 본인 락 검증에 사용할 토큰 값
     */
    public String lock(String key) {
        return lock(key, DEFAULT_TTL);
    }

    /**
     * Redis 분산 락 획득 (지정 TTL 적용, 이미 점유 중이면 ConcurrencyFailureException 발생)
     * @param key 락 키 (내부적으로 lock: 접두사 자동 부착)
     * @param ttl 락 유지 시간 (null 또는 0 이하면 기본 TTL 60초 적용)
     * @return String unlock 시 본인 락 검증에 사용할 토큰 값
     */
    public String lock(String key, Duration ttl) {
        Duration effectiveTtl = (ttl != null && !ttl.isNegative() && !ttl.isZero()) ? ttl : DEFAULT_TTL;
        String value = UUID.randomUUID().toString();

        Boolean locked = redisTemplate.opsForValue().setIfAbsent(LOCK_KEY_PREFIX + key, value, effectiveTtl);

        if (!Boolean.TRUE.equals(locked)) {
            throw new ConcurrencyFailureException("해당 LOCK은 이미 작업중 ...");
        }

        return value;
    }

    /**
     * Redis 분산 락 해제 (Lua 스크립트로 토큰 일치 시에만 원자적 삭제)
     * @param key   락 키 (lock: 접두사 제외)
     * @param value lock() 호출 시 발급받은 토큰 값
     */
    public void unlock(String key, String value) {
        String script = "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end";
        redisTemplate.execute(
                new DefaultRedisScript<>(script, Long.class),
                java.util.Collections.singletonList(LOCK_KEY_PREFIX + key),
                value
        );
    }
}
