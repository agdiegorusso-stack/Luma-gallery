package it.lumagallery.app;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class GallerySearch {
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern REQUEST = Pattern.compile(
            "^(?:(?:cerca|trova|mostra) )?(?:(?:le |delle )?foto|immagini) (?:(?:di|con) )?|^(?:cerca|trova|mostra) ");
    private static final Pattern PERSON_TERMS = Pattern.compile(
            "\\b(?:essere umano|esseri umani|persona|persone|umano|umana|umani|umane|volto|volti|ritratto|ritratti|people|person|humans?)\\b");
    private static final Pattern PERSON_LABELS = Pattern.compile(
            "\\b(?:person|people|human|face|portrait|selfie|child|baby|woman|man|girl|boy|crowd)\\b");

    record Query(boolean people, String[] terms) {
        boolean hasText() { return people || terms.length > 0; }

        boolean matches(boolean hasPerson, String searchable) {
            if (people && !hasPerson) return false;
            for (String term : terms) if (!containsWord(searchable, term)) return false;
            return true;
        }
    }

    private static boolean containsWord(String text, String term) {
        for (int from = 0; from < text.length(); ) {
            int at = text.indexOf(term, from);
            if (at < 0) return false;
            int end = at + term.length();
            if ((at == 0 || !Character.isLetterOrDigit(text.codePointBefore(at)))
                    && (end == text.length() || !Character.isLetterOrDigit(text.codePointAt(end)))) return true;
            from = end;
        }
        return false;
    }

    static Query parse(String text) {
        String words = normalize(text).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        String search = REQUEST.matcher(words).replaceFirst("");
        var person = PERSON_TERMS.matcher(search);
        boolean people = person.find();
        if (people) search = person.replaceAll(" ").trim().replaceFirst("^(?:di|con|delle|dei) ", "");
        search = search.trim();
        return new Query(people, search.isEmpty() ? new String[0] : search.split("\\s+"));
    }

    static boolean labelsContainPeople(String labels) {
        return PERSON_LABELS.matcher(normalize(labels)).find();
    }

    static String normalize(String value) {
        return MARKS.matcher(Normalizer.normalize(value, Normalizer.Form.NFD))
                .replaceAll("").toLowerCase(Locale.ROOT).trim();
    }

    private GallerySearch() { }
}
