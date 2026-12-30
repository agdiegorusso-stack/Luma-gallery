package it.lumagallery.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class SiglipModel implements AutoCloseable {
    private static final int SIDE = 224, PIXELS = SIDE * SIDE;
    private static final String TEXT = "text_model_int8.onnx", VISION = "vision_model_int8.onnx";
    private static final Set<String> OUTPUT = Set.of("pooler_output");
    private final Context context;
    private OrtEnvironment runtime;
    private OrtSession text, vision;
    private SiglipTokenizer tokenizer;

    SiglipModel(Context context) { this.context = context; }

    float[][] text(String... phrases) throws IOException, OrtException {
        if (tokenizer == null) tokenizer = new SiglipTokenizer(context.getAssets().open("semantic/tokenizer.bin"));
        if (text == null) text = open(TEXT);
        long[] tokens = new long[phrases.length * 64];
        for (int i = 0; i < phrases.length; i++) {
            long[] phrase = tokenizer.encode(phrases[i]);
            System.arraycopy(phrase, 0, tokens, i * phrase.length, phrase.length);
        }
        try (OnnxTensor input = OnnxTensor.createTensor(runtime, LongBuffer.wrap(tokens),
                new long[]{phrases.length, 64});
             var result = text.run(Map.of("input_ids", input), OUTPUT)) {
            float[][] vectors = (float[][]) result.get(0).getValue();
            for (float[] vector : vectors) SemanticVectors.unit(vector);
            return vectors;
        }
    }

    byte[] media(GalleryStore.Media media) throws IOException, OrtException {
        if (vision == null) vision = open(VISION);
        if (!media.video()) {
            Bitmap image = VisionIndex.decode(context, media.uri(), 512, 262_144);
            try { return image(image); }
            finally { image.recycle(); }
        }
        return video(media);
    }

    private byte[] video(GalleryStore.Media media) throws IOException, OrtException {
        byte[] vectors = new byte[SemanticVectors.SIZE * SemanticVectors.FRAMES];
        int pos = 0;
        try (var retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(context, media.uri());
            var params = new MediaMetadataRetriever.BitmapParams();
            params.setPreferredConfig(Bitmap.Config.ARGB_8888);
            long durationUs = media.duration() * 1000L;
            Set<Long> timestamps = new HashSet<>();
            for (double fraction : new double[]{.15, .50, .85}) {
                long time = (long) (durationUs * fraction);
                if (!timestamps.add(time)) continue;
                Bitmap frame = retriever.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST,
                        SIDE * 2, SIDE * 2, params);
                if (frame == null) continue;
                try {
                    byte[] vector = image(frame);
                    System.arraycopy(vector, 0, vectors, pos, vector.length);
                    pos += vector.length;
                } finally { frame.recycle(); }
            }
        }
        if (pos == 0) throw new IOException("Video senza fotogrammi leggibili");
        return Arrays.copyOf(vectors, pos);
    }

    private byte[] image(Bitmap source) throws OrtException {
        Bitmap square = Bitmap.createScaledBitmap(source, SIDE, SIDE, true);
        int[] pixels = new int[PIXELS];
        try { square.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE); }
        finally { if (square != source) square.recycle(); }
        float[] values = new float[3 * PIXELS];
        for (int i = 0; i < PIXELS; i++) {
            int rgb = pixels[i];
            values[i] = ((rgb >> 16) & 255) / 127.5f - 1;
            values[i + PIXELS] = ((rgb >> 8) & 255) / 127.5f - 1;
            values[i + 2 * PIXELS] = (rgb & 255) / 127.5f - 1;
        }
        try (OnnxTensor input = OnnxTensor.createTensor(runtime, FloatBuffer.wrap(values),
                new long[]{1, 3, SIDE, SIDE})) {
            return SemanticVectors.pack(run(vision, "pixel_values", input));
        }
    }

    private float[] run(OrtSession session, String name, OnnxTensor input) throws OrtException {
        try (var result = session.run(Map.of(name, input), OUTPUT)) {
            return ((float[][]) result.get(0).getValue())[0];
        }
    }

    private OrtSession open(String name) throws IOException, OrtException {
        File weights = localAsset(context, name);
        if (runtime == null) runtime = OrtEnvironment.getEnvironment();
        try (var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(name.equals(TEXT) ? 2 : 3);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            return runtime.createSession(weights.getAbsolutePath(), options);
        }
    }

    private static synchronized File localAsset(Context context, String name) throws IOException {
        File folder = new File(context.getNoBackupFilesDir(), "siglip2-int8-v1");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cartella modelli non disponibile");
        File file = new File(folder, name);
        if (file.isFile() && file.length() > 0) return file;
        File temporary = new File(folder, name + ".part");
        try {
            try (var input = context.getAssets().open("semantic/" + name);
                 var output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[256 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            }
            if (!temporary.renameTo(file)) throw new IOException("Impossibile salvare il modello");
        } finally { if (temporary.exists()) temporary.delete(); }
        return file;
    }

    @Override public void close() throws OrtException {
        try { if (text != null) text.close(); }
        finally { if (vision != null) vision.close(); }
    }
}
