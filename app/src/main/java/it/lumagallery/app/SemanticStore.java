package it.lumagallery.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.HashMap;
import java.util.Map;

final class SemanticStore extends SQLiteOpenHelper {
    record Entry(String revision, byte[] vectors) { }

    SemanticStore(Context context) {
        super(context, "siglip2-int8-v1.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE visual (uri TEXT PRIMARY KEY, revision TEXT NOT NULL, vectors BLOB NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException("Versione indice visivo inattesa");
    }

    Map<String, Entry> read() {
        var result = new HashMap<String, Entry>();
        try (var cursor = getReadableDatabase().rawQuery("SELECT uri, revision, vectors FROM visual", null)) {
            while (cursor.moveToNext()) {
                byte[] vector = cursor.getBlob(2);
                if (vector.length > 0 && vector.length <= SemanticVectors.SIZE * SemanticVectors.FRAMES
                        && vector.length % SemanticVectors.SIZE == 0)
                    result.put(cursor.getString(0), new Entry(cursor.getString(1), vector));
            }
        }
        return result;
    }

    void save(GalleryStore.Media media, byte[] vectors) {
        var row = new ContentValues();
        row.put("uri", media.key());
        row.put("revision", media.revision());
        row.put("vectors", vectors);
        if (getWritableDatabase().insertWithOnConflict("visual", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0)
            throw new IllegalStateException("Indice visivo non scritto");
    }
}
