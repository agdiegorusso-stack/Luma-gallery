package it.lumagallery.app;

import android.app.AlertDialog;
import android.graphics.*;
import android.view.View;
import android.widget.*;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.segmentation.Segmentation;
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.*;

final class PhotoEditor {
    private record Settings(int rotate, boolean flip, float aspect, int color, boolean transparent) { }
    private record Levels(float brightness, float contrast, float saturation) {
        private static final Levels DEFAULT = new Levels(0, 1, 1);
    }

    private final MainActivity activity;
    private final GalleryStore store;
    private final ExecutorService work;
    private final LinearLayout root;
    private final GalleryStore.Media media;
    private final Runnable back;
    private Bitmap original;
    private Bitmap mask;
    private ImageView preview;
    private TextView state;
    private Settings settings = new Settings(0, false, 0, 0, false);
    private Levels levels = Levels.DEFAULT;
    private boolean processing;

    PhotoEditor(MainActivity activity, GalleryStore store, ExecutorService work, LinearLayout root,
                GalleryStore.Media media, Runnable back) {
        this.activity = activity;
        this.store = store;
        this.work = work;
        this.root = root;
        this.media = media;
        this.back = back;
    }

    void show() {
        LinearLayout header = activity.row();
        header.setPadding(activity.dp(13), activity.dp(8), activity.dp(13), activity.dp(8));
        activity.add(header, activity.button("‹ Indietro", false, back));
        TextView title = activity.text("Modifica foto", 22, MainActivity.INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);
        preview = new ImageView(activity);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setBackground(new Checker());
        preview.setContentDescription("Anteprima della modifica");
        root.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        state = activity.text("Apertura foto…", 13, MainActivity.MUTED);
        state.setPadding(activity.dp(13), 0, activity.dp(13), 0);
        state.setMinHeight(activity.dp(30));
        root.addView(state);

        LinearLayout edits = activity.row();
        activity.add(edits, activity.button("Ruota", false, () -> {
            settings = new Settings((settings.rotate() + 90) % 360, settings.flip(), settings.aspect(),
                    settings.color(), settings.transparent());
            update();
        }));
        activity.add(edits, activity.button("Specchia", false, () -> {
            settings = new Settings(settings.rotate(), !settings.flip(), settings.aspect(),
                    settings.color(), settings.transparent());
            update();
        }));
        activity.add(edits, activity.button("Ritaglia", false, this::crop));
        activity.add(edits, activity.button("Colore", false, this::colors));
        activity.add(edits, activity.button("Regola", false, this::adjust));
        root.addView(scroller(edits));
        LinearLayout actions = activity.row();
        activity.add(actions, activity.button("Scontorna persona", false, this::background));
        activity.add(actions, activity.button("Salva copia", true, this::exportMenu));
        root.addView(scroller(actions));

        work.execute(() -> {
            try {
                Bitmap decoded = VisionIndex.decode(activity, media.uri(), 1050, 950_000);
                activity.onMain(() -> { original = decoded; update(); });
            } catch (IOException | RuntimeException error) {
                activity.onMain(() -> state.setText("Impossibile aprire questa foto"));
            }
        });
    }

    private View scroller(LinearLayout content) {
        HorizontalScrollView bar = new HorizontalScrollView(activity);
        bar.setHorizontalScrollBarEnabled(false);
        content.setPadding(activity.dp(12), 0, activity.dp(4), activity.dp(7));
        bar.addView(content);
        return bar;
    }

    private void update() {
        if (original == null) return;
        Bitmap display = compose(original, settings, levels, mask);
        preview.setImageBitmap(display);
        String style = switch (settings.color()) {
            case 1 -> "Miglioramento automatico"; case 2 -> "Bianco e nero"; case 3 -> "Caldo"; default -> "";
        };
        state.setText((settings.transparent() ? "Sfondo trasparente" : "")
                + (settings.transparent() && !style.isEmpty() ? " · " : "") + style);
    }

    private void crop() {
        String[] labels = {"Originale", "Quadrato 1:1", "Orizzontale 4:3", "Orizzontale 16:9", "Verticale 4:5", "Verticale 9:16"};
        float[] ratios = {0, 1, 4 / 3f, 16 / 9f, 4 / 5f, 9 / 16f};
        new AlertDialog.Builder(activity).setTitle("Ritaglio centrato").setItems(labels, (dialog, which) -> {
            settings = new Settings(settings.rotate(), settings.flip(), ratios[which], settings.color(), settings.transparent());
            update();
        }).show();
    }

