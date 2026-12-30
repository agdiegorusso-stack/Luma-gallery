package it.lumagallery.app;

import java.util.Arrays;
import java.util.regex.Pattern;

record DocumentSearch(Kind kind, String[] details) {
    enum Kind { INVOICE, RECEIPT, FORM }

    private static final Pattern REQUEST = Pattern.compile(
            "^(?:(?:tutte?|tutti|le|gli|i|la|il|una|un|mie|miei|delle|dei|screenshot|di) )*"
                    + "(fattur[ae]|invoices?|scontrin[oi]|ricevut[ae]|receipts?|document[oi] commercial[ei]|modul[oi]|questionari[oi]|formular[ei])(?= |$)");
    private static final Pattern INVOICE_HEADER = Pattern.compile(
            "(?m)^ *(?:(?:documento )?fattura|(?:tax )?invoice)\\b(?: *$| +(?:elettronica|commerciale|immediata|differita|pro[ -]?forma|n(?:umero)?\\b|no\\.?|#|[a-z]{0,3}[- /]?\\d))");
    private static final Pattern RECEIPT_HEADER = Pattern.compile(
            "(?m)^ *(?:documento commerciale\\b|scontrino fiscale\\b|ricevuta fiscale\\b|(?:tax )?receipt\\b|scontrino *$)");
    private static final Pattern POS_HEADER = Pattern.compile("\\b(?:documento commerciale|gestion[a-z]{2,4})\\b");
    private static final Pattern POS_ITEMS = Pattern.compile(
            "\\b(?:vendita prod[o0][a-z]{2,5}|vendita o prestazione|prodotto.{0,30}pr\\.? unit|articoli venduti)\\b");
    private static final Pattern POS_TENDER = Pattern.compile(
            "\\b(?:pagamento elettronico|carta di credito|bancomat|contanti|tender|credi[tl7][o0]|pagamento.{0,35}importo)\\b");
    private static final Pattern POS_TOTAL = Pattern.compile("\\b(?:totale.{0,6}co(?:mpl|pl|ml)es[a-z]{0,7}|totale pagato|totale corrispettivo)\\b");
    private static final Pattern POS_CHECKOUT = Pattern.compile("\\b(?:cassiere|registratore telematico|rif\\.? ordine|numero cassa)\\b");
    private static final Pattern PRINTED_PRICE = Pattern.compile("(?<![0-9])[0-9]+[.,][0-9]{2}(?:[eE€cC6](?![a-zA-Z])|(?![0-9]))");
    private static final Pattern TOTAL = Pattern.compile(
            "\\b(?:totale(?: (?:fattura|documento|complessivo|da pagare|pagato))?|importo(?: totale)?|"
                    + "imponibile|iva|total(?: due)?|amount due|subtotal|vat) *[:|=]? *(?:eur|usd|€|\\$)? *[0-9]+(?:[., ]?[0-9]+)*");
    private static final Pattern MONEY = Pattern.compile("(?:€|\\$|\\beur\\b) *[0-9]+|[0-9]+[.,][0-9]{2} *(?:€|\\$|\\beur\\b)");
    private static final Pattern FISCAL = Pattern.compile(
            "\\b(?:partita iva|p[ .]*iva|codice fiscale|vat (?:id|number)) *[:=-]? *(?:[a-z]{2} *)?[a-z0-9]{8,16}\\b");
    private static final Pattern INVOICE_NUMBER = Pattern.compile(
            "\\b(?:fattura|invoice)(?: *[:#]| +(?:n(?:umero)?\\.?|no\\.?)) *[:=-]? *[a-z]{0,5}[- /]?[0-9][a-z0-9/.-]*");
    private static final Pattern DATE = Pattern.compile("\\b(?:[0-3]?[0-9][./-][01]?[0-9][./-](?:20)?[0-9]{2}|20[0-9]{2}-[01][0-9]-[0-3][0-9])\\b");
    private static final Pattern FIELDS = Pattern.compile(
            "\\b(?:cedente prestatore|cessionario committente|destinatario|aliquota iva|scadenza pagamento|"
                    + "modalita di pagamento|banca|iban|bill to|invoice date|due date)\\b");
    private static final Pattern FORM_PROVIDER = Pattern.compile("\\b(?:google moduli|google forms|microsoft forms|typeform)\\b");
    private static final Pattern FORM_INPUT = Pattern.compile(
            "\\b(?:la tua risposta|risposta obbligatoria|campo obbligatorio|seleziona una risposta|inserisci la risposta|your answer|required field)\\b");
    private static final Pattern FORM_ACTION = Pattern.compile(
            "\\b(?:invia|submit|avanti|next|pagina [0-9]+ di [0-9]+|questionario|modulo)\\b");
    private static final Pattern JOIN_LINES = Pattern.compile("\\s+");
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\t]+");
    private static final Pattern PUNCTUATION = Pattern.compile("[^\\p{L}\\p{N}]+");

    static DocumentSearch parse(String subject) {
        String words = words(subject);
        var request = REQUEST.matcher(words);
        if (!request.find()) return null;
        String noun = request.group(1);
        Kind kind;
        if (noun.startsWith("fattur") || noun.startsWith("invoice")) kind = Kind.INVOICE;
        else if (noun.startsWith("modul") || noun.startsWith("questionari") || noun.startsWith("formular")) kind = Kind.FORM;
        else kind = Kind.RECEIPT;
        String[] details = Arrays.stream(words.substring(request.end()).trim().split(" +"))
                .filter(word -> !word.isEmpty() && !word.matches("di|da|del|della|dell|dei|delle|con|per|a|il|la|le|n|num|numero|negozio|cliente|fornitore|fiscale|fiscali|elettronica|elettroniche|online"))
                .toArray(String[]::new);
        return new DocumentSearch(kind, details);
    }

    boolean matches(String recognized) {
        if (recognized == null || recognized.isBlank()) return false;
        String text = SPACE.matcher(GallerySearch.normalize(recognized)).replaceAll(" ");
        String full = JOIN_LINES.matcher(text).replaceAll(" ");
        boolean number = INVOICE_NUMBER.matcher(full).find();
        boolean fiscal = FISCAL.matcher(full).find();
        boolean total = TOTAL.matcher(full).find();
        boolean amount = total || MONEY.matcher(full).find();
        boolean date = DATE.matcher(full).find();
        boolean fields = FIELDS.matcher(full).find();
        boolean invoice = INVOICE_HEADER.matcher(text).find()
                ? amount && (total || number || fiscal || date || fields) || number && (date || fiscal || fields)
                : number && total && (fiscal || fields);
        boolean relevant = switch (kind) {
            case INVOICE -> invoice;
            case RECEIPT -> !invoice && receipt(text, full, amount, total, fiscal, date);
            case FORM -> FORM_INPUT.matcher(full).find()
                    && (FORM_PROVIDER.matcher(full).find() || FORM_ACTION.matcher(full).find());
        };
        if (!relevant) return false;
        String recognizedWords = " " + words(full) + " ";
        for (String detail : details) if (!recognizedWords.contains(" " + detail + " ")) return false;
        return true;
    }

    private static boolean receipt(String lines, String text, boolean amount, boolean total,
                                   boolean fiscal, boolean date) {
        if (RECEIPT_HEADER.matcher(lines).find() && amount && (total || date || fiscal)) return true;
        if (fiscal && date && total) return true;
        boolean tender = POS_TENDER.matcher(text).find(), checkout = POS_CHECKOUT.matcher(text).find();
        int signals = (POS_ITEMS.matcher(text).find() ? 1 : 0) + (POS_TOTAL.matcher(text).find() ? 1 : 0)
                + (tender ? 1 : 0) + (checkout ? 1 : 0);
        boolean monetary = amount || PRINTED_PRICE.matcher(text).find();
        return POS_HEADER.matcher(text).find()
                && (signals >= 2 && (monetary || fiscal) || signals >= 3 && checkout)
                || signals >= 3 && (tender || checkout) && monetary;
    }

    static boolean hasCheckoutClues(String body) {
        String text = JOIN_LINES.matcher(GallerySearch.normalize(body)).replaceAll(" ");
        return POS_HEADER.matcher(text).find() || POS_TOTAL.matcher(text).find()
                || POS_TENDER.matcher(text).find() || POS_CHECKOUT.matcher(text).find();
    }

    String emptyMessage() {
        return switch (kind) {
            case INVOICE -> "Nessuna fattura riconosciuta";
            case RECEIPT -> "Nessun risultato tra scontrini e ricevute";
            case FORM -> "Nessun modulo riconosciuto";
        };
    }

    private static String words(String text) {
        return PUNCTUATION.matcher(GallerySearch.normalize(text)).replaceAll(" ").trim();
    }
}
