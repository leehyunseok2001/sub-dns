package top.nulldns.subdns.service.domain;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import top.nulldns.subdns.common.vo.RecordType;
import top.nulldns.subdns.dto.AdminStatsOverviewDto;
import top.nulldns.subdns.dto.AdminStatsOverviewDto.DistributionItem;
import top.nulldns.subdns.dto.AdminStatsOverviewDto.KpiItem;
import top.nulldns.subdns.dto.AdminStatsOverviewDto.SeriesPoint;
import top.nulldns.subdns.entity.DailyMetric;
import top.nulldns.subdns.entity.UserDomain;
import top.nulldns.subdns.repository.DailyMetricRepository;
import top.nulldns.subdns.repository.DomainRecordRepository;
import top.nulldns.subdns.repository.UserDomainRepository;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Service
@RequiredArgsConstructor
@Slf4j
public class DailyMetricService {

    private static final DateTimeFormatter DAILY_LABEL_FORMAT = DateTimeFormatter.ofPattern("MM/dd");
    private static final DateTimeFormatter MONTHLY_LABEL_FORMAT = DateTimeFormatter.ofPattern("yyyy.MM");

    private final DailyMetricRepository dailyMetricRepository;
    private final UserDomainRepository userDomainRepository;
    private final DomainRecordRepository domainRecordRepository;
    private final ThreadLocal<Integer> suppressionDepth = ThreadLocal.withInitial(() -> 0);

    /**
     * 현재 스레드에서 발생하는 일일 운영 통계 누적을 일시 억제 (관리자 통합 테스트용, 다른 스레드 무영향)
     */
    public AutoCloseable suppressForCurrentThread() {
        suppressionDepth.set(suppressionDepth.get() + 1);
        AtomicBoolean closed = new AtomicBoolean(false);
        return () -> {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            int remaining = suppressionDepth.get() - 1;
            if (remaining <= 0) {
                suppressionDepth.remove();
            } else {
                suppressionDepth.set(remaining);
            }
        };
    }

    private boolean isCurrentThreadSuppressed() {
        Integer depth = suppressionDepth.get();
        return depth != null && depth > 0;
    }

    public void incrementVisit(LocalDate date) {
        incrementSafely(date, DailyMetric::incrementVisit, "visit");
    }

    public void incrementNewUser(LocalDate date) {
        incrementSafely(date, DailyMetric::incrementNewUser, "newUser");
    }

    public void incrementNewDomain(LocalDate date) {
        incrementSafely(date, DailyMetric::incrementNewDomain, "newDomain");
    }

    public void incrementRecordChange(LocalDate date) {
        incrementSafely(date, DailyMetric::incrementRecordChange, "recordChange");
    }

    public void incrementDeletedOrExpired(LocalDate date) {
        incrementSafely(date, DailyMetric::incrementDeletedOrExpired, "deletedOrExpired");
    }

    /**
     * 해당 날짜 지표 조회 (없으면 0으로 채운 빈 객체 반환)
     * @param date 조회할 날짜 (null이면 오늘)
     */
    public DailyMetric getMetricOrEmpty(LocalDate date) {
        LocalDate targetDate = (date != null) ? date : LocalDate.now();
        return dailyMetricRepository.findById(targetDate)
                .orElseGet(() -> DailyMetric.empty(targetDate));
    }

    /**
     * 일일·주간·월간·연간 통계 및 존·레코드 분포 조합 반환
     * @param period daily, weekly, monthly, yearly 중 하나 (기본 daily)
     */
    public AdminStatsOverviewDto buildOverview(String period) {
        return buildOverview(period, LocalDate.now());
    }

    /**
     * 기준일 지정 일일·주간·월간·연간 통계 및 존·레코드 분포 조합 반환
     * @param period daily, weekly, monthly, yearly 중 하나 (기본 daily)
     * @param today  집계 기준일 (null이면 오늘)
     */
    public AdminStatsOverviewDto buildOverview(String period, LocalDate today) {
        LocalDate baseDate = (today != null) ? today : LocalDate.now();
        String normalizedPeriod = normalizePeriod(period);

        List<DistributionItem> zoneDistribution = buildZoneDistribution();
        List<DistributionItem> recordTypeDistribution = buildRecordTypeDistribution();

        return switch (normalizedPeriod) {
            case "weekly" -> buildWeeklyOverview(baseDate, zoneDistribution, recordTypeDistribution);
            case "monthly" -> buildMonthlyOverview(baseDate, zoneDistribution, recordTypeDistribution);
            case "yearly" -> buildYearlyOverview(baseDate, zoneDistribution, recordTypeDistribution);
            default -> buildDailyOverview(baseDate, zoneDistribution, recordTypeDistribution);
        };
    }

