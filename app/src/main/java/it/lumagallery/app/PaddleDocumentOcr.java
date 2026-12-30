package it.lumagallery.app;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;

/** PP-OCRv6 small detection and CTC recognition for upright documents. */
final class PaddleDocumentOcr implements AutoCloseable {
    private static final int DET_LIMIT = 960, REC_HEIGHT = 48, MAX_LINES = 84;
    private static final float[] MEAN = {.485f, .456f, .406f}, STD = {.229f, .224f, .225f};
    private static final int[] BGR = {0, 8, 16};
    private record Box(int left, int top, int right, int bottom) { }

    private final OrtEnvironment runtime = OrtEnvironment.getEnvironment();
    private final OrtSession detector, reader;
    private final String[] dictionary;

    PaddleDocumentOcr(String detectorPath, String readerPath, InputStream tokens) throws IOException, OrtException {
        var symbols = new ArrayList<String>();
        symbols.add("");
        try (var dictionaryFile = new BufferedReader(new InputStreamReader(tokens, StandardCharsets.UTF_8))) {
            String token;
            while ((token = dictionaryFile.readLine()) != null) symbols.add(token);
        }
        symbols.add(" ");
        dictionary = symbols.toArray(new String[0]);

        try (var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            detector = runtime.createSession(detectorPath, options);
            try { reader = runtime.createSession(readerPath, options); }
            catch (OrtException failure) {
                detector.close();
                throw failure;
            }
        }
    }

    String recognize(int[] pixels, int width, int height) throws OrtException {
        double shrink = Math.min(1, DET_LIMIT / (double) Math.max(width, height));
        int dw = round32(width * shrink), dh = round32(height * shrink);
        float[] values = input(pixels, width, new Box(0, 0, width, height), dw, dh, dw, true);
        float[][] score;
        try (var tensor = OnnxTensor.createTensor(runtime, FloatBuffer.wrap(values), new long[]{1,3,dh,dw});
             var result = detector.run(Map.of("x", tensor))) {
            score = ((float[][][][]) result.get(0).getValue())[0][0];
        }
        var components = boxes(score, width, height);
        var output = new StringBuilder();
        for (Box line : components) {
            String text = read(pixels, width, line);
            if (text.isBlank()) continue;
            if (output.length() > 0) output.append('\n');
            output.append(text);
        }
        return output.toString();
    }

    private String read(int[] pixels, int stride, Box line) throws OrtException {
        int width = line.right() - line.left(), height = line.bottom() - line.top();
        int content = Math.max(1, Math.min(960, (int) Math.ceil(width * (double) REC_HEIGHT / height)));
        int padded = Math.max(64, (content + 31) / 32 * 32);
        float[] inputs = input(pixels, stride, line, content, REC_HEIGHT, padded, false);
        try (var tensor = OnnxTensor.createTensor(runtime, FloatBuffer.wrap(inputs),
                     new long[]{1,3,REC_HEIGHT,padded});
             var result = reader.run(Map.of("x", tensor))) {
            float[][] logits = ((float[][][]) result.get(0).getValue())[0];
            var decoded = new StringBuilder();
            int previous = -1, count = 0;
            float confidence = 0;
            for (float[] step : logits) {
                int best = 0;
                for (int i = 1; i < step.length; i++) if (step[i] > step[best]) best = i;
                if (best > 0 && best != previous && best < dictionary.length) {
                    decoded.append(dictionary[best]);
                    confidence += step[best];
                    count++;
                }
                previous = best;
            }
            return count >= 2 && confidence / count >= .52f ? decoded.toString().trim() : "";
        }
    }

    private static ArrayList<Box> boxes(float[][] image, int width, int height) {
        int h = image.length, w = image[0].length, area = h * w;
        boolean[] visited = new boolean[area];
        int[] queue = new int[area];
        var boxes = new ArrayList<Box>();
        for (int index = 0; index < area; index++) {
            if (visited[index] || image[index / w][index % w] < .2f) continue;
            visited[index] = true;
            queue[0] = index;
            int count = 1, l = w, t = h, r = 0, b = 0;
            float total = 0;
            for (int i = 0; i < count; i++) {
                int at = queue[i], x = at % w, y = at / w;
                l = Math.min(l,x); r = Math.max(r,x + 1);
                t = Math.min(t,y); b = Math.max(b,y + 1);
                total += image[y][x];
                if (x > 0) count = append(image, visited, queue, count, at - 1, w);
                if (x < w - 1) count = append(image, visited, queue, count, at + 1, w);
                if (y > 0) count = append(image, visited, queue, count, at - w, w);
                if (y < h - 1) count = append(image, visited, queue, count, at + w, w);
            }
            int bw = r-l, bh = b-t;
            if (count < 10 || bh < 3 || bw < 4 || bw < bh * 1.1 || total / count < .45f) continue;
            int padding = Math.max(2, Math.round(bw * bh * .7f / (bw + bh)));
            boxes.add(new Box(Math.max(0,l-padding)*width/w, Math.max(0,t-padding)*height/h,
                    Math.min(w,r+padding)*width/w, Math.min(h,b+padding)*height/h));
        }
        boxes.sort(Comparator.comparingInt(Box::top).thenComparingInt(Box::left));
        if (boxes.size() > MAX_LINES) boxes.subList(MAX_LINES, boxes.size()).clear();
        return boxes;
    }

    private static int append(float[][] image, boolean[] flags, int[] queue, int count, int i, int width) {
        if (!flags[i] && image[i / width][i % width] >= .2f) {
            flags[i] = true;
            queue[count++] = i;
        }
        return count;
    }

    private static int round32(double length) { return Math.max(32, (int) Math.round(length / 32) * 32); }

    private static float[] input(int[] pixels, int stride, Box crop,
                                 int width, int height, int padded, boolean detect) {
        int plane = padded * height;
        float[] output = new float[plane * 3];
        double dx = (crop.right() - crop.left()) / (double) width;
        double dy = (crop.bottom() - crop.top()) / (double) height;
        for (int y = 0; y < height; y++) {
            double sy = Math.max(crop.top(), crop.top() + (y + .5) * dy - .5);
            int y0 = (int) sy, y1 = Math.min(crop.bottom()-1,y0 + 1);
            float fy = (float) (sy - y0);
            for (int x = 0; x < width; x++) {
                double sx = Math.max(crop.left(), crop.left() + (x + .5) * dx - .5);
                int x0 = (int) sx, x1 = Math.min(crop.right()-1,x0 + 1);
                float fx = (float) (sx - x0);
                int a = pixels[y0*stride+x0], b = pixels[y0*stride+x1],
                        c = pixels[y1*stride+x0], d = pixels[y1*stride+x1];
                for (int channel = 0; channel < 3; channel++) {
                    int shift = BGR[channel];
                    float upper = (a >>> shift & 255) * (1-fx) + (b >>> shift & 255) * fx;
                    float lower = (c >>> shift & 255) * (1-fx) + (d >>> shift & 255) * fx;
                    float value = (upper*(1-fy)+lower*fy)/255;
                    output[channel*plane+y*padded+x] = detect ? (value-MEAN[channel])/STD[channel] : value*2-1;
                }
            }
        }
        return output;
    }

    @Override public void close() throws OrtException {
        try { detector.close(); }
        finally { reader.close(); }
    }
}
