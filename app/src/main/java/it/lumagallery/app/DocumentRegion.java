package it.lumagallery.app;

final class DocumentRegion {
    record Bounds(int left, int top, int right, int bottom) {
        int width() { return right - left; }
        int height() { return bottom - top; }
    }

    static Bounds find(int[] pixels, int width, int height) {
        if (width < 12 || height < 12) return null;
        int[] levels = new int[pixels.length], histogram = new int[256];
        for (int i = 0; i < pixels.length; i++) {
            int value = luminance(pixels[i]);
            levels[i] = value;
            histogram[value]++;
        }
        int threshold = Math.max(138, Math.min(220, percentile(histogram, pixels.length, 70) + 16));
        boolean[] bright = new boolean[levels.length];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int count = 0, area = 0;
                for (int row = Math.max(0, y - 1); row <= Math.min(height - 1, y + 1); row++) {
                    for (int column = Math.max(0, x - 1); column <= Math.min(width - 1, x + 1); column++) {
                        area++;
                        if (levels[row * width + column] >= threshold) count++;
                    }
                }
                bright[y * width + x] = count * 2 > area;
            }
        }

        int[] queue = new int[bright.length];
        int best = 0;
        Bounds found = null;
        for (int i = 0; i < bright.length; i++) {
            if (!bright[i]) continue;
            int count = enqueue(bright, queue, 0, i);
            int left = width, right = 0, top = height, bottom = 0;
            for (int cursor = 0; cursor < count; cursor++) {
                int index = queue[cursor], x = index % width, y = index / width;
                left = Math.min(left, x);
                right = Math.max(right, x + 1);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y + 1);
                if (x > 0) count = enqueue(bright, queue, count, index - 1);
                if (x < width - 1) count = enqueue(bright, queue, count, index + 1);
                if (y > 0) count = enqueue(bright, queue, count, index - width);
                if (y < height - 1) count = enqueue(bright, queue, count, index + width);
            }
            int w = right - left, h = bottom - top, box = w * h;
            if (count <= best || w < 8 || h < 12 || box < pixels.length * .045
                    || box > pixels.length * .84 || count < box * .54
                    || w > h * 2.2 || h > w * 8.0) continue;
            best = count;
            int mx = Math.max(2, w / 8), my = Math.max(2, h / 12);
            found = new Bounds(Math.max(0, left - mx), Math.max(0, top - my),
                    Math.min(width, right + mx), Math.min(height, bottom + my));
        }
        return found;
    }

    static int luminance(int pixel) {
        return (54 * (pixel >>> 16 & 255) + 183 * (pixel >>> 8 & 255) + 19 * (pixel & 255)) >> 8;
    }

    static int percentile(int[] histogram, int length, int percentile) {
        int wanted = Math.max(1, length * percentile / 100);
        int count = 0;
        for (int i = 0; i < histogram.length; i++) {
            count += histogram[i];
            if (count >= wanted) return i;
        }
        return 255;
    }

    static void enhance(int[] pixels) {
        int[] levels = new int[256];
        for (int pixel : pixels) levels[luminance(pixel)]++;
        int low = percentile(levels, pixels.length, 5);
        int high = Math.max(low + 35, percentile(levels, pixels.length, 94));
        for (int i = 0; i < pixels.length; i++) {
            int gray = Math.max(0, Math.min(255, (luminance(pixels[i]) - low) * 255 / (high - low)));
            pixels[i] = 0xff000000 | gray * 0x010101;
        }
    }

    private static int enqueue(boolean[] bright, int[] queue, int count, int index) {
        if (!bright[index]) return count;
        bright[index] = false;
        queue[count] = index;
        return count + 1;
    }

    private DocumentRegion() { }
}