    private void colors() {
        String[] names = {"Originale", "Miglioramento automatico", "Bianco e nero", "Toni caldi"};
        new AlertDialog.Builder(activity).setTitle("Colore").setSingleChoiceItems(names, settings.color(), (dialog, which) -> {
            settings = new Settings(settings.rotate(), settings.flip(), settings.aspect(), which, settings.transparent());
            update();
            dialog.dismiss();
        }).show();
    }

    private void adjust() {
        LinearLayout fields = activity.column();
        fields.setPadding(activity.dp(21), activity.dp(4), activity.dp(21), 0);
        SeekBar brightness = slider(fields, "Luminosità", Math.round(levels.brightness() + 50));
        SeekBar contrast = slider(fields, "Contrasto", Math.round((levels.contrast() - .5f) * 100));
        SeekBar saturation = slider(fields, "Saturazione", Math.round(levels.saturation() * 50));
        new AlertDialog.Builder(activity).setTitle("Regola foto").setView(fields)
                .setPositiveButton("Applica", (dialog, which) -> {
                    levels = new Levels(brightness.getProgress() - 50, .5f + contrast.getProgress() / 100f,
                            saturation.getProgress() / 50f);
                    update();
                })
                .setNeutralButton("Ripristina", (dialog, which) -> { levels = Levels.DEFAULT; update(); })
                .setNegativeButton("Annulla", null).show();
    }

    private SeekBar slider(LinearLayout fields, String label, int progress) {
        TextView text = activity.text(label, 14, MainActivity.MUTED);
        SeekBar control = new SeekBar(activity);
        control.setContentDescription(label);
        control.setMax(100);
        control.setProgress(progress);
        fields.addView(text);
        fields.addView(control);
        return control;
    }

