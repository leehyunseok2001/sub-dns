package top.nulldns.subdns.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.Hibernate;

import java.time.LocalDate;
import java.util.Objects;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Table(name = "daily_metrics")
public class DailyMetric {

    @Id
    @Column(name = "metric_date", nullable = false)
    private LocalDate metricDate;

    @Column(name = "visit_count", nullable = false)
    private long visitCount;

    @Column(name = "new_user_count", nullable = false)
    private long newUserCount;

    @Column(name = "new_domain_count", nullable = false)
    private long newDomainCount;

    @Column(name = "record_change_count", nullable = false)
    private long recordChangeCount;

    @Column(name = "deleted_or_expired_count", nullable = false)
    private long deletedOrExpiredCount;

    public static DailyMetric empty(LocalDate metricDate) {
        return DailyMetric.builder()
                .metricDate(metricDate)
                .visitCount(0L)
                .newUserCount(0L)
                .newDomainCount(0L)
                .recordChangeCount(0L)
                .deletedOrExpiredCount(0L)
                .build();
    }

    public void incrementVisit() {
        this.visitCount++;
    }

    public void incrementNewUser() {
        this.newUserCount++;
    }

    public void incrementNewDomain() {
        this.newDomainCount++;
    }

    public void incrementRecordChange() {
        this.recordChangeCount++;
    }

    public void incrementDeletedOrExpired() {
        this.deletedOrExpiredCount++;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        DailyMetric that = (DailyMetric) o;
        return this.metricDate != null && Objects.equals(this.metricDate, that.metricDate);
    }

    @Override
    public int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
