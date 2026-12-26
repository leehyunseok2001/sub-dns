package top.nulldns.subdns.service.domain;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.config.finalconfig.Event;
import top.nulldns.subdns.config.finalconfig.PubSubChannel;
import top.nulldns.subdns.config.finalconfig.UserStatus;
import top.nulldns.subdns.entity.Admin;
import top.nulldns.subdns.repository.AdminRepository;
import top.nulldns.subdns.service.infra.InstanceIdProvider;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

// DB Service
@Service
@RequiredArgsConstructor
@Slf4j
public class CheckAdminService {
    private final AdminRepository adminRepository;
    private volatile Set<Long> adminSet;

    private final StringRedisTemplate stringRedisTemplate;
    private final InstanceIdProvider instanceIdProvider;

    // 초기화 메서드 (기동 시 관리자 목록 로드)
    @PostConstruct
    private void init() {
        adminSet = new HashSet<>();
        refreshAdmins(false);
    }

    /**
     * 매일 자정 관리자 목록 캐시 정기 갱신
     */
    @Scheduled(cron = "0 0 0 * * ?")
    public void scheduledRefresh() {
        refreshAdmins(false);
    }

    /**
     * 메모리 캐시 기준 관리자 여부 확인 (null이면 false)
     */
    public boolean isAdmin(Long userId) {
        return userId != null && adminSet.contains(userId);
    }

    /**
     * DB에서 ACTIVE 관리자 목록을 다시 읽어 메모리 캐시 갱신 (실패 시 최대 3회 재시도)
     * @param isSendEvent true면 다른 서버에도 갱신 이벤트 전파
     */
    public void refreshAdmins(boolean isSendEvent) {
        if (isSendEvent) {
            stringRedisTemplate.convertAndSend(PubSubChannel.REFRESH.name(), Event.REFRESH_ADMINS.name() + ":" + instanceIdProvider.getInstanceId());
        }

        // ACTIVE 관리자만 다시 읽어 불변 Set으로 교체 (실패 시 2초 간격 최대 3회 재시도)
        int maxRetries = 3;
        for (int i = 0; i < maxRetries; i++) {
            try {
                List<Admin> admins = adminRepository.findAll();

                Set<Long> newAdminSet = new HashSet<>();
                for (Admin admin : admins) {
                    if (admin.getUser().getStatus() == UserStatus.ACTIVE) {
                        newAdminSet.add(admin.getUser().getId());
                    }
                }
                adminSet = Set.copyOf(newAdminSet);
                return;
            } catch (Exception e) {
                if (i == maxRetries - 1) {
                    log.error("관리자 목록 갱신 최종({}회) 실패: {}", maxRetries, e.toString());
                } else {
                    log.warn("관리자 목록 갱신 중 에러 발생 (재시도 {}/{}): {}", i + 1, maxRetries, e.toString());
                    try { Thread.sleep(2000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                }
            }
        }
    }

    /**
     * 특정 사용자의 관리자 권한 행 삭제
     * @return boolean 삭제할 관리자 레코드가 존재했으면 true
     */
    public boolean removeAdminByUserId(Long userId) {
        List<Admin> admins = adminRepository.findByUserId(userId);
        if (admins.isEmpty()) {
            return false;
        }
        adminRepository.deleteAll(admins);
        return true;
    }
}
