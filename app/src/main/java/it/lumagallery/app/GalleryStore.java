package it.lumagallery.app;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;

final class GalleryStore {
    record Media(Uri uri, String name, String mime, String folder, long time, long added,
                 long modified, long bytes, int width, int height, long duration,
                 boolean video, boolean favorite) {
        String key() { return uri.toString(); }
        String revision() { return added + ":" + modified + ":" + bytes + ":" + width + ":" + height; }
    }

    private final ContentResolver resolver;

    GalleryStore(ContentResolver resolver) { this.resolver = resolver; }

    List<Media> list(boolean trash) {
        ArrayList<Media> result = new ArrayList<>();
        read(false, trash, result);
        read(true, trash, result);
        result.sort(Comparator.comparingLong(Media::time).reversed().thenComparing(Media::key));
        return result;
    }

    private void read(boolean video, boolean trash, List<Media> result) {
        Uri collection = collection(MediaStore.VOLUME_EXTERNAL, video);
        String[] columns = {MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.MIME_TYPE,
                MediaColumns.RELATIVE_PATH, MediaColumns.DATE_TAKEN, MediaColumns.DATE_ADDED,
                MediaColumns.DATE_MODIFIED, MediaColumns.SIZE, MediaColumns.WIDTH, MediaColumns.HEIGHT,
                MediaColumns.VOLUME_NAME, MediaColumns.IS_FAVORITE,
                video ? MediaColumns.DURATION : MediaColumns._ID};
        Bundle args = new Bundle();
        args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, trash ? MediaStore.MATCH_ONLY : MediaStore.MATCH_EXCLUDE);
        try (Cursor cursor = resolver.query(collection, columns, args, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                String volume = cursor.getString(10);
                if (volume == null) volume = MediaStore.VOLUME_EXTERNAL_PRIMARY;
                Uri uri = ContentUris.withAppendedId(collection(volume, video), cursor.getLong(0));
                long added = cursor.getLong(5);
                long date = cursor.getLong(4);
                result.add(new Media(uri, Objects.requireNonNullElse(cursor.getString(1), "Senza nome"),
                        Objects.requireNonNullElse(cursor.getString(2), video ? "video/*" : "image/*"),
                        Objects.requireNonNullElse(cursor.getString(3), ""), date > 0 ? date : 1000 * added,
                        added, cursor.getLong(6), cursor.getLong(7), cursor.getInt(8), cursor.getInt(9),
                        video ? cursor.getLong(12) : 0, video, cursor.getInt(11) == 1));
            }
        } catch (SecurityException denied) {
            // Android can grant access to only one of the two media types.
        }
    }

    private static Uri collection(String volume, boolean video) {
        return video ? MediaStore.Video.Media.getContentUri(volume)
                : MediaStore.Images.Media.getContentUri(volume);
    }

    Uri copy(Media media, String album) throws IOException {
        return write(media.video, media.name, media.mime, album, output -> {
            try (InputStream input = resolver.openInputStream(media.uri)) {
                if (input == null) throw new IOException("File non leggibile");
                byte[] buffer = new byte[128 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
        });
    }

    Uri write(boolean video, String name, String mime, String album, Writer writer) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaColumns.DISPLAY_NAME, name);
        values.put(MediaColumns.MIME_TYPE, mime);
        values.put(MediaColumns.RELATIVE_PATH, path(video, album));
        values.put(MediaColumns.IS_PENDING, 1);
        Uri target = resolver.insert(collection(MediaStore.VOLUME_EXTERNAL_PRIMARY, video), values);
        if (target == null) throw new IOException("Impossibile creare il file");
        boolean complete = false;
        try {
            try (OutputStream output = resolver.openOutputStream(target, "w")) {
                if (output == null) throw new IOException("Impossibile aprire la destinazione");
                writer.write(output);
            }
            ContentValues publish = new ContentValues();
            publish.put(MediaColumns.IS_PENDING, 0);
            if (resolver.update(target, publish, null, null) != 1) throw new IOException("Salvataggio incompleto");
            complete = true;
            return target;
        } finally {
            if (!complete) resolver.delete(target, null, null);
        }
    }

    static String path(boolean video, String album) {
        return (video ? "Movies/" : "Pictures/") + album + "/";
    }

    void update(Media media, String column, String value) throws IOException {
        ContentValues values = new ContentValues();
        values.put(column, value);
        if (resolver.update(media.uri, values, null, null) != 1) throw new IOException("Modifica incompleta");
    }

    String digest(Media media) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[128 * 1024];
        try (InputStream input = resolver.openInputStream(media.uri)) {
            if (input == null) throw new IOException("File non leggibile");
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                sha.update(buffer, 0, count);
            }
        }
        return Base64.getEncoder().encodeToString(sha.digest());
    }

    interface Writer { void write(OutputStream output) throws IOException; }
}
