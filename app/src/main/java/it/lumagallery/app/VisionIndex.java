package it.lumagallery.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.Color;
import android.net.Uri;
import android.util.Log;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.label.ImageLabel;
import com.google.mlkit.vision.label.ImageLabeler;
import com.google.mlkit.vision.label.ImageLabeling;
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.util.*;
import java.util.concurrent.ExecutionException;

final class VisionIndex extends SQLiteOpenHelper {
    private static final int LABEL = 1, TEXT = 2, FACE = 4, DOCUMENT_TEXT = 8, COMPLETE = LABEL | TEXT | FACE;

    record Entry(String revision, String text, String labels, String terms, long fingerprint,
                 int channels, boolean hasFace) {
        boolean complete() { return (channels & COMPLETE) == COMPLETE; }
        boolean hasDocumentText() { return (channels & DOCUMENT_TEXT) != 0; }
        boolean hasPerson() { return hasFace || GallerySearch.labelsContainPeople(labels); }
    }

    private static final Map<String, String> WORDS = Map.ofEntries(
            Map.entry("dog", "cane cani cucciolo cuccioli animale"),
            Map.entry("cat", "gatto gatti animale"),
            Map.entry("pet", "animale animali domestici"),
            Map.entry("animal", "animale animali"),
            Map.entry("food", "cibo alimenti pranzo cena"),
            Map.entry("pizza", "pizza cibo"),
            Map.entry("pasta", "pasta cibo"),
            Map.entry("dish", "piatto cibo"),
            Map.entry("dessert", "dolce dolci"),
            Map.entry("receipt", "scontrino scontrini ricevuta ricevute"),
            Map.entry("document", "documento documenti foglio"),
            Map.entry("text", "testo scritte"),
            Map.entry("beach", "spiaggia spiagge mare"),
            Map.entry("sea", "mare oceano"),
            Map.entry("ocean", "mare oceano"),
            Map.entry("water", "acqua mare lago"),
            Map.entry("mountain", "montagna montagne"),
            Map.entry("landscape", "paesaggio paesaggi"),
            Map.entry("sunset", "tramonto tramonti"),
            Map.entry("snow", "neve"),
            Map.entry("sky", "cielo"),
            Map.entry("plant", "pianta piante"),
            Map.entry("flower", "fiore fiori"),
            Map.entry("tree", "albero alberi"),
            Map.entry("forest", "bosco foresta alberi"),
            Map.entry("car", "auto macchina automobile"),
            Map.entry("motorcycle", "moto motocicletta"),
            Map.entry("bicycle", "bici bicicletta"),
            Map.entry("person", "persona persone ritratto"),
            Map.entry("people", "persona persone ritratto"),
            Map.entry("selfie", "selfie ritratto"),
            Map.entry("baby", "bimbo bimba bambino bambina"),
            Map.entry("child", "bambino bambina bambini"),
            Map.entry("building", "edificio palazzo"),
            Map.entry("city", "citta"),
            Map.entry("screen", "schermo screenshot"),
            Map.entry("electronics", "elettronica"),
            Map.entry("book", "libro libri"));

    private final Context context;

