package it.lumagallery.app;

import android.graphics.Bitmap;

final class DocumentImages {
    static Bitmap focus(Bitmap source) {
        int sw = source.getWidth(), sh = source.getHeight();
        float ratio = 128f / Math.max(sw, sh);
        int width = Math.max(1, Math.round(sw * ratio)), height = Math.max(1, Math.round(sh * ratio));
        Bitmap sample = Bitmap.createScaledBitmap(source, width, height, true);
        int[] pixels = new int[width * height];
        sample.getPixels(pixels, 0, width, 0, 0, width, height);
        if (sample != source) sample.recycle();
        DocumentRegion.Bounds region = DocumentRegion.find(pixels, width, height);
        if (region == null) return null;
        int left = region.left() * sw / width, top = region.top() * sh / height;
        int right = region.right() * sw / width, bottom = region.bottom() * sh / height;
        Bitmap crop = Bitmap.createBitmap(source, left, top, right - left, bottom - top);
        try {
            double scale = Math.min(Math.max(1, 720.0 / crop.getWidth()),
                    3000.0 / Math.max(crop.getWidth(), crop.getHeight()));
            int cw = Math.max(1, (int) Math.round(crop.getWidth() * scale));
            int ch = Math.max(1, (int) Math.round(crop.getHeight() * scale));
            Bitmap scaled = Bitmap.createScaledBitmap(crop, cw, ch, true);
            try {
                int[] text = new int[cw * ch];
                scaled.getPixels(text, 0, cw, 0, 0, cw, ch);
                DocumentRegion.enhance(text);
                return Bitmap.createBitmap(text, cw, ch, Bitmap.Config.ARGB_8888);
            } finally { if (scaled != crop) scaled.recycle(); }
        } finally { if (crop != source) crop.recycle(); }
    }

    private DocumentImages() { }
}
