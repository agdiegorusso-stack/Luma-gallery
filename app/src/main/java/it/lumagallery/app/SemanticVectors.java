package it.lumagallery.app;

final class SemanticVectors {
    static final int SIZE = 768;
    static final int FRAMES = 3;
    static final float MIN_SCORE = 0.060f;

    static byte[] pack(float[] embedding) {
        if (embedding.length != SIZE) throw new IllegalArgumentException("Dimensione del modello inattesa");
        float peak = 0;
        for (float value : embedding) peak = Math.max(peak, Math.abs(value));
        if (!(peak > 0) || !Float.isFinite(peak)) throw new IllegalArgumentException("Vettore non valido");
        byte[] packed = new byte[SIZE];
        for (int i = 0; i < SIZE; i++) packed[i] = (byte) Math.round(127 * embedding[i] / peak);
        return packed;
    }

    static float[] unit(float[] values) {
        if (values.length != SIZE) throw new IllegalArgumentException("Dimensione del modello inattesa");
        double sum = 0;
        for (float value : values) sum += (double) value * value;
        if (!(sum > 0) || !Double.isFinite(sum)) throw new IllegalArgumentException("Vettore non valido");
        float inverse = (float) (1 / Math.sqrt(sum));
        for (int i = 0; i < SIZE; i++) values[i] *= inverse;
        return values;
    }

    static float similarity(float[] query, byte[] candidates) {
        float best = -1;
        for (int offset = 0; offset + SIZE <= candidates.length; offset += SIZE) {
            float dot = 0;
            int sum = 0;
            for (int i = 0; i < SIZE; i++) {
                int value = candidates[offset + i];
                dot += value * query[i];
                sum += value * value;
            }
            if (sum > 0) best = Math.max(best, dot / (float) Math.sqrt(sum));
        }
        return best;
    }

    static float cutoff(float best) {
        return Math.max(MIN_SCORE, best - (best < .085f ? .016f : .034f));
    }

    static final String[] BACKGROUND = {
            "una foto generica", "una schermata di un’applicazione", "un modulo da compilare",
            "una pagina con scritte", "un menu con pulsanti e icone",
            "una fotografia senza un soggetto specifico", "una bevanda in una tazza"
    };

    record Profile(float[] requested, float[][] alternatives) {
        float score(byte[] candidates) {
            float best = -1;
            for (int offset = 0; offset + SIZE <= candidates.length; offset += SIZE) {
                int sum = 0;
                for (int i = 0; i < SIZE; i++) {
                    int value = candidates[offset + i];
                    sum += value * value;
                }
                if (sum == 0) continue;
                float norm = (float) Math.sqrt(sum);
                float match = dot(requested, candidates, offset) / norm;
                if (match < MIN_SCORE) continue;
                float unrelated = -1;
                for (float[] alternative : alternatives)
                    unrelated = Math.max(unrelated, dot(alternative, candidates, offset) / norm);
                float margin = match - unrelated;
                if (margin >= .008f) best = Math.max(best, match + .5f * margin);
            }
            return best;
        }
    }

    static Profile profile(float[] direct, float[] wrapped, float[][] background) {
        float[] requested = new float[SIZE];
        for (int i = 0; i < SIZE; i++) requested[i] = (direct[i] + wrapped[i]) * .5f;
        float[] direction = unit(requested.clone());
        var alternatives = new java.util.ArrayList<float[]>();
        for (float[] reference : background) {
            float similarity = 0;
            for (int i = 0; i < SIZE; i++) similarity += direction[i] * reference[i];
            if (similarity < .92f) alternatives.add(reference);
        }
        if (alternatives.isEmpty()) java.util.Collections.addAll(alternatives, background);
        return new Profile(requested, alternatives.toArray(new float[0][]));
    }

    private static float dot(float[] vector, byte[] candidates, int offset) {
        float score = 0;
        for (int i = 0; i < SIZE; i++) score += vector[i] * candidates[offset + i];
        return score;
    }

    private SemanticVectors() { }
}