    // 동시 INSERT 경합 시 1회 재시도 후 실패해도 본 로직 안 막게 처리
    private void incrementSafely(LocalDate date, Consumer<DailyMetric> mutator, String metricName) {
        if (isCurrentThreadSuppressed()) {
            return;
        }
        LocalDate targetDate = (date != null) ? date : LocalDate.now();
        try {
            try {
                applyAndSave(targetDate, mutator);
            } catch (DataIntegrityViolationException raceException) {
                log.debug("일일 지표 동시 INSERT 경합 감지, 재시도 수행 (date={}, metric={})", targetDate, metricName);
                applyAndSave(targetDate, mutator);
            }
        } catch (Exception e) {
            log.warn("일일 지표 누적 실패 - fail-open 처리 (date={}, metric={}): {}",
                    targetDate, metricName, e.getMessage());
        }
    }

    // 날짜 행 조회(없으면 빈 객체) 후 지표 증가 및 즉시 flush
    private void applyAndSave(LocalDate targetDate, Consumer<DailyMetric> mutator) {
        DailyMetric metric = dailyMetricRepository.findById(targetDate)
                .orElseGet(() -> DailyMetric.empty(targetDate));
        mutator.accept(metric);
        dailyMetricRepository.saveAndFlush(metric);
    }

