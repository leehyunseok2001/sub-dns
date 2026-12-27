package top.nulldns.subdns.service.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import top.nulldns.subdns.common.interceptor.VisitTrackingInterceptor;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.dto.AdminStatsOverviewDto;
import top.nulldns.subdns.entity.DailyMetric;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.DailyMetricRepository;
import top.nulldns.subdns.repository.DomainRecordRepository;
import top.nulldns.subdns.repository.UserDomainRepository;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DailyMetricServiceTest {

    @Mock
    private DailyMetricRepository dailyMetricRepository;

    @Mock
    private UserDomainRepository userDomainRepository;

    @Mock
    private DomainRecordRepository domainRecordRepository;

    @InjectMocks
    private DailyMetricService dailyMetricService;

    @Test
    @DisplayName("increment 5종: 기존 행이 없으면 생성 후 각 카운터를 1씩 증가시켜 저장한다")
    void incrementMethods_WhenNoRow_CreatesAndIncrements() {
        LocalDate date = LocalDate.of(2026, 12, 24);
        given(dailyMetricRepository.findById(date)).willReturn(Optional.empty());
        given(dailyMetricRepository.saveAndFlush(any(DailyMetric.class)))
                .willAnswer(invocation -> invocation.getArgument(0));

        dailyMetricService.incrementVisit(date);
        dailyMetricService.incrementNewUser(date);
        dailyMetricService.incrementNewDomain(date);
        dailyMetricService.incrementRecordChange(date);
        dailyMetricService.incrementDeletedOrExpired(date);

        ArgumentCaptor<DailyMetric> captor = ArgumentCaptor.forClass(DailyMetric.class);
        verify(dailyMetricRepository, times(5)).saveAndFlush(captor.capture());

        List<DailyMetric> saved = captor.getAllValues();
        assertThat(saved.get(0).getVisitCount()).isEqualTo(1L);
        assertThat(saved.get(1).getNewUserCount()).isEqualTo(1L);
        assertThat(saved.get(2).getNewDomainCount()).isEqualTo(1L);
        assertThat(saved.get(3).getRecordChangeCount()).isEqualTo(1L);
        assertThat(saved.get(4).getDeletedOrExpiredCount()).isEqualTo(1L);
    }

    @Test
    @DisplayName("increment: 중복 INSERT 경합(DataIntegrityViolationException) 발생 시 재조회 후 재시도한다")
    void increment_WhenDuplicateInsertRace_RetriesOnceAndSucceeds() {
        LocalDate date = LocalDate.of(2026, 12, 24);
        DailyMetric concurrentRow = DailyMetric.builder()
                .metricDate(date)
                .visitCount(1L)
                .build();

        given(dailyMetricRepository.findById(date))
                .willReturn(Optional.empty())
                .willReturn(Optional.of(concurrentRow));
        given(dailyMetricRepository.saveAndFlush(any(DailyMetric.class)))
                .willThrow(new DataIntegrityViolationException("duplicate key"))
                .willAnswer(invocation -> invocation.getArgument(0));

        assertThatCode(() -> dailyMetricService.incrementVisit(date))
                .doesNotThrowAnyException();

        assertThat(concurrentRow.getVisitCount()).isEqualTo(2L);
        verify(dailyMetricRepository, times(2)).findById(date);
        verify(dailyMetricRepository, times(2)).saveAndFlush(any(DailyMetric.class));
    }

    @Test
    @DisplayName("increment: DB 장애가 지속되어도 본 흐름을 깨뜨리지 않고 fail-open 처리한다")
    void increment_WhenPersistentFailure_FailsOpenWithoutException() {
        LocalDate date = LocalDate.of(2026, 12, 24);
        given(dailyMetricRepository.findById(date)).willThrow(new RuntimeException("DB unavailable"));

        assertThatCode(() -> dailyMetricService.incrementNewDomain(date))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("suppressForCurrentThread: 억제 블록 내부에서는 모든 일일 지표 누적을 생략하고 종료 후 복구한다")
    void suppressForCurrentThread_SkipsAllIncrementsAndRestoresOnClose() throws Exception {
        LocalDate date = LocalDate.of(2026, 12, 24);

        try (AutoCloseable ignored = dailyMetricService.suppressForCurrentThread()) {
            dailyMetricService.incrementVisit(date);
            dailyMetricService.incrementNewUser(date);
            dailyMetricService.incrementNewDomain(date);
            dailyMetricService.incrementRecordChange(date);
            dailyMetricService.incrementDeletedOrExpired(date);
        }

        verify(dailyMetricRepository, never()).saveAndFlush(any(DailyMetric.class));

        given(dailyMetricRepository.findById(date)).willReturn(Optional.empty());
        given(dailyMetricRepository.saveAndFlush(any(DailyMetric.class)))
                .willAnswer(invocation -> invocation.getArgument(0));

        dailyMetricService.incrementNewDomain(date);
        verify(dailyMetricRepository, times(1)).saveAndFlush(any(DailyMetric.class));
    }

    @Test
    @DisplayName("suppressForCurrentThread: 중첩 호출 및 예외 발생 시에도 깊이 카운터가 정확히 복구된다")
    void suppressForCurrentThread_NestedAndExceptionSafe() {
        LocalDate date = LocalDate.of(2026, 12, 24);

        try (AutoCloseable outer = dailyMetricService.suppressForCurrentThread()) {
            try (AutoCloseable inner = dailyMetricService.suppressForCurrentThread()) {
                dailyMetricService.incrementNewUser(date);
                throw new IllegalStateException("boom");
            } catch (IllegalStateException ignored) {
                // 내부 블록 종료 후에도 외부 블록이 유지되므로 여전히 억제 상태여야 함
                dailyMetricService.incrementNewDomain(date);
            }
        } catch (Exception ignored) {
            // no-op
        }

        verify(dailyMetricRepository, never()).saveAndFlush(any(DailyMetric.class));

        given(dailyMetricRepository.findById(date)).willReturn(Optional.empty());
        given(dailyMetricRepository.saveAndFlush(any(DailyMetric.class)))
                .willAnswer(invocation -> invocation.getArgument(0));
        dailyMetricService.incrementRecordChange(date);
        verify(dailyMetricRepository, times(1)).saveAndFlush(any(DailyMetric.class));
    }

    @Test
    @DisplayName("suppressForCurrentThread: 현재 스레드만 억제하고 다른 스레드의 지표 누적은 정상 동작한다")
    void suppressForCurrentThread_DoesNotAffectOtherThreads() throws Exception {
        LocalDate date = LocalDate.of(2026, 12, 24);
        given(dailyMetricRepository.findById(date)).willReturn(Optional.empty());
        given(dailyMetricRepository.saveAndFlush(any(DailyMetric.class)))
                .willAnswer(invocation -> invocation.getArgument(0));

        try (AutoCloseable ignored = dailyMetricService.suppressForCurrentThread()) {
            dailyMetricService.incrementNewDomain(date);

            Thread otherThread = new Thread(() -> dailyMetricService.incrementNewDomain(date));
            otherThread.start();
            otherThread.join(3000L);
        }

        verify(dailyMetricRepository, times(1)).saveAndFlush(any(DailyMetric.class));
    }

    @Test
    @DisplayName("buildOverview(daily): 최근 7일 시계열, 전일 대비 KPI 5종(UV 미포함), 존/레코드 분포를 반환한다")
    void buildOverview_Daily_ReturnsSevenDaySeriesKpisAndDistributions() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        LocalDate yesterday = today.minusDays(1);

        DailyMetric prevMetric = DailyMetric.builder()
                .metricDate(yesterday)
                .visitCount(100)
                .newUserCount(5)
                .newDomainCount(10)
                .recordChangeCount(40)
                .deletedOrExpiredCount(3)
                .build();
        DailyMetric todayMetric = DailyMetric.builder()
                .metricDate(today)
                .visitCount(120)
                .newUserCount(7)
                .newDomainCount(15)
                .recordChangeCount(50)
                .deletedOrExpiredCount(2)
                .build();

        given(dailyMetricRepository.findByMetricDateBetweenOrderByMetricDateAsc(today.minusDays(6), today))
                .willReturn(List.of(prevMetric, todayMetric));

        given(userDomainRepository.findAll()).willReturn(List.of(
                UserDomain.builder().id(1L).label("a").zone("nulldns.top").build(),
                UserDomain.builder().id(2L).label("b").zone("nulldns.top").build(),
                UserDomain.builder().id(3L).label("c").zone("sub.top").build()
        ));
        given(domainRecordRepository.countByRecordType()).willReturn(List.of(
                new Object[]{RecordType.A, 3L},
                new Object[]{RecordType.TXT, 1L}
        ));

        AdminStatsOverviewDto dto = dailyMetricService.buildOverview("daily", today);

        assertThat(dto.period()).isEqualTo("daily");
        assertThat(dto.title()).contains("일일").contains("최근 7일");
        assertThat(dto.series()).hasSize(7);
        assertThat(dto.series().get(0).label()).isEqualTo("12/18");
        assertThat(dto.series().get(6).label()).isEqualTo("12/24");
        assertThat(dto.series().get(6).visits()).isEqualTo(120L);
        assertThat(dto.series().get(6).domains()).isEqualTo(15L);

        assertThat(dto.kpis()).hasSize(5);
        assertThat(dto.kpis()).noneSatisfy(k -> assertThat(k.label()).contains("UV"));
        assertThat(dto.kpis().get(0).label()).isEqualTo("일일 접속자");
        assertThat(dto.kpis().get(0).value()).isEqualTo("120");
        assertThat(dto.kpis().get(0).delta()).contains("+20.0%").contains("전일 대비");
        assertThat(dto.kpis().get(0).down()).isFalse();

        assertThat(dto.kpis().get(1).label()).isEqualTo("일일 신규 가입");
        assertThat(dto.kpis().get(1).value()).isEqualTo("7명");
        assertThat(dto.kpis().get(1).delta()).contains("+2명");

        assertThat(dto.kpis().get(4).label()).isEqualTo("일일 만료/삭제");
        assertThat(dto.kpis().get(4).value()).isEqualTo("2건");
        assertThat(dto.kpis().get(4).delta()).contains("-1건");
        assertThat(dto.kpis().get(4).down()).isTrue();

        assertThat(dto.zoneDistribution()).hasSize(2);
        assertThat(dto.zoneDistribution().get(0).name()).isEqualTo("nulldns.top");
        assertThat(dto.zoneDistribution().get(0).count()).isEqualTo(2L);
        assertThat(dto.zoneDistribution().get(0).percent()).isEqualTo(67);

        assertThat(dto.recordTypeDistribution()).hasSize(2);
        assertThat(dto.recordTypeDistribution().get(0).name()).isEqualTo("A");
        assertThat(dto.recordTypeDistribution().get(0).count()).isEqualTo(3L);
        assertThat(dto.recordTypeDistribution().get(0).percent()).isEqualTo(75);
    }

    @Test
    @DisplayName("buildOverview(weekly/monthly/yearly): 각 기간에 맞는 버킷 수와 KPI 라벨을 반환한다")
    void buildOverview_WeeklyMonthlyYearly_ReturnsExpectedBucketsAndLabels() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        given(dailyMetricRepository.findByMetricDateBetweenOrderByMetricDateAsc(any(), any()))
                .willReturn(List.of(
                        DailyMetric.builder().metricDate(today).visitCount(50).newDomainCount(4).build()
                ));
        given(userDomainRepository.findAll()).willReturn(List.of());
        given(domainRecordRepository.countByRecordType()).willReturn(List.of());

        AdminStatsOverviewDto weekly = dailyMetricService.buildOverview("weekly", today);
        assertThat(weekly.period()).isEqualTo("weekly");
        assertThat(weekly.series()).hasSize(6);
        assertThat(weekly.kpis().get(0).label()).isEqualTo("주간 접속자");
        assertThat(weekly.kpis()).noneSatisfy(k -> assertThat(k.label()).contains("UV"));

        AdminStatsOverviewDto monthly = dailyMetricService.buildOverview("monthly", today);
        assertThat(monthly.period()).isEqualTo("monthly");
        assertThat(monthly.series()).hasSize(6);
        assertThat(monthly.series().get(5).label()).isEqualTo("2026.12");
        assertThat(monthly.kpis().get(0).label()).isEqualTo("월간 접속자");
        assertThat(monthly.kpis()).noneSatisfy(k -> assertThat(k.label()).contains("UV"));

        AdminStatsOverviewDto yearly = dailyMetricService.buildOverview("yearly", today);
        assertThat(yearly.period()).isEqualTo("yearly");
        assertThat(yearly.series()).hasSize(3);
        assertThat(yearly.series().get(2).label()).isEqualTo("2026년");
        assertThat(yearly.kpis().get(0).label()).isEqualTo("연간 접속자");
        assertThat(yearly.kpis()).noneSatisfy(k -> assertThat(k.label()).contains("UV"));
    }

    @Test
    @DisplayName("buildOverview: 알 수 없거나 null period는 daily로 폴백한다")
    void buildOverview_UnknownPeriod_FallsBackToDaily() {
        given(dailyMetricRepository.findByMetricDateBetweenOrderByMetricDateAsc(any(), any()))
                .willReturn(List.of());
        given(userDomainRepository.findAll()).willReturn(List.of());
        given(domainRecordRepository.countByRecordType()).willReturn(List.of());

        AdminStatsOverviewDto result = dailyMetricService.buildOverview("invalid-period");

        assertThat(result.period()).isEqualTo("daily");
        assertThat(result.series()).hasSize(7);
    }

    @Nested
    @DisplayName("VisitTrackingInterceptor 단위 테스트")
    class VisitTrackingInterceptorTest {

        @Test
        @DisplayName("일반 뷰 GET 요청: Redis SETNX 최초 방문 시에만 incrementVisit 호출")
        void preHandle_NormalViewGet_DeduplicatesWithRedisSetNx() {
            StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
            @SuppressWarnings("unchecked")
            ValueOperations<String, String> valueOps = mock(ValueOperations.class);
            DailyMetricService metricService = mock(DailyMetricService.class);
            VisitTrackingInterceptor interceptor = new VisitTrackingInterceptor(redisTemplate, metricService);

            given(redisTemplate.opsForValue()).willReturn(valueOps);
            given(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class)))
                    .willReturn(Boolean.TRUE)
                    .willReturn(Boolean.FALSE);

            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/domains");
            MockHttpSession session = new MockHttpSession();
            req.setSession(session);
            MockHttpServletResponse res = new MockHttpServletResponse();

            boolean first = interceptor.preHandle(req, res, new Object());
            boolean second = interceptor.preHandle(req, res, new Object());

            assertThat(first).isTrue();
            assertThat(second).isTrue();
            verify(metricService, times(1)).incrementVisit(any(LocalDate.class));
        }

        @Test
        @DisplayName("제외 경로(/admin, /api, 정적 리소스) 및 non-GET 요청은 집계하지 않는다")
        void preHandle_ExcludedPathsAndNonGet_SkipsTracking() {
            StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
            DailyMetricService metricService = mock(DailyMetricService.class);
            VisitTrackingInterceptor interceptor = new VisitTrackingInterceptor(redisTemplate, metricService);

            List<MockHttpServletRequest> ignored = List.of(
                    new MockHttpServletRequest("GET", "/admin"),
                    new MockHttpServletRequest("GET", "/admin/stats"),
                    new MockHttpServletRequest("GET", "/api/my-domains"),
                    new MockHttpServletRequest("GET", "/ObS/js/admin.js"),
                    new MockHttpServletRequest("GET", "/css/main.css"),
                    new MockHttpServletRequest("POST", "/domains")
            );

            for (MockHttpServletRequest req : ignored) {
                assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), new Object())).isTrue();
            }

            verify(redisTemplate, never()).opsForValue();
            verify(metricService, never()).incrementVisit(any());
        }

        @Test
        @DisplayName("Redis Mock null 또는 예외 발생 시에도 fail-open으로 요청을 통과시킨다")
        void preHandle_RedisNullOrException_FailsOpen() {
            StringRedisTemplate nullOpsRedis = mock(StringRedisTemplate.class);
            DailyMetricService metricService = mock(DailyMetricService.class);
            VisitTrackingInterceptor interceptor1 = new VisitTrackingInterceptor(nullOpsRedis, metricService);

            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/");
            req.addHeader("X-Forwarded-For", "203.0.113.10, 10.0.0.1");

            assertThat(interceptor1.preHandle(req, new MockHttpServletResponse(), new Object())).isTrue();
            verify(metricService, never()).incrementVisit(any());

            StringRedisTemplate throwingRedis = mock(StringRedisTemplate.class);
            given(throwingRedis.opsForValue()).willThrow(new RuntimeException("Redis down"));
            VisitTrackingInterceptor interceptor2 = new VisitTrackingInterceptor(throwingRedis, metricService);

            assertThat(interceptor2.preHandle(req, new MockHttpServletResponse(), new Object())).isTrue();
            verify(metricService, never()).incrementVisit(any());
        }
    }
}
