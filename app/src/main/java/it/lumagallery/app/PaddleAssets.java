package it.lumagallery.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

final class PaddleAssets implements AutoCloseable {
    private final Context context;
    private PaddleDocumentOcr engine;
    private boolean unavailable;

    PaddleAssets(Context context) { this.context = context; }

    String read(Bitmap image) {
        if (unavailable) return "";
        try {
            if (engine == null) engine = new PaddleDocumentOcr(
                    extract(context, "det_inference.onnx").getAbsolutePath(),
                    extract(context, "rec_inference.onnx").getAbsolutePath(),
                    context.getAssets().open("document_ocr/characters.txt"));
        } catch (Exception | LinkageError failure) {
            unavailable = true;
            Log.w("LumaGallery", "Avvio OCR documenti", failure);
            return "";
        }
        try {
            int w = image.getWidth(), h = image.getHeight();
            int[] pixels = new int[w * h];
            image.getPixels(pixels, 0, w, 0, 0, w, h);
            return engine.recognize(pixels, w, h);
        } catch (Exception failure) {
            Log.w("LumaGallery", "Lettura OCR documenti", failure);
            return "";
        }
    }

    private static synchronized File extract(Context context, String name) throws IOException {
        File folder = new File(context.getNoBackupFilesDir(), "ppocr-v6-small");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cartella OCR non disponibile");
        File result = new File(folder, name);
        if (result.isFile() && result.length() > 0) return result;
        File partial = new File(folder, name + ".part");
        try {
            try (var input = context.getAssets().open("document_ocr/" + name);
                 var output = new FileOutputStream(partial)) {
                byte[] buffer = new byte[128 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            }
            if (!partial.renameTo(result)) throw new IOException("Impossibile salvare il modello OCR");
        } finally { if (partial.exists()) partial.delete(); }
        return result;
    }

    @Override public void close() {
        if (engine == null) return;
        try { engine.close(); }
        catch (Exception failure) { Log.w("LumaGallery", "Chiusura OCR documenti", failure); }
    }
}
