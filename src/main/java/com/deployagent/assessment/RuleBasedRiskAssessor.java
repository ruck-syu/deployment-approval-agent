package com.deployagent.assessment;

import com.deployagent.context.ContextSnapshot;
import com.deployagent.context.DiffSummary;
import com.deployagent.context.Incident;
import com.deployagent.context.SensitiveArea;
import com.deployagent.context.SensitivePath;
import com.deployagent.context.ServiceInfo;
import com.deployagent.context.TestResults;
import com.deployagent.deployment.DeploymentRequest;
import com.deployagent.deployment.Environment;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Deterministic assessor: additive weights over the gathered context. It is the fallback for every LLM failure
 * and the baseline an LLM assessment can only make stricter, so the weights are kept simple enough to read.
 *
 * <p>Risk starts at {@value #BASE_RISK} and grows with environment, tier, change size, sensitive paths, test
 * signals and recent incidents. Confidence starts at {@value #BASE_CONFIDENCE} and drops when evidence is
 * missing or the change is too broad to judge from a summary.
 */
@Component
public class RuleBasedRiskAssessor implements RiskAssessor {

    public static final String NAME = "rule-based";

    static final double BASE_RISK = 0.05;
    static final double BASE_CONFIDENCE = 0.9;
    static final int LARGE_CHANGE_LINES = 300;
    static final int VERY_LARGE_CHANGE_LINES = 1000;
    static final int BROAD_CHANGE_FILES = 30;
    static final int MANY_SKIPPED_TESTS = 10;
    /**
     * Either piece of evidence missing on its own drops confidence from {@value #BASE_CONFIDENCE} to 0.55, below the
     * default 0.6 threshold, so a human looks at any deploy whose diff or CI result is unknown.
     */
    static final double MISSING_EVIDENCE_PENALTY = 0.35;
    /**
     * Added once on top of the per-area weights: the eval showed a small auth or migration change to production
     * otherwise scored below the threshold and shipped unreviewed.
     */
    static final double SENSITIVE_IN_PRODUCTION = 0.15;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public RiskAssessment assess(AssessmentRequest request) {
        long start = System.nanoTime();
        DeploymentRequest d = request.deployment();
        ContextSnapshot c = orUnavailable(request.context(), d.service());
        List<String> reasons = new ArrayList<>();
        double risk = BASE_RISK;
        double confidence = BASE_CONFIDENCE;

        if (d.environment() == Environment.PRODUCTION) {
            risk += 0.15;
            reasons.add("Production deployment");
        } else if (d.environment() == Environment.STAGING) {
            risk += 0.05;
        }

        ServiceInfo service = c.serviceInfo();
        if (!service.known()) {
            risk += 0.05;
            confidence -= 0.1;
            reasons.add("Service is not in the catalog, so it is treated as tier 1 (lowers confidence)");
        }
        if (service.tier() == 1) {
            risk += 0.15;
            reasons.add("Tier-1 service");
        } else if (service.tier() == 2) {
            risk += 0.05;
        }

        DiffSummary diff = c.diff();
        if (!diff.available()) {
            risk += 0.1;
            confidence -= MISSING_EVIDENCE_PENALTY;
            reasons.add("Diff unavailable, so the size and scope of the change are unknown (lowers confidence)");
        } else {
            int lines = diff.totalLinesChanged();
            if (lines > VERY_LARGE_CHANGE_LINES) {
                risk += 0.25;
            } else if (lines > LARGE_CHANGE_LINES) {
                risk += 0.15;
            } else if (lines > 100) {
                risk += 0.05;
            }
            if (lines > LARGE_CHANGE_LINES) {
                reasons.add("Large change: %d lines across %d files".formatted(lines, diff.filesChanged()));
            }
            if (diff.filesChanged() > BROAD_CHANGE_FILES) {
                risk += 0.05;
            }
            if (lines > VERY_LARGE_CHANGE_LINES || diff.filesChanged() > BROAD_CHANGE_FILES) {
                confidence -= 0.2;
                reasons.add("Change is too broad to judge from a summary (lowers confidence)");
            }
            risk += sensitiveAreaRisk(diff, SensitiveArea.PAYMENTS, 0.2, reasons);
            risk += sensitiveAreaRisk(diff, SensitiveArea.AUTH, 0.2, reasons);
            risk += sensitiveAreaRisk(diff, SensitiveArea.MIGRATIONS, 0.15, reasons);
            if (d.environment() == Environment.PRODUCTION && !diff.sensitivePaths().isEmpty()) {
                risk += SENSITIVE_IN_PRODUCTION;
                reasons.add("Sensitive code going to production");
            }
        }

        TestResults tests = c.tests();
        if (!tests.available()) {
            risk += 0.1;
            confidence -= MISSING_EVIDENCE_PENALTY;
            reasons.add("No test results reported for this commit (lowers confidence)");
        } else {
            if (tests.failed() > 0) {
                risk += 0.3;
                reasons.add(tests.failed() + " failing test(s)");
            }
            if (tests.coverageDelta() == null) {
                confidence -= 0.1;
                reasons.add("Coverage change not reported (lowers confidence)");
            } else if (tests.coverageDelta() <= -1.0) {
                risk += 0.05;
                reasons.add("Coverage dropped by %.1f points".formatted(-tests.coverageDelta()));
            }
            if (tests.skipped() > MANY_SKIPPED_TESTS) {
                confidence -= 0.05;
                reasons.add(tests.skipped() + " skipped tests (lowers confidence)");
            }
        }

        List<Incident> incidents = c.recentIncidents();
        if (!incidents.isEmpty()) {
            risk += Math.min(0.05 * incidents.size(), 0.15);
            reasons.add("%d incident(s) in the last 30 days: %s".formatted(incidents.size(),
                    incidents.stream().map(Incident::id).collect(Collectors.joining(", "))));
            if (incidents.stream().anyMatch(Incident::isSev1)) {
                risk += 0.1;
                reasons.add("A recent incident was SEV1");
            }
        }

        if (reasons.isEmpty()) {
            reasons.add("No risk factors found: small change, passing tests, no recent incidents");
        }
        double score = round(Math.min(risk, 1.0));
        return new RiskAssessment(score, RiskLevel.fromScore(score), reasons,
                round(Math.clamp(confidence, 0.1, 0.95)), answer(request.latestQuestion(), c),
                AssessmentMetadata.deterministic(NAME, (System.nanoTime() - start) / 1_000_000));
    }

    private static double sensitiveAreaRisk(DiffSummary diff, SensitiveArea area, double weight,
            List<String> reasons) {
        List<String> paths = diff.sensitivePaths().stream()
                .filter(p -> p.area() == area).map(SensitivePath::path).toList();
        if (paths.isEmpty()) {
            return 0;
        }
        reasons.add("Touches %s code: %s%s".formatted(area.name().toLowerCase(Locale.ROOT),
                String.join(", ", paths.subList(0, Math.min(3, paths.size()))),
                paths.size() > 3 ? " and %d more".formatted(paths.size() - 3) : ""));
        return weight;
    }

    /** Without an LLM the best honest answer is the relevant facts, picked by keyword. */
    static String answer(String question, ContextSnapshot c) {
        if (question == null) {
            return null;
        }
        String q = question.toLowerCase(Locale.ROOT);
        List<String> facts = new ArrayList<>();
        if (mentions(q, "test", "coverage", "skip", "pass", "fail")) {
            facts.add(testsFact(c.tests()));
        }
        if (mentions(q, "diff", "file", "change", "line", "migration", "schema", "payment", "refund", "auth", "path",
                "code")) {
            facts.add(diffFact(c.diff()));
        }
        if (mentions(q, "incident", "outage", "sev", "history")) {
            facts.add(incidentsFact(c));
        }
        if (mentions(q, "tier", "critical", "catalog")) {
            facts.add(tierFact(c.serviceInfo()));
        }
        if (facts.isEmpty()) {
            facts.addAll(List.of(diffFact(c.diff()), testsFact(c.tests()), incidentsFact(c),
                    tierFact(c.serviceInfo())));
        }
        return "Rule-based answer from the gathered context (no LLM was used): " + String.join(" ", facts);
    }

    private static boolean mentions(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static String diffFact(DiffSummary diff) {
        if (!diff.available()) {
            return "The diff could not be fetched.";
        }
        String sensitive = diff.sensitivePaths().isEmpty() ? "no sensitive paths"
                : "sensitive paths: " + diff.sensitivePaths().stream()
                        .map(p -> p.path() + " (" + p.area().name().toLowerCase(Locale.ROOT) + ")")
                        .collect(Collectors.joining(", "));
        return "The diff changes %d file(s), +%d/-%d lines, %s.".formatted(diff.filesChanged(), diff.linesAdded(),
                diff.linesRemoved(), sensitive);
    }

    private static String testsFact(TestResults tests) {
        if (!tests.available()) {
            return "No test results were reported for this commit.";
        }
        String coverage = tests.coverageDelta() == null ? "coverage change not reported"
                : "coverage change %+.1f points".formatted(tests.coverageDelta());
        return "Tests: %d passed, %d failed, %d skipped; %s.".formatted(tests.passed(), tests.failed(),
                tests.skipped(), coverage);
    }

    private static String incidentsFact(ContextSnapshot c) {
        List<Incident> incidents = c.recentIncidents();
        if (incidents.isEmpty()) {
            return "No incidents for %s in the last 30 days.".formatted(c.serviceInfo().service());
        }
        return "%d incident(s) for %s in the last 30 days: %s.".formatted(incidents.size(),
                c.serviceInfo().service(), incidents.stream()
                        .map(i -> "%s (%s, %s)".formatted(i.id(), i.severity(), i.title()))
                        .collect(Collectors.joining("; ")));
    }

    private static String tierFact(ServiceInfo service) {
        return service.known() ? "%s is a tier-%d service.".formatted(service.service(), service.tier())
                : "%s is not in the service catalog, so it is treated as tier 1.".formatted(service.service());
    }

    /** Context is always gathered before assessment; this only guards against a corrupt row. */
    private static ContextSnapshot orUnavailable(ContextSnapshot context, String service) {
        return context != null ? context : new ContextSnapshot(DiffSummary.unavailable("none"),
                TestResults.unavailable(), List.of(), new ServiceInfo(service, 1, false), Instant.EPOCH);
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