    VisionIndex(Context context) {
        super(context, "vision.db", null, 2);
        this.context = context;
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE photo (uri TEXT PRIMARY KEY, revision TEXT NOT NULL, body TEXT NOT NULL, labels TEXT NOT NULL, fingerprint INTEGER NOT NULL, channels INTEGER NOT NULL, has_face INTEGER NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (from == 1 && to == 2) {
            db.execSQL("ALTER TABLE photo ADD COLUMN channels INTEGER NOT NULL DEFAULT 3");
            db.execSQL("ALTER TABLE photo ADD COLUMN has_face INTEGER NOT NULL DEFAULT 0");
        }
    }

    Map<String, Entry> snapshot() {
        HashMap<String, Entry> entries = new HashMap<>();
        try (Cursor rows = getReadableDatabase().query("photo", null, null, null, null, null, null)) {
            while (rows.moveToNext()) {
                String body = rows.getString(2), labels = rows.getString(3);
                entries.put(rows.getString(0), entry(rows.getString(1), body, labels, rows.getLong(4), rows.getInt(5), rows.getInt(6) != 0));
            }
        }
        return entries;
    }

    Entry analyze(GalleryStore.Media media, Entry previous, ImageLabeler labeler,
                  TextRecognizer recognizer, FaceDetector detector, PaddleAssets paddle) throws Exception {
        boolean documentsOnly = paddle != null;
        Entry cached = previous != null && previous.revision().equals(media.revision()) ? previous : null;
        int channels = cached == null ? 0 : cached.channels();
        String labels = cached == null ? "" : cached.labels();
        String body = cached == null ? "" : cached.text();
        boolean hasFace = cached != null && cached.hasFace();
        Bitmap bitmap = decode(context, media.uri(), documentsOnly ? 3000 : 1600,
                documentsOnly ? 5_500_000 : 2_300_000);
        InputImage input = InputImage.fromBitmap(bitmap, 0);
        var tagging = labeler != null && (channels & LABEL) == 0 ? submit(() -> labeler.process(input)) : null;
        var reading = (channels & TEXT) == 0 || documentsOnly ? submit(() -> recognizer.process(input)) : null;
        var faces = detector != null && (channels & FACE) == 0 ? submit(() -> detector.process(input)) : null;
        List<ImageLabel> tags = await(tagging);
        Text recognized = await(reading);
        var detected = await(faces);
        if (tags != null) {
            StringJoiner names = new StringJoiner(", ");
            for (ImageLabel label : tags) names.add(label.getText());
            labels = names.toString();
            channels |= LABEL;
        }
        if (recognized != null) {
            body = documentsOnly ? mergeText(body, recognized.getText()) : recognized.getText();
            channels |= TEXT;
        }
        if (documentsOnly) {
            Bitmap focus = DocumentImages.focus(bitmap);
            try {
                Text focused = focus == null ? null
                        : await(submit(() -> recognizer.process(InputImage.fromBitmap(focus, 0))));
                if (focused != null) body = mergeText(body, focused.getText());
                boolean narrow = focus != null && focus.getHeight() > focus.getWidth() * 1.45;
                String specialized = narrow || DocumentSearch.hasCheckoutClues(body)
                        ? paddle.read(focus == null ? bitmap : focus) : "";
                body = mergeText(body, specialized);
                if (recognized != null || focused != null || !specialized.isBlank()) {
                    channels |= TEXT | DOCUMENT_TEXT;
                }
            } finally { if (focus != null) focus.recycle(); }
        }
        if (detected != null) {
            hasFace = !detected.isEmpty();
            channels |= FACE;
        }
        long fingerprint = cached == null ? fingerprint(bitmap) : cached.fingerprint();
        bitmap.recycle();
        if (channels == 0) throw new IllegalStateException("Nessun modello ha concluso l’analisi");

        ContentValues values = new ContentValues();
        values.put("uri", media.key());
        values.put("revision", media.revision());
        values.put("body", body);
        values.put("labels", labels);
        values.put("fingerprint", fingerprint);
        values.put("channels", channels);
        values.put("has_face", hasFace);
        if (getWritableDatabase().insertWithOnConflict("photo", null, values,
                SQLiteDatabase.CONFLICT_REPLACE) < 0) throw new IllegalStateException("Indice non scritto");
        return entry(media.revision(), body, labels, fingerprint, channels, hasFace);
    }

    private static String mergeText(String first, String second) {
        if (first.isBlank()) return second;
        if (second.isBlank() || first.contains(second)) return first;
        if (second.contains(first)) return second;
        return first + "\n\n" + second;
    }

    private static <T> Task<T> submit(java.util.function.Supplier<Task<T>> operation) {
        try { return operation.get(); }
        catch (RuntimeException error) {
            Log.w("LumaGallery", "Avvio modello: " + error.getClass().getSimpleName());
            return null;
        }
    }

    private static <T> T await(Task<T> task) throws InterruptedException {
        if (task == null) return null;
        try { return Tasks.await(task); }
        catch (ExecutionException | java.util.concurrent.CancellationException error) {
            Log.w("LumaGallery", "Modello non disponibile", error);
            return null;
        }
    }

    static FaceDetector faceDetector() {
        return FaceDetection.getClient(new FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).setMinFaceSize(0.10f).build());
    }

    static ImageLabeler labeler() {
        return ImageLabeling.getClient(new ImageLabelerOptions.Builder().setConfidenceThreshold(0.55f).build());
    }

    static TextRecognizer recognizer() {
        return TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    }

    private static Entry entry(String revision, String body, String labels, long fingerprint, int channels, boolean hasFace) {
        StringBuilder terms = new StringBuilder(labels).append(' ').append(body);
        for (String token : normalize(labels).split("[^a-z]+")) {
            String aliases = WORDS.get(token);
            if (aliases != null) terms.append(' ').append(aliases);
        }
        return new Entry(revision, body, labels, normalize(terms.toString()), fingerprint, channels, hasFace);
    }

    static long fingerprint(Bitmap source) {
        Bitmap small = Bitmap.createScaledBitmap(source, 9, 8, true);
        long bits = 0;
        for (int y = 0; y < 8; y++) {
            int left = luminance(small.getPixel(0, y));
            for (int x = 1; x < 9; x++) {
                int right = luminance(small.getPixel(x, y));
                bits = (bits << 1) | (left > right ? 1L : 0L);
                left = right;
            }
        }
        if (small != source) small.recycle();
        return bits;
    }

    private static int luminance(int rgb) {
        return Color.red(rgb) * 54 + Color.green(rgb) * 183 + Color.blue(rgb) * 19;
    }

    static String normalize(String value) {
        return GallerySearch.normalize(value);
    }

    static Bitmap decode(Context context, Uri uri, int maxSide, int maxPixels) throws java.io.IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), uri),
                (decoder, info, source) -> {
                    int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                    double scale = Math.min(1, Math.min(maxSide / (double) Math.max(width, height),
                            Math.sqrt(maxPixels / ((double) width * height))));
                    decoder.setTargetSize(Math.max(1, (int) Math.round(width * scale)),
                            Math.max(1, (int) Math.round(height * scale)));
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
    }
}
