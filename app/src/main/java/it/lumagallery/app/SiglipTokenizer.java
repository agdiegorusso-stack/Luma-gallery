package it.lumagallery.app;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

final class SiglipTokenizer {
    private static final int LENGTH = 64;
    private final int[] characters, characterIds, byteIds = new int[256], ranks, replacements;
    private final long[] pairs;

    SiglipTokenizer(InputStream source) throws IOException {
        try (var input = new DataInputStream(new BufferedInputStream(source))) {
            int characterCount = input.readInt(), mergeCount = input.readInt();
            if (characterCount < 1 || characterCount > 256000 || mergeCount < 1 || mergeCount > 1000000)
                throw new IOException("Vocabolario non valido");
            characters = new int[characterCount];
            characterIds = new int[characterCount];
            for (int i = 0; i < characterCount; i++) {
                characters[i] = input.readInt();
                characterIds[i] = input.readInt();
            }
            for (int i = 0; i < byteIds.length; i++) byteIds[i] = input.readInt();
            pairs = new long[mergeCount];
            ranks = new int[mergeCount];
            replacements = new int[mergeCount];
            for (int i = 0; i < mergeCount; i++) {
                pairs[i] = input.readLong();
                ranks[i] = input.readInt();
                replacements[i] = input.readInt();
            }
        }
    }

    long[] encode(String sentence) {
        String normalized = sentence.trim().toLowerCase(Locale.ROOT).replace(' ', '▁');
        int[] codePoints = normalized.codePoints().limit(512).toArray();
        int[] tokens = new int[codePoints.length * 4];
        int count = 0;
        for (int point : codePoints) {
            int position = Arrays.binarySearch(characters, point);
            if (position >= 0) tokens[count++] = characterIds[position];
            else {
                String character = new String(Character.toChars(point));
                for (byte value : character.getBytes(StandardCharsets.UTF_8))
                    tokens[count++] = byteIds[value & 255];
            }
        }
        while (count > 1) {
            int bestRank = Integer.MAX_VALUE, bestPosition = -1, replacement = -1;
            for (int i = 0; i < count - 1; i++) {
                long pair = ((long) tokens[i] << 18) | tokens[i + 1];
                int match = Arrays.binarySearch(pairs, pair);
                if (match >= 0 && ranks[match] < bestRank) {
                    bestRank = ranks[match];
                    bestPosition = i;
                    replacement = replacements[match];
                }
            }
            if (bestPosition < 0) break;
            tokens[bestPosition] = replacement;
            System.arraycopy(tokens, bestPosition + 2, tokens, bestPosition + 1, count - bestPosition - 2);
            count--;
        }
        long[] ids = new long[LENGTH];
        int used = Math.min(count, LENGTH - 1);
        for (int i = 0; i < used; i++) ids[i] = tokens[i];
        ids[used] = 1; // EOS. Zero is the right-padding token.
        return ids;
    }
}
