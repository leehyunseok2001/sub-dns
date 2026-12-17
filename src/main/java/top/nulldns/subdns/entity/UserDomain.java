package top.nulldns.subdns.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.Hibernate;
import top.nulldns.subdns.common.vo.DomainLabel;
import top.nulldns.subdns.common.vo.DomainZone;
import top.nulldns.subdns.common.vo.FullDomain;
import top.nulldns.subdns.config.finalconfig.Status;
import top.nulldns.subdns.entity.base.BaseCreatedDateEntity;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Table(
        name = "user_domain",
        uniqueConstraints = {
            @UniqueConstraint(
                    name = "uk_user_domain_label_zone",
                    columnNames = {"label", "zone"}
            )
        }
)
public class UserDomain extends BaseCreatedDateEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    private User user;

    @Column(name = "label", nullable = false, length = 63)
    private String label;

    @Column(name = "zone", nullable = false, length = 255)
    private String zone;

    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 15)
    private Status status;

    @OneToMany(mappedBy = "userDomain", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<DomainRecord> records = new ArrayList<>();

    public String getFullDomain() {
        return this.label + "." + this.zone;
    }

    public DomainLabel toDomainLabel() {
        return DomainLabel.of(this.label);
    }

    public DomainZone toDomainZone() {
        return DomainZone.of(this.zone);
    }

    public FullDomain toFullDomain() {
        return FullDomain.of(this.label, this.zone);
    }

    public Long getUserId() {
        return this.user.getId();
    }

    public boolean isRenewable() {
        LocalDate oneMonthBeforeExpiry = this.expiryDate.minusMonths(1);
        return LocalDate.now().isAfter(oneMonthBeforeExpiry);
    }

    public void renewDate(LocalDate maximumExpiryDate) {
        if (!isRenewable()) {
            return;
        }
        LocalDate plus6Month = this.expiryDate.plusMonths(6);
        this.expiryDate = plus6Month.isBefore(maximumExpiryDate) ? plus6Month : maximumExpiryDate;
    }

    public void changeStatus(Status status) {
        this.status = status;
    }

    public void changeToActive() {
        this.status = Status.ACTIVE;
    }

    public void changeToDeletePending() {
        this.status = Status.DELETE_PENDING;
    }

    public void changeToAddPending() {
        this.status = Status.ADD_PENDING;
    }

    public void updateExpiryDate(LocalDate expiryDate) {
        this.expiryDate = expiryDate;
    }

    public void transferOwnership(User newOwner) {
        this.user = newOwner;
    }

    public void addRecord(DomainRecord record) {
        if (!this.records.contains(record)) {
            this.records.add(record);
        }
        if (record.getUserDomain() != this) {
            record.assignUserDomain(this);
        }
    }

    public void removeRecord(DomainRecord record) {
        this.records.remove(record);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        UserDomain that = (UserDomain) o;
        return this.getId() != null && Objects.equals(this.getId(), that.getId());
    }

    @Override
    public int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
