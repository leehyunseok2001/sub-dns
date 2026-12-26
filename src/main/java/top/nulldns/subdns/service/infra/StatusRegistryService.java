package top.nulldns.subdns.service.infra;

import lombok.AllArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
@AllArgsConstructor
public class StatusRegistryService {
    private final StringRedisTemplate redisTemplate;

    private static final String LOCK_KEY_PREFIX = "status:";

    /**
     * Redis 공유 상태 키가 없을 때만 초기값 설정 (이미 있으면 유지)
     * @param variable 상태 키 (내부적으로 status: 접두사 부착)
     */
    public void newOrKeepStatus(String variable, String value) {
        this.redisTemplate.opsForValue().setIfAbsent(LOCK_KEY_PREFIX + variable, value);
    }

    /**
     * Redis 공유 상태 값 저장·덮어쓰기
     * @param variable 상태 키 (내부적으로 status: 접두사 부착)
     */
    public void setStatus(String variable, String value) {
        this.redisTemplate.opsForValue().set(LOCK_KEY_PREFIX + variable, value);
    }

    /**
     * Redis 공유 상태 값 조회
     * @param variable 상태 키 (내부적으로 status: 접두사 부착)
     * @return String 저장된 값 (없으면 null)
     */
    public String getStatus(String variable) {
        return this.redisTemplate.opsForValue().get(LOCK_KEY_PREFIX + variable);
    }
}
