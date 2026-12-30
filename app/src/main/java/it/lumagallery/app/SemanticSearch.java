package it.lumagallery.app;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class SemanticSearch {
    private record Request(List<GalleryStore.Media> media) { }
    private record TextVector(String prompt, SemanticVectors.Profile profile) { }

    private float[][] background;

    private final SiglipModel language, images;
    private final SemanticStore store;
    private final Handler handler;
    private final Runnable changed;
    private final ExecutorService languageWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService imageWorker = Executors.newSingleThreadExecutor();
    private final Map<String, SemanticStore.Entry> entries = new ConcurrentHashMap<>();
    private final Map<String, String> attempted = new ConcurrentHashMap<>();
    private volatile Request wanted;
    private volatile String wantedText;
    private volatile TextVector currentText;
    private volatile boolean closed;
    private volatile boolean storeLoaded;
    private boolean scanning, encoding, textFailed, indexFailed;
    private int scanned, pending;

    SemanticSearch(Context context, Handler handler, Runnable changed) {
        this.handler = handler;
        this.changed = changed;
        store = new SemanticStore(context);
        language = new SiglipModel(context);
        images = new SiglipModel(context);
    }

    void request(String subject, String prompt, List<GalleryStore.Media> media) {
        if (closed) return;
        if (!prompt.equals(wantedText)) {
            wantedText = prompt;
            textFailed = false;
            encoding = currentText == null || !prompt.equals(currentText.prompt());
            if (encoding) languageWorker.execute(() -> encode(subject, prompt));
        }
        Request previous = wanted;
        if (previous != null && previous.media().equals(media)) return;
        Request next = new Request(List.copyOf(media));
        wanted = next;
        scanned = 0;
        pending = 0;
        indexFailed = false;
        scanning = !media.isEmpty() && (hasUnindexed(media) || !storeLoaded);
        if (scanning) imageWorker.execute(() -> scan(next));
    }

    private boolean hasUnindexed(List<GalleryStore.Media> media) {
        for (GalleryStore.Media item : media)
            if (!hasCurrent(item) && !item.revision().equals(attempted.get(item.key()))) return true;
        return false;
    }

    private void encode(String subject, String prompt) {
        if (closed || !prompt.equals(wantedText)) return;
        try {
            if (background == null) background = language.text(SemanticVectors.BACKGROUND);
            float[][] phrases = language.text(subject, prompt);
            var profile = SemanticVectors.profile(phrases[0], phrases[1], background);
            post(() -> {
                if (!prompt.equals(wantedText)) return;
                currentText = new TextVector(prompt, profile);
                encoding = false;
                changed.run();
            });
        } catch (Exception | LinkageError failure) {
            Log.w("LumaGallery", "Codifica frase", failure);
            post(() -> {
                if (!prompt.equals(wantedText)) return;
                textFailed = true;
                encoding = false;
                changed.run();
            });
        }
    }

    private void scan(Request request) {
        if (closed || wanted != request) return;
        try {
            if (!storeLoaded) {
                store.read().forEach(entries::putIfAbsent);
                storeLoaded = true;
            }
            List<GalleryStore.Media> remaining = new ArrayList<>();
            for (GalleryStore.Media item : request.media())
                if (!hasCurrent(item) && !item.revision().equals(attempted.get(item.key()))) remaining.add(item);
            int total = remaining.size(), done = 0, successes = 0, failures = 0;
            update(request, 0, total, false, false);
            long last = 0;
            for (GalleryStore.Media item : remaining) {
                if (closed || wanted != request) return;
                try {
                    byte[] vector = images.media(item);
                    store.save(item, vector);
                    entries.put(item.key(), new SemanticStore.Entry(item.revision(), vector));
                    successes++;
                } catch (Exception | LinkageError failure) {
                    Log.w("LumaGallery", "Indicizzazione visiva", failure);
                    failures++;
                    if (successes == 0 && failures == 3) {
                        update(request, done + 1, total, true, true);
                        return;
                    }
                }
                attempted.put(item.key(), item.revision());
                done++;
                long now = SystemClock.elapsedRealtime();
                if (now - last >= 350) {
                    last = now;
                    update(request, done, total, false, false);
                }
            }
            update(request, done, total, true, successes == 0 && failures > 0);
        } catch (RuntimeException failure) {
            Log.w("LumaGallery", "Indice visivo", failure);
            update(request, 0, 0, true, true);
        }
    }

    private boolean hasCurrent(GalleryStore.Media media) {
        SemanticStore.Entry entry = entries.get(media.key());
        return entry != null && entry.revision().equals(media.revision());
    }

    private void update(Request request, int done, int total, boolean finished, boolean failed) {
        post(() -> {
            if (request != wanted) return;
            scanned = done;
            pending = total;
            scanning = !finished;
            indexFailed = failed;
            changed.run();
        });
    }

    float score(String prompt, GalleryStore.Media media) {
        TextVector text = currentText;
        SemanticStore.Entry entry = entries.get(media.key());
        if (text == null || !prompt.equals(text.prompt()) || entry == null
                || !entry.revision().equals(media.revision())) return -1;
        return text.profile().score(entry.vectors());
    }

    boolean working() { return scanning || encoding; }

    String status() {
        if (encoding) return "Preparazione della ricerca visiva…";
        if (scanning) return pending == 0 ? "Caricamento indice visivo…" : "Ricerca visiva " + scanned + " / " + pending;
        if (textFailed || indexFailed) return "Analisi visiva incompleta";
        return "";
    }

    void pause() {
        wanted = null;
        wantedText = null;
        scanning = false;
        encoding = false;
        indexFailed = false;
        textFailed = false;
    }

    private void post(Runnable task) { handler.post(() -> { if (!closed) task.run(); }); }

    void close() {
        closed = true;
        pause();
        languageWorker.execute(() -> close(language));
        imageWorker.execute(() -> {
            close(images);
            store.close();
        });
        languageWorker.shutdown();
        imageWorker.shutdown();
    }

    private static void close(SiglipModel model) {
        try { model.close(); }
        catch (Exception failure) { Log.w("LumaGallery", "Chiusura modello", failure); }
    }
}
