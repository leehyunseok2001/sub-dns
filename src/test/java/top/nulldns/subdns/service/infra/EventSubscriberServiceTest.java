package top.nulldns.subdns.service.infra;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import top.nulldns.subdns.config.finalconfig.Event;
import top.nulldns.subdns.service.domain.CheckAdminService;
import top.nulldns.subdns.service.facade.ExpirationDomainDateService;
import top.nulldns.subdns.service.facade.PDNSService;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EventSubscriberServiceTest {

    @Mock
    private CheckAdminService checkAdminService;

    @Mock
    private ExpirationDomainDateService expirationDomainDateService;

    @Mock
    private PDNSService pdnsService;

    @Mock
    private MaintenanceModeService maintenanceModeService;

    @Mock
    private InstanceIdProvider instanceIdProvider;

    @Test
    @DisplayName("다른 인스턴스에서 발신한 REFRESH_MAINTENANCE 수신 시 refreshMaintenance(false)를 호출한다")
    void onMessage_RefreshMaintenanceFromOtherInstance() {
        when(instanceIdProvider.getInstanceId()).thenReturn("inst-local");
        EventSubscriberService service = new EventSubscriberService(
                checkAdminService, expirationDomainDateService, pdnsService, maintenanceModeService, instanceIdProvider
        );

        service.onMessage(Event.REFRESH_MAINTENANCE.name() + ":inst-remote");

        verify(maintenanceModeService).refreshMaintenance(false);
    }

    @Test
    @DisplayName("본인 인스턴스가 발신한 REFRESH_MAINTENANCE는 중복 갱신을 막기 위해 무시한다")
    void onMessage_RefreshMaintenanceFromSelfIsIgnored() {
        when(instanceIdProvider.getInstanceId()).thenReturn("inst-local");
        EventSubscriberService service = new EventSubscriberService(
                checkAdminService, expirationDomainDateService, pdnsService, maintenanceModeService, instanceIdProvider
        );

        service.onMessage(Event.REFRESH_MAINTENANCE.name() + ":inst-local");

        verify(maintenanceModeService, never()).refreshMaintenance(false);
    }

    @Test
    @DisplayName("기존 REFRESH_ADMINS, REFRESH_ZONES, REFRESH_DOMAIN_MAX_DATES 이벤트도 정상 처리한다")
    void onMessage_ExistingEventsStillDispatched() {
        when(instanceIdProvider.getInstanceId()).thenReturn("inst-local");
        EventSubscriberService service = new EventSubscriberService(
                checkAdminService, expirationDomainDateService, pdnsService, maintenanceModeService, instanceIdProvider
        );

        service.onMessage(Event.REFRESH_ADMINS.name() + ":inst-remote");
        service.onMessage(Event.REFRESH_ZONES.name() + ":inst-remote");
        service.onMessage(Event.REFRESH_DOMAIN_MAX_DATES.name() + ":inst-remote");

        verify(checkAdminService).refreshAdmins(false);
        verify(pdnsService).refreshZones(false);
        verify(expirationDomainDateService).refreshMaxDomainDates(false);
    }
}
