package top.nulldns.subdns.service.infra;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.facade.ExpirationDomainDateService;
import top.nulldns.subdns.service.facade.PDNSService;
import top.nulldns.subdns.config.finalconfig.Event;

@Service
@RequiredArgsConstructor
@Slf4j
public class EventSubscriberService {
    private final CheckAdminService checkAdminService;
    private final ExpirationDomainDateService expirationDomainDateService;
    private final PDNSService pdnsService;
    private final MaintenanceModeService maintenanceModeService;
    private final InstanceIdProvider instanceIdProvider;

    /**
     * Redis Pub/Sub 갱신 이벤트 수신 처리 (본인 인스턴스 발신 이벤트는 무시)
     * @param message "이벤트명:발신인스턴스ID" 형식 메시지
     */
    public void onMessage(String message) {
        String[] parts = message.split(":", 2);
        String eventType = parts[0];
        
        // 본인이 보낸 이벤트면 중복 갱신 방지하려고 스킵
        if (parts.length == 2) {
            String senderId = parts[1];
            if (instanceIdProvider.getInstanceId().equals(senderId)) {
                return;
            }
        }

        // 이벤트 타입별 로컬 캐시 재동기화 (재전파 안함)
        if (eventType.equals(Event.REFRESH_ADMINS.name())) {
            checkAdminService.refreshAdmins(false);
        } else if (eventType.equals(Event.REFRESH_ZONES.name())) {
            pdnsService.refreshZones(false);
        } else if (eventType.equals(Event.REFRESH_DOMAIN_MAX_DATES.name())) {
            expirationDomainDateService.refreshMaxDomainDates(false);
        } else if (eventType.equals(Event.REFRESH_MAINTENANCE.name())) {
            maintenanceModeService.refreshMaintenance(false);
        } else {
            log.error("알 수 없는 이벤트 발생: {}", message);
        }
    }
}
