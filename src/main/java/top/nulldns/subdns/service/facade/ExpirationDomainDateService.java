package top.nulldns.subdns.service.facade;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.config.StorageProperties;
import top.nulldns.subdns.config.finalconfig.Event;
import top.nulldns.subdns.config.finalconfig.PubSubChannel;
import top.nulldns.subdns.service.infra.InstanceIdProvider;

import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@Service
public class ExpirationDomainDateService {
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    private final StorageProperties storageProperties;
    private final StringRedisTemplate stringRedisTemplate;
    private final InstanceIdProvider instanceIdProvider;
    private final RestClient restClient;

    private volatile Map<DomainZone, LocalDate> expiryDatesMap = Map.of();

    public ExpirationDomainDateService(
            StorageProperties storageProperties,
            StringRedisTemplate stringRedisTemplate,
            InstanceIdProvider instanceIdProvider,
            RestClient.Builder restClientBuilder
    ) {
        this.storageProperties = storageProperties;
        this.stringRedisTemplate = stringRedisTemplate;
        this.instanceIdProvider = instanceIdProvider;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(HTTP_TIMEOUT);
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        this.restClient = restClientBuilder.requestFactory(requestFactory).build();
    }

    @PostConstruct
    private void init() {
        refreshMaxDomainDates(false);
    }

    @Scheduled(cron = "0 0 0 * * ?")
    private void scheduledRefresh() {
        refreshMaxDomainDates(false);
    }

    public LocalDate getDomainExpiryDate(DomainZone zone) {
        LocalDate expiryDate = (zone == null) ? null : this.expiryDatesMap.get(zone);
        if (expiryDate == null) {
            throw new IllegalArgumentException("Invalid domain: " + zone);
        }
        return expiryDate;
    }

    public void refreshMaxDomainDates(boolean isSendEvent) {
        if (isSendEvent) {
            stringRedisTemplate.convertAndSend(PubSubChannel.REFRESH.name(), Event.REFRESH_DOMAIN_MAX_DATES.name() + ":" + instanceIdProvider.getInstanceId());
        }

        int maxRetries = 3;
        for (int i = 0; i < maxRetries; i++) {
            try {
                this.expiryDatesMap = getRefreshExpiryDatesMap();
                return;
            } catch (Exception e) {
                if (i == maxRetries - 1) {
                    log.error("도메인 최대 만료일 갱신 최종({}회) 실패: {}", maxRetries, e.toString());
                } else {
                    log.warn("도메인 최대 만료일 갱신 중 에러 발생 (재시도 {}/{}): {}", i + 1, maxRetries, e.toString());
                    try { Thread.sleep(2000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                }
            }
        }
    }

    private Map<DomainZone, LocalDate> getRefreshExpiryDatesMap() {
        String baseUrl = storageProperties.getStaticUrl();
        if (baseUrl.isEmpty()) {
            throw new IllegalStateException("storage.static-url 설정이 비어있습니다.");
        }
        String url = baseUrl + "domains.json";
        Map<String, String> response = restClient.get()
                .uri(url)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});

        if (response == null || response.isEmpty()) {
            throw new RuntimeException("갱신하고자 받은 domains.json 내용이 비어있습니다");
        }

        Map<DomainZone, LocalDate> newMap = new HashMap<>();
        for (Map.Entry<String, String> entry : response.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            try {
                newMap.put(DomainZone.of(entry.getKey()), LocalDate.parse(entry.getValue()));
            } catch (IllegalArgumentException e) {
                log.warn("유효하지 않은 domains.json Zone 키 무시: {}", entry.getKey());
            }
        }
        if (newMap.isEmpty()) {
            throw new RuntimeException("갱신하고자 받은 domains.json 내용이 비어있습니다");
        }
        return Map.copyOf(newMap);
    }
}