    // 기간 문자열 정규화 (지원 외 값은 daily로 폴백)
    private String normalizePeriod(String period) {
        if (period == null || period.isBlank()) {
            return "daily";
        }
        String lower = period.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "daily", "weekly", "monthly", "yearly" -> lower;
            default -> "daily";
        };
    }

    // 최근 7일 기준 일일 추이 및 전일 대비 KPI 생성
    private AdminStatsOverviewDto buildDailyOverview(
            LocalDate today,
            List<DistributionItem> zoneDistribution,
            List<DistributionItem> recordTypeDistribution
    ) {
        // 최근 7일치 일별 지표 조회 후 날짜별 시계열 구성
        LocalDate start = today.minusDays(6);
        Map<LocalDate, DailyMetric> metricMap = loadMetricsMap(start, today);

        List<SeriesPoint> series = new ArrayList<>(7);
        for (int i = 0; i < 7; i++) {
            LocalDate d = start.plusDays(i);
            DailyMetric m = metricMap.getOrDefault(d, DailyMetric.empty(d));
            series.add(new SeriesPoint(d.format(DAILY_LABEL_FORMAT), m.getVisitCount(), m.getNewDomainCount()));
        }

        // 오늘·전일 집계 비교로 KPI 생성
        Aggregate curr = Aggregate.from(metricMap.getOrDefault(today, DailyMetric.empty(today)));
        Aggregate prev = Aggregate.from(metricMap.getOrDefault(today.minusDays(1), DailyMetric.empty(today.minusDays(1))));
        List<KpiItem> kpis = buildKpis("일일", "전일 대비", curr, prev);

        return new AdminStatsOverviewDto(
                "daily",
                "일일 접속자 및 도메인 등록 추이 (최근 7일)",
                kpis,
                series,
                zoneDistribution,
                recordTypeDistribution
        );
    }

    // 최근 6주 기준 주간 추이 및 전주 대비 KPI 생성
    private AdminStatsOverviewDto buildWeeklyOverview(
            LocalDate today,
            List<DistributionItem> zoneDistribution,
            List<DistributionItem> recordTypeDistribution
    ) {
        // 5주 전 월요일부터 오늘까지 일별 지표 일괄 조회
        LocalDate currentWeekStart = today.with(DayOfWeek.MONDAY);
        LocalDate firstWeekStart = currentWeekStart.minusWeeks(5);
        List<DailyMetric> metrics = dailyMetricRepository
                .findByMetricDateBetweenOrderByMetricDateAsc(firstWeekStart, today);

        // 6개 주간 버킷별 합산 및 월별 주차 라벨 생성 (마지막 주는 오늘까지)
        List<Aggregate> buckets = new ArrayList<>(6);
        List<SeriesPoint> series = new ArrayList<>(6);

        for (int i = 0; i < 6; i++) {
            LocalDate weekStart = firstWeekStart.plusWeeks(i);
            LocalDate weekEnd = (i == 5) ? today : weekStart.plusDays(6);
            Aggregate agg = sumInRange(metrics, weekStart, weekEnd);
            buckets.add(agg);

            int weekOfMonth = ((weekStart.getDayOfMonth() - 1) / 7) + 1;
            String label = weekStart.getMonthValue() + "월 " + weekOfMonth + "주";
            series.add(new SeriesPoint(label, agg.visits, agg.newDomains));
        }

        // 이번 주·전주 버킷 비교로 KPI 생성
        List<KpiItem> kpis = buildKpis("주간", "전주 대비", buckets.get(5), buckets.get(4));

        return new AdminStatsOverviewDto(
                "weekly",
                "주간 접속자 및 도메인 등록 추이 (최근 6주)",
                kpis,
                series,
                zoneDistribution,
                recordTypeDistribution
        );
    }

    // 최근 6개월 기준 월간 추이 및 전월 대비 KPI 생성
    private AdminStatsOverviewDto buildMonthlyOverview(
            LocalDate today,
            List<DistributionItem> zoneDistribution,
            List<DistributionItem> recordTypeDistribution
    ) {
        // 5개월 전 1일부터 오늘까지 일별 지표 일괄 조회
        YearMonth currentMonth = YearMonth.from(today);
        YearMonth firstMonth = currentMonth.minusMonths(5);
        List<DailyMetric> metrics = dailyMetricRepository
                .findByMetricDateBetweenOrderByMetricDateAsc(firstMonth.atDay(1), today);

        // 6개 월간 버킷별 합산 (이번 달은 오늘까지)
        List<Aggregate> buckets = new ArrayList<>(6);
        List<SeriesPoint> series = new ArrayList<>(6);

        for (int i = 0; i < 6; i++) {
            YearMonth ym = firstMonth.plusMonths(i);
            LocalDate start = ym.atDay(1);
            LocalDate end = (i == 5) ? today : ym.atEndOfMonth();
            Aggregate agg = sumInRange(metrics, start, end);
            buckets.add(agg);
            series.add(new SeriesPoint(ym.format(MONTHLY_LABEL_FORMAT), agg.visits, agg.newDomains));
        }

        // 이번 달·전월 버킷 비교로 KPI 생성
        List<KpiItem> kpis = buildKpis("월간", "전월 대비", buckets.get(5), buckets.get(4));

        return new AdminStatsOverviewDto(
                "monthly",
                "월간 접속자 및 도메인 등록 추이 (최근 6개월)",
                kpis,
                series,
                zoneDistribution,
                recordTypeDistribution
        );
    }

    // 최근 3년 기준 연간 추이 및 전년 대비 KPI 생성
    private AdminStatsOverviewDto buildYearlyOverview(
            LocalDate today,
            List<DistributionItem> zoneDistribution,
            List<DistributionItem> recordTypeDistribution
    ) {
        // 2년 전 1월 1일부터 오늘까지 일별 지표 일괄 조회
        int currentYear = today.getYear();
        int startYear = currentYear - 2;
        List<DailyMetric> metrics = dailyMetricRepository
                .findByMetricDateBetweenOrderByMetricDateAsc(LocalDate.of(startYear, 1, 1), today);

        // 3개 연도 버킷별 합산 (올해는 오늘까지)
        List<Aggregate> buckets = new ArrayList<>(3);
        List<SeriesPoint> series = new ArrayList<>(3);

        for (int y = startYear; y <= currentYear; y++) {
            LocalDate start = LocalDate.of(y, 1, 1);
            LocalDate end = (y == currentYear) ? today : LocalDate.of(y, 12, 31);
            Aggregate agg = sumInRange(metrics, start, end);
            buckets.add(agg);
            series.add(new SeriesPoint(y + "년", agg.visits, agg.newDomains));
        }

        // 올해·전년 버킷 비교로 KPI 생성
        List<KpiItem> kpis = buildKpis("연간", "전년 대비", buckets.get(2), buckets.get(1));

        return new AdminStatsOverviewDto(
                "yearly",
                "연간 접속자 및 도메인 등록 추이 (연도별)",
                kpis,
                series,
                zoneDistribution,
                recordTypeDistribution
        );
    }

    private Map<LocalDate, DailyMetric> loadMetricsMap(LocalDate start, LocalDate end) {
        List<DailyMetric> rows = dailyMetricRepository.findByMetricDateBetweenOrderByMetricDateAsc(start, end);
        Map<LocalDate, DailyMetric> map = new HashMap<>();
        if (rows != null) {
            for (DailyMetric row : rows) {
                map.put(row.getMetricDate(), row);
            }
        }
        return map;
    }

    private Aggregate sumInRange(List<DailyMetric> metrics, LocalDate start, LocalDate end) {
        long visits = 0L;
        long newUsers = 0L;
        long newDomains = 0L;
        long recordChanges = 0L;
        long deletedOrExpired = 0L;

        if (metrics != null) {
            for (DailyMetric m : metrics) {
                LocalDate d = m.getMetricDate();
                if (d != null && !d.isBefore(start) && !d.isAfter(end)) {
                    visits += m.getVisitCount();
                    newUsers += m.getNewUserCount();
                    newDomains += m.getNewDomainCount();
                    recordChanges += m.getRecordChangeCount();
                    deletedOrExpired += m.getDeletedOrExpiredCount();
                }
            }
        }
        return new Aggregate(visits, newUsers, newDomains, recordChanges, deletedOrExpired);
    }

    // 현재·직전 기간 집계 비교로 5종 KPI 카드 구성
    private List<KpiItem> buildKpis(String prefix, String compareLabel, Aggregate curr, Aggregate prev) {
        return List.of(
                new KpiItem(
                        prefix + " 접속자",
                        formatNumber(curr.visits),
                        formatPercentDelta(curr.visits, prev.visits, compareLabel),
                        curr.visits < prev.visits
                ),
                new KpiItem(
                        prefix + " 신규 가입",
                        formatNumber(curr.newUsers) + "명",
                        formatCountDelta(curr.newUsers, prev.newUsers, "명", compareLabel),
                        curr.newUsers < prev.newUsers
                ),
                new KpiItem(
                        prefix + " 도메인 등록",
                        formatNumber(curr.newDomains) + "건",
                        formatCountDelta(curr.newDomains, prev.newDomains, "건", compareLabel),
                        curr.newDomains < prev.newDomains
                ),
                new KpiItem(
                        prefix + " 레코드 변경",
                        formatNumber(curr.recordChanges) + "건",
                        formatPercentDelta(curr.recordChanges, prev.recordChanges, compareLabel),
                        curr.recordChanges < prev.recordChanges
                ),
                new KpiItem(
                        prefix + " 만료/삭제",
                        formatNumber(curr.deletedOrExpired) + "건",
                        formatCountDelta(curr.deletedOrExpired, prev.deletedOrExpired, "건", compareLabel),
                        curr.deletedOrExpired < prev.deletedOrExpired
                )
        );
    }

    // 현재 등록된 도메인 기준 존별 비율 집계
    private List<DistributionItem> buildZoneDistribution() {
        List<UserDomain> domains = userDomainRepository.findAll();
        Map<String, Long> counts = new HashMap<>();
        if (domains != null) {
            for (UserDomain domain : domains) {
                if (domain != null && domain.getZone() != null && !domain.getZone().isBlank()) {
                    counts.merge(domain.getZone(), 1L, Long::sum);
                }
            }
        }
        return toDistributionItems(counts);
    }

    // 현재 등록된 레코드 기준 타입별 비율 집계
    private List<DistributionItem> buildRecordTypeDistribution() {
        List<Object[]> rows = domainRecordRepository.countByRecordType();
        Map<String, Long> counts = new HashMap<>();
        if (rows != null) {
            for (Object[] row : rows) {
                if (row == null || row.length < 2 || row[0] == null || row[1] == null) {
                    continue;
                }
                String typeName = (row[0] instanceof RecordType rt) ? rt.value() : String.valueOf(row[0]);
                long count = ((Number) row[1]).longValue();
                counts.merge(typeName, count, Long::sum);
            }
        }
        return toDistributionItems(counts);
    }

    // 건수 내림차순·이름 오름차순 정렬 후 반올림 비율(%) 계산
    private List<DistributionItem> toDistributionItems(Map<String, Long> counts) {
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        return counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(entry -> {
                    int percent = (total > 0L) ? (int) Math.round((entry.getValue() * 100.0) / total) : 0;
                    return new DistributionItem(entry.getKey(), entry.getValue(), percent);
                })
                .toList();
    }

    private String formatNumber(long value) {
        return String.format(Locale.US, "%,d", value);
    }

    // 증감률 문자열 생성 (이전 값이 0이면 건수 증감으로 대체)
    private String formatPercentDelta(long curr, long prev, String compareLabel) {
        if (prev == 0L) {
            if (curr == 0L) {
                return "0.0% " + compareLabel;
            }
            return "+" + formatNumber(curr) + " " + compareLabel;
        }
        double pct = ((curr - prev) * 100.0) / prev;
        return String.format(Locale.US, "%+.1f%% %s", pct, compareLabel);
    }

    private String formatCountDelta(long curr, long prev, String unit, String compareLabel) {
        long diff = curr - prev;
        if (diff == 0L) {
            return "0" + unit + " " + compareLabel;
        }
        String sign = diff > 0L ? "+" : "-";
        return sign + formatNumber(Math.abs(diff)) + unit + " " + compareLabel;
    }

    private record Aggregate(
            long visits,
            long newUsers,
            long newDomains,
            long recordChanges,
            long deletedOrExpired
    ) {
        static Aggregate from(DailyMetric metric) {
            return new Aggregate(
                    metric.getVisitCount(),
                    metric.getNewUserCount(),
                    metric.getNewDomainCount(),
                    metric.getRecordChangeCount(),
                    metric.getDeletedOrExpiredCount()
            );
        }
    }
}