    private void background() {
        if (processing || original == null) return;
        if (settings.transparent() || mask != null) { setTransparent(!settings.transparent()); return; }
        processing = true;
        state.setText("Rilevamento della persona…");
        work.execute(() -> {
            try (var segmenter = Segmentation.getClient(new SelfieSegmenterOptions.Builder()
                    .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).enableRawSizeMask().build())) {
                var result = Tasks.await(segmenter.process(InputImage.fromBitmap(original, 0)));
                ByteBuffer confidence = result.getBuffer();
                int width = result.getWidth(), height = result.getHeight();
                int[] pixels = new int[width * height];
                int foreground = 0;
                for (int i = 0; i < pixels.length; i++) {
                    float value = confidence.getFloat();
                    if (value > 0.65f) foreground++;
                    float alpha = Math.max(0, Math.min(1, (value - 0.15f) / 0.7f));
                    pixels[i] = (Math.round(255 * alpha) << 24) | 0xffffff;
                }
                Bitmap alpha = foreground < pixels.length * 0.015f ? null
                        : Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
                activity.onMain(() -> {
                    processing = false;
                    mask = alpha;
                    if (alpha == null) state.setText("Nessuna persona rilevata");
                    else setTransparent(true);
                });
            } catch (Exception error) {
                activity.onMain(() -> { processing = false; state.setText("Scontorno non disponibile"); });
            }
        });
    }

    private void setTransparent(boolean enabled) {
        settings = new Settings(settings.rotate(), settings.flip(), settings.aspect(), settings.color(), enabled);
        update();
    }

    private void exportMenu() {
        if (processing || original == null) return;
        String[] sizes = {"Alta qualità · fino a 4096 px", "Condivisione · fino a 1920 px", "Compatta · fino a 1080 px"};
        new AlertDialog.Builder(activity).setTitle(settings.transparent() ? "Salva PNG trasparente" : "Salva JPEG senza metadati")
                .setItems(sizes, (dialog, which) -> save(which)).setNegativeButton("Annulla", null).show();
    }

    private void save(int preset) {
        int[] sides = {4096, 1920, 1080};
        int[] budgets = {12_000_000, 3_700_000, 1_170_000};
        int[] quality = {94, 86, 74};
        Settings chosen = settings;
        Levels chosenLevels = levels;
        Bitmap alpha = mask;
        processing = true;
        state.setText("Salvataggio copia…");
        work.execute(() -> {
            try {
                Bitmap full = VisionIndex.decode(activity, media.uri(), sides[preset], budgets[preset]);
                Bitmap image = compose(full, chosen, chosenLevels, alpha);
                boolean png = chosen.transparent();
                String name = "Luma-" + System.currentTimeMillis() + (png ? ".png" : ".jpg");
                store.write(false, name, png ? "image/png" : "image/jpeg", "Luma Edits", output -> {
                    if (!image.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG,
                            quality[preset], output)) throw new IOException("Codifica non riuscita");
                });
                activity.onMain(() -> {
                    processing = false;
                    state.setText("Salvata in Luma Edits");
                    activity.toast("Copia salvata");
                });
            } catch (Exception error) {
                activity.onMain(() -> { processing = false; state.setText("Salvataggio non riuscito"); });
            }
        });
    }

    private static Bitmap compose(Bitmap source, Settings edit, Levels levels, Bitmap alpha) {
        int width = source.getWidth(), height = source.getHeight();
        boolean swap = edit.rotate() % 180 != 0;
        int rotatedWidth = swap ? height : width, rotatedHeight = swap ? width : height;
        int outWidth = rotatedWidth, outHeight = rotatedHeight;
        if (edit.aspect() > 0) {
            if (rotatedWidth / (float) rotatedHeight > edit.aspect())
                outWidth = Math.max(1, Math.round(rotatedHeight * edit.aspect()));
            else outHeight = Math.max(1, Math.round(rotatedWidth / edit.aspect()));
        }
        Bitmap rendered = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(rendered);
        if (!edit.transparent()) canvas.drawColor(Color.WHITE);
        canvas.translate(outWidth / 2f, outHeight / 2f);
        if (edit.flip()) canvas.scale(-1, 1);
        canvas.rotate(edit.rotate());
        canvas.translate(-width / 2f, -height / 2f);

        Paint draw = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        ColorMatrix color = colorMatrix(source, edit.color());
        if (color == null) color = new ColorMatrix();
        if (!Levels.DEFAULT.equals(levels)) {
            float contrast = levels.contrast(), offset = (1 - contrast) * 127.5f + levels.brightness();
            ColorMatrix saturation = new ColorMatrix();
            saturation.setSaturation(levels.saturation());
            color.postConcat(saturation);
            color.postConcat(new ColorMatrix(new float[]{
                    contrast,0,0,0,offset, 0,contrast,0,0,offset, 0,0,contrast,0,offset, 0,0,0,1,0}));
        }
        draw.setColorFilter(new ColorMatrixColorFilter(color));
        canvas.drawBitmap(source, null, new Rect(0, 0, width, height), draw);
        if (edit.transparent() && alpha != null) {
            draw.setColorFilter(null);
            draw.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            canvas.drawBitmap(alpha, null, new Rect(0, 0, width, height), draw);
        }
        return rendered;
    }

    private static ColorMatrix colorMatrix(Bitmap bitmap, int mode) {
        if (mode == 0) return null;
        ColorMatrix matrix = new ColorMatrix();
        if (mode == 2) matrix.setSaturation(0);
        else if (mode == 3) matrix.set(new float[]{
                1.04f,0,0,0,8, 0,1.01f,0,0,2, 0,0,.94f,0,-4, 0,0,0,1,0});
        else {
            int[] histogram = new int[256];
            int count = 0;
            for (int y = 0; y < bitmap.getHeight(); y += Math.max(1, bitmap.getHeight() / 45)) {
                for (int x = 0; x < bitmap.getWidth(); x += Math.max(1, bitmap.getWidth() / 45)) {
                    int pixel = bitmap.getPixel(x, y);
                    int light = (54 * Color.red(pixel) + 183 * Color.green(pixel) + 19 * Color.blue(pixel)) / 256;
                    histogram[light]++;
                    count++;
                }
            }
            int low = 0, high = 255, left = 0, right = 0;
            while (low < 254 && (left += histogram[low]) < count * 0.03f) low++;
            while (high > 1 && (right += histogram[high]) < count * 0.03f) high--;
            float scale = Math.max(1, Math.min(1.27f, 243f / Math.max(65, high - low)));
            float offset = Math.max(-30, Math.min(22, 12 - low * scale));
            matrix.set(new float[]{
                    scale,0,0,0,offset, 0,scale,0,0,offset, 0,0,scale,0,offset, 0,0,0,1,0});
        }
        return matrix;
    }

    private static final class Checker extends android.graphics.drawable.Drawable {
        private final Paint paint = new Paint();
        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            canvas.drawColor(0xff131518);
            paint.setColor(0xff1b1d22);
            int side = 22;
            for (int y = bounds.top; y < bounds.bottom; y += side) {
                int offset = ((y - bounds.top) / side) % 2 * side;
                for (int x = bounds.left + offset; x < bounds.right; x += 2 * side)
                    canvas.drawRect(x, y, Math.min(x + side, bounds.right), Math.min(y + side, bounds.bottom), paint);
            }
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
