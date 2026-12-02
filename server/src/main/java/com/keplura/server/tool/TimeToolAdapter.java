package com.keplura.server.tool;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/** Built-in time tools (TU-07a): current time and date arithmetic. No data access; same org switch as the chat tools. */
@Component
public class TimeToolAdapter implements ToolAdapter {
    public static final String KIND = "time";
    static final long MAX_AMOUNT = 100_000;
    static final ZonedDateTime MIN = ZonedDateTime.parse("1900-01-01T00:00:00Z");
    static final ZonedDateTime MAX = ZonedDateTime.parse("2200-01-01T00:00:00Z");
    private static final Map<String, ChronoUnit> UNITS = Map.of("minutes", ChronoUnit.MINUTES, "hours", ChronoUnit.HOURS,
            "days", ChronoUnit.DAYS, "weeks", ChronoUnit.WEEKS, "months", ChronoUnit.MONTHS, "years", ChronoUnit.YEARS);

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final JsonMapper mapper = JsonMapper.builder().build();

    @org.springframework.beans.factory.annotation.Autowired
    public TimeToolAdapter(JdbcTemplate jdbc) { this(jdbc, Clock.systemUTC()); }

    TimeToolAdapter(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override public String kind() { return KIND; }
    @Override public List<ToolDefinition> definitions(Long spaceId) { return List.of(); }

    @Override public List<ToolDefinition> definitionsFor(ToolContext ctx) {
        Long revision = ChatHistoryToolAdapter.revision(jdbc, ctx.orgId());
        if (revision == null) return List.of();
        String fingerprint = "org:" + ctx.orgId() + ":chat-tools:" + revision;
        String prefix = KIND + ":" + ctx.orgId() + ":";

        ObjectNode now = object();
        now.putObject("properties").putObject("timezone").put("type", "string").put("minLength", 1).put("maxLength", 64);

        ObjectNode calculate = object();
        calculate.putArray("required").add("amount").add("unit");
        var properties = calculate.putObject("properties");
        properties.putObject("base").put("type", "string").put("minLength", 1).put("maxLength", 64);
        properties.putObject("amount").put("type", "integer").put("minimum", -MAX_AMOUNT).put("maximum", MAX_AMOUNT);
        var unit = properties.putObject("unit").put("type", "string");
        var values = unit.putArray("enum");
        for (String name : List.of("minutes", "hours", "days", "weeks", "months", "years")) values.add(name);
        properties.putObject("timezone").put("type", "string").put("minLength", 1).put("maxLength", 64);

        return List.of(
                new ToolDefinition(prefix + "time_now", KIND, "time_now", "time_now", ctx.orgId(), "Zeit",
                        "Aktuelles Datum und Uhrzeit als ISO-8601, optional in einer IANA-Zeitzone wie Europe/Berlin (Standard UTC).",
                        now, ToolRisk.READ, true, fingerprint, false),
                new ToolDefinition(prefix + "time_calculate", KIND, "time_calculate", "time_calculate", ctx.orgId(), "Zeit",
                        "Rechne amount Einheiten (minutes, hours, days, weeks, months, years) auf base (ISO-8601, Standard jetzt) "
                        + "und gib das Ergebnis mit Wochentag in timezone (IANA, Standard UTC) zurück.",
                        calculate, ToolRisk.READ, true, fingerprint, false));
    }

    private ObjectNode object() {
        return mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
    }

    @Override public String invoke(ToolDefinition tool, JsonNode args) {
        throw new ToolNotStartedException("Der Chatkontext fehlt.");
    }

    @Override public String invoke(ToolContext ctx, ToolDefinition tool, JsonNode args) {
        if (definitionsFor(ctx).isEmpty()) throw new ToolNotStartedException("Die Zeitwerkzeuge sind nicht freigegeben.");
        ZoneId zone = zone(args.path("timezone"));
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(zone);
        return switch (tool.toolName()) {
            case "time_now" -> format(now);
            case "time_calculate" -> {
                ZonedDateTime base = args.has("base") ? base(args.path("base"), zone) : now;
                long amount = args.path("amount").asLong(Long.MIN_VALUE);
                ChronoUnit unit = UNITS.get(args.path("unit").asString(""));
                // Range check without Math.abs: abs(Long.MIN_VALUE) stays negative.
                if (unit == null || amount < -MAX_AMOUNT || amount > MAX_AMOUNT) throw new ToolNotStartedException("Betrag oder Einheit sind ungültig.");
                ZonedDateTime result;
                try {
                    result = base.plus(amount, unit);
                } catch (DateTimeException | ArithmeticException e) {
                    throw new ToolNotStartedException("Das Ergebnis liegt außerhalb des erlaubten Zeitraums.");
                }
                if (result.isBefore(MIN) || result.isAfter(MAX)) throw new ToolNotStartedException("Das Ergebnis liegt außerhalb des erlaubten Zeitraums.");
                yield format(result);
            }
            default -> throw new ToolNotStartedException("Unbekanntes Zeitwerkzeug.");
        };
    }

    private static ZoneId zone(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) return ZoneId.of("UTC");
        String id = node.asString("");
        // IANA region ids only; no fixed offsets or prefixes that ZoneId would also accept.
        if (!node.isString() || !id.matches("[A-Za-z_]+(/[A-Za-z0-9_+-]+){0,2}") || !ZoneId.getAvailableZoneIds().contains(id))
            throw new ToolNotStartedException("Die Zeitzone ist unbekannt.");
        return ZoneId.of(id);
    }

    private static ZonedDateTime base(JsonNode node, ZoneId zone) {
        String value = node.asString("");
        try {
            ZonedDateTime parsed = value.length() <= 10 && value.matches("\\d{4}-\\d{2}-\\d{2}")
                    ? java.time.LocalDate.parse(value).atStartOfDay(zone)
                    : value.matches(".*([zZ]|[+-]\\d{2}:\\d{2})$")
                    ? OffsetDateTime.parse(value).atZoneSameInstant(zone)
                    : java.time.LocalDateTime.parse(value).atZone(zone);
            if (parsed.isBefore(MIN) || parsed.isAfter(MAX)) throw new ToolNotStartedException("Der Ausgangszeitpunkt ist ungültig.");
            return parsed.withZoneSameInstant(zone);
        } catch (DateTimeException | ArithmeticException e) {
            // Parse errors and values that parse but cannot be converted (e.g. year +999999999 at -18:00).
            throw new ToolNotStartedException("Der Ausgangszeitpunkt ist ungültig.");
        }
    }

    private static String format(ZonedDateTime time) {
        return time.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) + " (" + time.getZone().getId() + ", "
                + time.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.GERMAN) + ")";
    }
}
