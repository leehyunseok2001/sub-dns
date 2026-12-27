package top.nulldns.subdns.service.facade;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.config.StorageProperties;
import top.nulldns.subdns.service.infra.InstanceIdProvider;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class ExpirationDomainDateServiceTest {

    private StorageProperties storageProperties;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private InstanceIdProvider instanceIdProvider;

    private ExpirationDomainDateService expirationDomainDateService;

    @BeforeEach
    void setUp() {
        storageProperties = new StorageProperties();
        expirationDomainDateService = new ExpirationDomainDateService(
                storageProperties,
                stringRedisTemplate,
                instanceIdProvider,
                RestClient.builder()
        );
    }

    @Test
    @DisplayName("getDomainExpiryDate: 정규화된 DomainZone 키로 만료일을 조회한다")
    void getDomainExpiryDate_ValidZone_ReturnsExpiryDate() {
        LocalDate expected = LocalDate.of(2027, 12, 31);
        ReflectionTestUtils.setField(
                expirationDomainDateService,
                "expiryDatesMap",
                Map.of(DomainZone.of("nulldns.top"), expected)
        );

        assertThat(expirationDomainDateService.getDomainExpiryDate(DomainZone.of("NullDNS.Top.")))
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("getDomainExpiryDate: 미등록 존이거나 null이면 IllegalArgumentException을 던진다")
    void getDomainExpiryDate_MissingOrNull_ThrowsIllegalArgumentException() {
        ReflectionTestUtils.setField(
                expirationDomainDateService,
                "expiryDatesMap",
                Map.of(DomainZone.of("nulldns.top"), LocalDate.of(2027, 12, 31))
        );

        assertThatThrownBy(() -> expirationDomainDateService.getDomainExpiryDate(DomainZone.of("other.top")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> expirationDomainDateService.getDomainExpiryDate(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("refreshMaxDomainDates: domains.json의 대문자·끝점 키를 정규화하고 유효하지 않은 존 키는 무시한다")
    void refreshMaxDomainDates_NormalizesKeysAndSkipsInvalidZones() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String json = "{\"  NullDNS.Top.. \":\"2027-12-31\",\"sub.nulldns.top\":\"2028-01-15\",\"bad@zone\":\"2027-01-01\"}";
        server.createContext("/domains.json", exchange -> {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            storageProperties.setStaticUrl("http://127.0.0.1:" + server.getAddress().getPort() + "///");

            expirationDomainDateService.refreshMaxDomainDates(false);

            assertThat(expirationDomainDateService.getDomainExpiryDate(DomainZone.of("nulldns.top")))
                    .isEqualTo(LocalDate.of(2027, 12, 31));
            assertThat(expirationDomainDateService.getDomainExpiryDate(DomainZone.of("sub.nulldns.top")))
                    .isEqualTo(LocalDate.of(2028, 1, 15));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("refreshMaxDomainDates: 유효한 존 키가 하나도 없으면 기존 정상 캐시를 덮어쓰지 않고 보존한다")
    void refreshMaxDomainDates_AllInvalidZones_PreservesExistingCache() throws Exception {
        LocalDate existing = LocalDate.of(2027, 12, 31);
        ReflectionTestUtils.setField(
                expirationDomainDateService,
                "expiryDatesMap",
                Map.of(DomainZone.of("nulldns.top"), existing)
        );

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String json = "{\"bad@zone\":\"2027-01-01\"}";
        server.createContext("/domains.json", exchange -> {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            storageProperties.setStaticUrl("http://127.0.0.1:" + server.getAddress().getPort());

            expirationDomainDateService.refreshMaxDomainDates(false);

            assertThat(expirationDomainDateService.getDomainExpiryDate(DomainZone.of("nulldns.top")))
                    .isEqualTo(existing);
        } finally {
            server.stop(0);
        }
    }
}
