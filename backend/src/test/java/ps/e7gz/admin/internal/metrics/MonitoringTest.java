package ps.e7gz.admin.internal.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.micrometer.core.instrument.Tags;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import ps.e7gz.common.observability.OperationalMeters;
import ps.e7gz.common.observability.OperationalMeters.Provider;
import ps.e7gz.common.observability.OperationalMeters.ProviderOutcome;
import ps.e7gz.common.observability.ReportGauges.Ratio;
import ps.e7gz.scheduling.api.RecurringJob;
import ps.e7gz.support.IntegrationTest;
import ps.e7gz.support.RepoFiles;
import ps.e7gz.support.reports.ReportSeed;

/**
 * E7-100, against what a running backend really serves on its management port: the port itself, the inventory of the PRD
 * section 4.2 metrics, and the rules and dashboards of {@code infra/monitoring} - each threshold is arch 11 section
 * 5.4's, each metric they name exists.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureObservability(tracing = false)
class MonitoringTest extends IntegrationTest {

    /** Search-to-book conversion, divided in Prometheus: requests over the counted views (PO decision 26 Dec 2026). */
    private static final String SEARCH_TO_BOOK = "e7gz:search_to_book:percent30d";

    /** Every metric of the PRD section 4.2, by the name it has there. */
    private static final Map<String, List<String>> INVENTORY = new LinkedHashMap<>();

    /** Two more that arch 11 section 5.2 asks for. */
    private static final Set<String> ONLY_IN_THE_ARCHITECTURE =
            Set.of("Open Review reports", "Open Account Deletion requests");

    static {
        INVENTORY.put("Booking request rate", List.of("e7gz_business_request_rate"));
        INVENTORY.put("Request-to-confirmed rate", List.of("e7gz_business_confirmed_rate"));
        INVENTORY.put("Time to venue response", List.of("e7gz_business_venue_response_median_seconds"));
        INVENTORY.put("Venue response expiry rate", List.of("e7gz_business_response_expiry_rate"));
        INVENTORY.put("Late Confirm recovery rate", List.of("e7gz_business_late_confirm_recovery_rate"));
        INVENTORY.put("Search-to-book conversion",
                List.of("e7gz_business_requests", "e7gz_venue_detail_views_total", SEARCH_TO_BOOK));
        INVENTORY.put("Double-booking incidents", List.of("e7gz_business_double_bookings"));
        INVENTORY.put("Manual booking share", List.of("e7gz_business_manual_share"));
        INVENTORY.put("Resource utilisation", List.of("e7gz_business_utilisation"));
        INVENTORY.put("Terminal reason distribution",
                List.of("e7gz_report_terminal_by_reason", "e7gz_report_terminal_by_cause"));
        INVENTORY.put("Operationally caused cancellation rate",
                List.of("e7gz_report_terminal_operational_rate"));
        INVENTORY.put("Unreasoned terminal bookings", List.of("e7gz_report_terminal_unreasoned"));
        INVENTORY.put("Attendance mix", List.of("e7gz_report_attendance_results"));
        INVENTORY.put("Check-in capture rate", List.of("e7gz_report_attendance_capture_rate"));
        INVENTORY.put("No-show rate, and ban incidence by stage",
                List.of("e7gz_business_no_show_rate", "e7gz_business_bans"));
        INVENTORY.put("Admin correction rate", List.of("e7gz_business_admin_correction_rate"));
        INVENTORY.put("Emergency declarations per venue per month, by type", List.of("e7gz_business_emergencies"));
        INVENTORY.put("Emergencies left in AWAITING_CONFIRMATION past expected end",
                List.of("e7gz_emergencies_overdue"));
        INVENTORY.put("Resources entering OWNER_REVIEW_REQUIRED", List.of("e7gz_business_owner_reviews"));
        INVENTORY.put("Admin interventions per 100 bookings", List.of("e7gz_business_admin_interventions"));
        INVENTORY.put("Verified Player conversion",
                List.of("e7gz_business_verified_players", "e7gz_business_verified_player_conversion"));
        INVENTORY.put("Tournament fill rate", List.of("e7gz_business_tournament_fill_rate"));
        INVENTORY.put("Review coverage", List.of("e7gz_business_review_coverage"));
        INVENTORY.put("Open Review reports", List.of("e7gz_business_review_reports_open"));
        INVENTORY.put("Open Account Deletion requests", List.of("e7gz_business_account_deletions_open"));
        INVENTORY.put("Referral conversion", List.of("e7gz_business_referral_conversion"));
    }

    @LocalServerPort int publicPort;
    @LocalManagementPort int managementPort;
    @Autowired ConfigurableApplicationContext application;

    private final HttpClient http = HttpClient.newHttpClient();
    private String scrape;

    @BeforeEach
    void aBackendThatHasDoneABitOfEverything() throws Exception {
        // The worker's report jobs, without the worker: its loops would also run the other tests' jobs.
        try (var worker = new AnnotationConfigApplicationContext()) {
            worker.setParent(application);
            worker.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
            worker.getEnvironment().setActiveProfiles("worker");
            for (String job : List.of("ps.e7gz.admin.internal.metrics.BusinessMetricsJob",
                    "ps.e7gz.attendance.internal.AttendanceMetricsJob",
                    "ps.e7gz.booking.internal.TerminalReasonMetricsJob")) {
                worker.register(Class.forName(job));
            }
            // A booking for the per-venue rows, in a month of this test's own.
            UUID booking = ReportSeed.booking(ReportSeed.venue("Monitoring " + UUID.randomUUID()), "ONLINE",
                    "COMPLETED", null, "2064-01-10");
            ReportSeed.transition(booking, 1, "CONFIRMED", "ACTIVE", null);
            ReportSeed.attendance(booking, "ATTENDED");
            worker.registerBean("clock", Clock.class, () -> Clock.fixed(Instant.parse("2064-01-20T12:00:00Z"),
                    ZoneId.of("Africa/Cairo")), bean -> bean.setPrimary(true));
            worker.refresh();
            worker.getBeansOfType(RecurringJob.class).values().forEach(job -> job.work().run());
            // A row each, as a marketplace with history has: a gauge per venue or stage exists only with one.
            BusinessFigures.Figures read = application.getBean(BusinessFigures.class)
                    .read(Instant.parse("2063-01-01T00:00:00Z"), Duration.ofDays(30));
            Tags venue = Tags.of("venue_id", "018f3c2a-7b1e-7c4d-9e0f-1a2b3c4d5e6f");
            worker.getBean(BusinessMetrics.class).publish(new BusinessFigures.Figures(read.requests(), read.shares(),
                    read.attendance(), read.engagement(), Map.of(venue, new Ratio(1, 2)),
                    Map.of(Tags.of("stage", "1"), 1L), Map.of(venue.and("type", "VENUE"), 1L)));
            // Counters that begin with the first event.
            OperationalMeters.venueDetailViewed();
            OperationalMeters.streamClosed();
            OperationalMeters.apiError("NOT_FOUND");
            OperationalMeters.jobSettled("BOOKING_START", Duration.ZERO, "OK");
            OperationalMeters.eventDelivered("DISPATCHED");
            OperationalMeters.databaseRefusal(new PSQLException(
                    new ServerErrorMessage("SERROR\0C23P01\0nex_no_double_booking\0\0")));
            for (Provider provider : Provider.values()) {
                OperationalMeters.provider(provider, () -> ProviderOutcome.SENT, Function.identity());
            }
            assertThat(get(publicPort, "/api/v1/customer/areas").statusCode()).isEqualTo(200);
            HttpResponse<String> response = get(managementPort, "/actuator/prometheus");
            assertThat(response.statusCode()).isEqualTo(200);
            scrape = response.body();
        }
    }

    /** Metrics never on the public port, and nothing but metrics and health on the management one. */
    @Test
    void theManagementPortServesMetricsAndHealthOnly() throws Exception {
        assertThat(get(managementPort, "/actuator/health").statusCode()).isEqualTo(200);
        assertThat(get(managementPort, "/actuator/health").body()).doesNotContain("components");
        assertThat(get(managementPort, "/actuator/env").statusCode()).isIn(401, 403, 404);
        assertThat(get(managementPort, "/api/v1/customer/areas").statusCode()).isIn(401, 403, 404);
        for (String path : List.of("/actuator/prometheus", "/actuator/health", "/actuator")) {
            assertThat(get(publicPort, path).statusCode()).as(path).isIn(401, 403, 404);
        }
    }

    /** NFR-27 and the PRD launch gate "every metric in section 4.2 is instrumented", read from the PRD itself. */
    @Test
    void everyMetricOfThePrdIsInstrumented() throws Exception {
        Set<String> metrics = prdMetrics();
        metrics.addAll(ONLY_IN_THE_ARCHITECTURE);
        assertThat(INVENTORY.keySet()).containsExactlyInAnyOrderElementsOf(metrics);
        Set<String> served = served();
        served.add(recordingRule());
        INVENTORY.forEach((metric, names) -> assertThat(served).as(metric).containsAll(names));
    }

    /** A label is a closed code or a venue: never a customer, a phone or an e-mail address. */
    @Test
    void noLabelNamesAPerson() {
        Set<String> labels = new TreeSet<>();
        Matcher label = Pattern.compile("[{,](\\w+)=\"([^\"]*)\"").matcher(scrape);
        while (label.find()) {
            labels.add(label.group(1));
            assertThat(label.group(2)).as(label.group(1)).doesNotContain("@").doesNotMatch(".*\\+?20?1[0125]\\d{8}.*");
        }
        assertThat(labels).contains("venue_id").noneMatch(name -> name.matches("(?i).*(user|customer|phone|email).*"));
    }

    /** Condition for condition the table of arch 11 section 5.4: its severities, its requirements, its thresholds. */
    @Test
    void theAlertRulesAreThoseOfTheArchitecture() throws Exception {
        List<String> document = new ArrayList<>();
        String text = Files.readString(document("docs/02-architecture", "11 "));
        Matcher row = Pattern.compile("(?m)^\\| \\*\\*Sev-(\\d)\\*\\* \\| (.*) \\| (.*) \\|\\s*$").matcher(text);
        while (row.find()) {
            // "lag > 30 s, or any DEAD_LETTER" is two conditions, so two rules.
            String condition = row.group(2);
            document.addAll(condition.contains(", or any `") ? List.of(
                    rule(row.group(1), row.group(3), threshold(condition)), rule(row.group(1), row.group(3), "> 0"))
                    : List.of(rule(row.group(1), row.group(3), threshold(condition))));
        }
        assertThat(document).hasSize(15);

        List<String> rules = new ArrayList<>();
        for (JsonNode group : yaml("infra/monitoring/prometheus/rules/alerts.yml").path("groups")) {
            for (JsonNode one : group.path("rules")) {
                String expression = one.path("expr").asText();
                assertThat(one.has("for")).as("no grace period in the document").isFalse();
                Matcher end = Pattern.compile("([<>] [\\d.]+)$").matcher(expression);
                assertThat(end.find()).as(expression).isTrue();
                rules.add(rule(one.path("labels").path("severity").asText().substring(3),
                        one.path("annotations").path("requirement").asText(), end.group(1)));
                if (expression.contains("provider")) {
                    assertThat(expression).contains("[15m]");
                }
            }
        }
        assertThat(rules).containsExactlyInAnyOrderElementsOf(document);
    }

    @Test
    void everyMetricTheRulesAndDashboardsUseExists() throws Exception {
        Set<String> used = new TreeSet<>();
        for (String file : List.of("alerts.yml", "business.yml")) {
            yaml("infra/monitoring/prometheus/rules/" + file).findValuesAsText("expr").forEach(e -> used.addAll(names(e)));
        }
        Path dashboards = RepoFiles.get("infra/monitoring/grafana/dashboards");
        try (Stream<Path> files = Files.list(dashboards)) {
            for (Path file : files.toList()) {
                new ObjectMapper().readTree(file.toFile()).findValuesAsText("expr").forEach(e -> used.addAll(names(e)));
            }
        }
        Set<String> served = served();
        served.add(recordingRule());
        assertThat(used).hasSizeGreaterThan(40);
        assertThat(served).containsAll(used);
        assertThat(used).as("each PRD metric is on a dashboard or behind a rule").containsAll(
                INVENTORY.values().stream().flatMap(List::stream).toList());
    }

    /** The invariant and kind in a rule are the ones the backend sends: a typing error would never fire. */
    @Test
    void theSev1RulesSelectSeriesThatExist() throws Exception {
        for (JsonNode one : yaml("infra/monitoring/prometheus/rules/alerts.yml").path("groups").get(0).path("rules")) {
            Matcher selector = Pattern.compile("(\\w+)=\"(\\w+)\"").matcher(one.path("expr").asText());
            assertThat(selector.find()).isTrue();
            do {
                String label = selector.group();
                assertThat(scrape.lines().filter(l -> l.startsWith("e7gz_admin_alerts_open{"))).as(label)
                        .anyMatch(l -> l.contains(label));
            } while (selector.find());
        }
    }

    // ------------------------------------------------------------------------------------------------------ helpers

    private HttpResponse<String> get(int port, String path) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private Set<String> served() {
        Set<String> names = new TreeSet<>();
        scrape.lines().filter(line -> !line.startsWith("#")).forEach(line -> names.add(line.split("[{ ]", 2)[0]));
        return names;
    }

    private static Set<String> names(String expression) {
        Set<String> names = new TreeSet<>();
        Matcher name = Pattern.compile("\\b(?:e7gz|http|hikaricp|jvm|process)[_:][\\w:]+").matcher(expression);
        while (name.find()) {
            names.add(name.group());
        }
        return names;
    }

    private static String recordingRule() throws IOException {
        return yaml("infra/monitoring/prometheus/rules/business.yml").findValuesAsText("record").getFirst();
    }

    private static Set<String> prdMetrics() throws IOException {
        String prd = Files.readString(document("docs/01-product", "PRD"));
        String section = prd.substring(prd.indexOf("## 4.2 "), prd.indexOf("\n## 4.3 "));
        Set<String> metrics = new TreeSet<>();
        section.lines().filter(l -> l.startsWith("| ") && !l.startsWith("| Metric"))
                .forEach(l -> metrics.add(l.split("\\|")[1].replaceAll("[*`]", "").strip()));
        return metrics;
    }

    private static Path document(String folder, String name) throws IOException {
        try (Stream<Path> files = Files.list(RepoFiles.get(folder))) {
            return files.filter(f -> f.getFileName().toString().contains(name)
                    && f.toString().endsWith(".md")).findFirst().orElseThrow();
        }
    }

    private static JsonNode yaml(String file) throws IOException {
        return new ObjectMapper(new YAMLFactory()).readTree(RepoFiles.get(file).toFile());
    }

    private static String rule(String severity, String requirement, String threshold) {
        return severity + " | " + requirement.replaceAll("[`*]", "").strip() + " | " + threshold;
    }

    /** "> 30 s" -> "> 30", "< 95 %" -> "< 0.95", "> 500 ms" -> "> 0.5"; "any ..." and the overdue ones -> "> 0". */
    private static String threshold(String condition) {
        Matcher number = Pattern.compile("([<>]) (\\d+) (s|%|ms)(?!\\w)").matcher(condition);
        if (!number.find()) {
            return "> 0";
        }
        return number.group(1) + " " + switch (number.group(3)) {
            case "%" -> "0." + number.group(2);
            case "ms" -> new java.math.BigDecimal(number.group(2)).movePointLeft(3).stripTrailingZeros()
                    .toPlainString();
            default -> number.group(2);
        };
    }
}
