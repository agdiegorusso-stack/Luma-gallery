package it.lumagallery.app;

import android.content.Context;
import android.media.*;
import android.net.Uri;

import java.nio.ByteBuffer;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

final class VideoExport {
    static Uri save(Context context, GalleryStore store, GalleryStore.Media media, long from, long until,
                    boolean mute) throws IOException {
        File temp = File.createTempFile("video-", ".mp4", context.getCacheDir());
        try {
            remux(context, media.uri(), temp, from * 1000, until * 1000, mute);
            return store.write(true, "Luma-" + System.currentTimeMillis() + ".mp4", "video/mp4",
                    "Luma Edits", output -> Files.copy(temp.toPath(), output));
        } finally {
            temp.delete();
        }
    }

    private static void remux(Context context, Uri source, File target, long from, long until,
                              boolean mute) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            extractor.setDataSource(context, source, null);
            muxer = new MediaMuxer(target.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            Map<Integer, Integer> tracks = new HashMap<>();
            int capacity = 2 * 1024 * 1024;
            int videoTrack = -1;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (mime.startsWith("video/") && videoTrack < 0) {
                    videoTrack = i;
                    if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                        muxer.setOrientationHint(format.getInteger(MediaFormat.KEY_ROTATION));
                    }
                    extractor.selectTrack(i);
                } else continue;
                tracks.put(i, muxer.addTrack(format));
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                    capacity = Math.max(capacity, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
            }
            if (videoTrack < 0) throw new IOException("Traccia video assente");
            extractor.seekTo(from, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long base = extractor.getSampleTime();
            if (base < 0 || base >= until) throw new IOException("Intervallo privo di fotogrammi");
            if (!mute) {
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    MediaFormat format = extractor.getTrackFormat(i);
                    String mime = format.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) {
                        tracks.put(i, muxer.addTrack(format));
                        extractor.selectTrack(i);
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                            capacity = Math.max(capacity, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                        break;
                    }
                }
            }
            ByteBuffer buffer = ByteBuffer.allocateDirect(Math.min(32 * 1024 * 1024, capacity));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            muxer.start();
            boolean hasVideo = false;
            while (extractor.getSampleTrackIndex() >= 0) {
                int track = extractor.getSampleTrackIndex();
                long time = extractor.getSampleTime();
                if (time >= base && time <= until && tracks.containsKey(track)) {
                    long size = extractor.getSampleSize();
                    if (size > 32L * 1024 * 1024) throw new IOException("Fotogramma troppo grande");
                    if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect((int) size);
                    buffer.clear();
                    int read = extractor.readSampleData(buffer, 0);
                    if (read < 0) break;
                    int flag = (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    info.set(0, read, time - base, flag);
                    muxer.writeSampleData(tracks.get(track), buffer, info);
                    hasVideo |= track == videoTrack;
                }
                if (time > until + 2_000_000) break;
                extractor.advance();
            }
            if (!hasVideo) throw new IOException("Intervallo privo di fotogrammi");
            muxer.stop();
        } finally {
            extractor.release();
            if (muxer != null) muxer.release();
        }
    }
}
