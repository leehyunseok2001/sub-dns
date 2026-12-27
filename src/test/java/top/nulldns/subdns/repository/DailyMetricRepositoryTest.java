package top.nulldns.subdns.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import top.nulldns.subdns.config.JpaConfig;
import top.nulldns.subdns.entity.DailyMetric;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(JpaConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:testdb_dailymetric;DB_CLOSE_DELAY=-1;MODE=MariaDB",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class DailyMetricRepositoryTest {

    @Autowired
    private DailyMetricRepository dailyMetricRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    @DisplayName("DailyMetric 저장, 조회 및 카운터 증가 메서드 검증")
    void saveAndIncrementCounters_Success() {
        LocalDate date = LocalDate.of(2026, 12, 24);
        DailyMetric metric = DailyMetric.empty(date);
        metric.incrementVisit();
        metric.incrementVisit();
        metric.incrementNewUser();
        metric.incrementNewDomain();
        metric.incrementRecordChange();
        metric.incrementDeletedOrExpired();

        dailyMetricRepository.saveAndFlush(metric);
        entityManager.clear();

        Optional<DailyMetric> found = dailyMetricRepository.findById(date);
        assertThat(found).isPresent();
        assertThat(found.get().getMetricDate()).isEqualTo(date);
        assertThat(found.get().getVisitCount()).isEqualTo(2L);
        assertThat(found.get().getNewUserCount()).isEqualTo(1L);
        assertThat(found.get().getNewDomainCount()).isEqualTo(1L);
        assertThat(found.get().getRecordChangeCount()).isEqualTo(1L);
        assertThat(found.get().getDeletedOrExpiredCount()).isEqualTo(1L);
    }

    @Test
    @DisplayName("findByMetricDateBetweenOrderByMetricDateAsc: 기간 내 지표를 날짜 오름차순으로 조회한다")
    void findByMetricDateBetweenOrderByMetricDateAsc_ReturnsSortedRange() {
        LocalDate d1 = LocalDate.of(2026, 12, 20);
        LocalDate d2 = LocalDate.of(2026, 12, 22);
        LocalDate d3 = LocalDate.of(2026, 12, 24);
        LocalDate outside = LocalDate.of(2026, 12, 10);

        dailyMetricRepository.saveAllAndFlush(List.of(
                DailyMetric.builder().metricDate(d3).visitCount(30).newDomainCount(3).build(),
                DailyMetric.builder().metricDate(d1).visitCount(10).newDomainCount(1).build(),
                DailyMetric.builder().metricDate(outside).visitCount(99).newDomainCount(9).build(),
                DailyMetric.builder().metricDate(d2).visitCount(20).newDomainCount(2).build()
        ));
        entityManager.clear();

        List<DailyMetric> results = dailyMetricRepository
                .findByMetricDateBetweenOrderByMetricDateAsc(d1, d3);

        assertThat(results).extracting(DailyMetric::getMetricDate)
                .containsExactly(d1, d2, d3);
        assertThat(results).extracting(DailyMetric::getVisitCount)
                .containsExactly(10L, 20L, 30L);
    }
}
