package top.nulldns.subdns.dto;

import java.util.List;

public record AdminStatsOverviewDto(
        String period,
        String title,
        List<KpiItem> kpis,
        List<SeriesPoint> series,
        List<DistributionItem> zoneDistribution,
        List<DistributionItem> recordTypeDistribution
) {
    public record KpiItem(
            String label,
            String value,
            String delta,
            boolean down
    ) {
    }

    public record SeriesPoint(
            String label,
            long visits,
            long domains
    ) {
    }

    public record DistributionItem(
            String name,
            long count,
            int percent
    ) {
    }
}
