package com.deployagent.context;

import java.util.List;

/**
 * @param available    false when the diff could not be fetched (treated as "unknown", which lowers confidence)
 * @param sensitivePaths changed files under payments, auth or migrations paths
 * @param source       where the data came from: "mock", or "github:owner/repo@sha" with the commit that was read
 */
public record DiffSummary(
        boolean available,
        int filesChanged,
        int linesAdded,
        int linesRemoved,
        List<String> files,
        List<SensitivePath> sensitivePaths,
        String source) {

    /** Builds the summary from per-file changes, classifying each path once so every provider agrees. */
    public static DiffSummary fromChanges(List<FileChange> changes, String source) {
        List<String> files = changes.stream().map(FileChange::path).toList();
        List<SensitivePath> sensitive = files.stream()
                .flatMap(path -> SensitiveArea.classify(path).map(area -> new SensitivePath(area, path)).stream())
                .toList();
        return new DiffSummary(true, files.size(),
                changes.stream().mapToInt(FileChange::added).sum(),
                changes.stream().mapToInt(FileChange::removed).sum(),
                files, sensitive, source);
    }

    public static DiffSummary unavailable(String source) {
        return new DiffSummary(false, 0, 0, 0, List.of(), List.of(), source);
    }

    public int totalLinesChanged() {
        return linesAdded + linesRemoved;
    }

    public boolean touches(SensitiveArea area) {
        return sensitivePaths.stream().anyMatch(p -> p.area() == area);
    }
}
