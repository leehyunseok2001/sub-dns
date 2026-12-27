package top.nulldns.subdns.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

public class AdminIntegrationTestDto {

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MetaResponse {
        private List<ZoneOption> zones;
        private String defaultZone;
        private List<StepDefinition> steps;
        private long orphanTestUserCount;
        private boolean maintenanceEnabled;
        private String activeRunId;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ZoneOption {
        private String name;
        private boolean expiryConfigured;
        private String maxExpiryDate;
        private boolean selectable;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class StepDefinition {
        private int stepNumber;
        private String code;
        private String name;
        private String description;
        private String category;
        private String categoryLabel;
        private boolean defaultChecked;
        private boolean safePreset;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RunRequest {
        private String zone;
        private List<Integer> steps;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RunResult {
        private String runId;
        private String zone;
        private String status;
        private List<Integer> selectedSteps;
        private Integer currentStep;
        private int completedStepCount;
        private int totalStepCount;
        private int progressPercent;
        private int totalChecks;
        private int passedChecks;
        private int failedChecks;
        private String startedAt;
        private String finishedAt;
        private long elapsedMs;
        private boolean cleanupSucceeded;
        private List<String> cleanupWarnings;
        private boolean auditRecorded;
        private List<StepResult> stepResults;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class StepResult {
        private int stepNumber;
        private String title;
        private String status;
        private long elapsedMs;
        private List<LogEntry> logs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LogEntry {
        private boolean ok;
        private String message;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OrphanCleanupResponse {
        private int foundUsers;
        private int deletedUsers;
        private List<String> errors;
    }
}
