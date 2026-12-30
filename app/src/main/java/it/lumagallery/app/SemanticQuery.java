package it.lumagallery.app;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.regex.Pattern;

record SemanticQuery(String subject, long after, long before) {
    private static final Pattern SEARCH = Pattern.compile(
            "(?iu)^(?:(?:trova|cerca|mostra)\\s+)?(?:(?:le |dei |delle |i )?(?:foto|video|immagini))(?:\\s+(?:di|con))?(?:\\s+|$)|^(?:trova|cerca|mostra)\\s+");
    private static final Pattern PERIOD = Pattern.compile(
            "(?iu)(?:^|\\s)(oggi|ieri|dell['’]ultima settimana|ultima settimana|ultimi sette giorni|mese scorso|nel (?:19|20)\\d{2})[.!?]?$");

    static SemanticQuery parse(String phrase, LocalDate today, ZoneId zone) {
        String subject = SEARCH.matcher(phrase.trim()).replaceFirst("").trim();
        LocalDate start, end;
        var period = PERIOD.matcher(subject);
        if (!period.find()) return new SemanticQuery(subject, Long.MIN_VALUE, Long.MAX_VALUE);
        String value = GallerySearch.normalize(period.group(1));
        end = today.plusDays(1);
        switch (value) {
            case "oggi" -> start = today;
            case "ieri" -> { start = today.minusDays(1); end = today; }
            case "mese scorso" -> { end = today.withDayOfMonth(1); start = end.minusMonths(1); }
            default -> {
                if (value.startsWith("nel ")) {
                    start = LocalDate.of(Integer.parseInt(value.substring(4)), 1, 1);
                    end = start.plusYears(1);
                } else start = today.minusDays(6);
            }
        }
        return new SemanticQuery(subject.substring(0, period.start()).trim(),
                start.atStartOfDay(zone).toInstant().toEpochMilli(),
                end.atStartOfDay(zone).toInstant().toEpochMilli());
    }

    static SemanticQuery parse(String phrase) {
        ZoneId zone = ZoneId.systemDefault();
        return parse(phrase, LocalDate.now(zone), zone);
    }

    boolean includes(long date) { return date >= after && date < before; }
    boolean hasDate() { return after != Long.MIN_VALUE; }

    String visualPrompt() { return "una foto di " + subject; }
}
