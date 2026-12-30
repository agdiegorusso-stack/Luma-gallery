package it.lumagallery.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.*;
import android.util.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;

import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    static final int BG = 0xff101216, PANEL = 0xff1c2026, INK = 0xfff4f5f1,
            MUTED = 0xffa9afb6, ACCENT = 0xffd8fb91;
    private static final int READ = 20, ACTION = 21;
    private static final String[] NAV = {"Galleria", "Album", "Preferiti", "Strumenti"};
    private static final String[] FILTER = {"Tutti", "Foto", "Video", "Screenshot"};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService queries = Executors.newSingleThreadExecutor();
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService vision = Executors.newSingleThreadExecutor();
    private final ExecutorService previews = Executors.newFixedThreadPool(2);
    private final ThreadPoolExecutor thumbPool = (ThreadPoolExecutor) Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(28 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private final LinkedHashMap<String, GalleryStore.Media> selected = new LinkedHashMap<>();
    private GalleryStore store;
    private VisionIndex index;
    private SemanticSearch semantic;
    private final Map<String, VisionIndex.Entry> indexed = new ConcurrentHashMap<>();
    private final Map<String, String> attemptedIndex = new ConcurrentHashMap<>();
    private List<GalleryStore.Media> all = List.of(), shown = List.of(), viewed = List.of();
    private List<GalleryStore.Media> duplicateRows;
    private boolean similarityView;
    private String album, query = "";
    private int tab, filter, sort, generation, thumbSide, thumbSize, viewPosition = -1;
    private boolean trash, overview = true, loaded, busy, foreground, indexReady, indexing, indexPaused;
    private String indexStatus = "";
    private boolean indexingDocuments;
    private final Map<String, String> attemptedDocuments = new ConcurrentHashMap<>();
    private volatile boolean stopIndex, dead;
    private String workStatus = "";
    private LinearLayout screen, top, selectionBar;
    private EditText search;
    private TextView status, empty, heading;
    private GridView grid;
    private Tiles tiles;
    private VideoView player;
    private Runnable confirmed;
    private final Runnable refreshLater = this::refresh;
    private final Runnable filterLater = this::applyFilter;
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean self) {
            main.removeCallbacks(refreshLater);
            main.postDelayed(refreshLater, 220);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new GalleryStore(getContentResolver());
        index = new VisionIndex(getApplicationContext());
        semantic = new SemanticSearch(getApplicationContext(), main, this::applyFilter);
        setLayout();
        getContentResolver().registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer);
        getContentResolver().registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer);
        run(queries, () -> {
            try { return index.snapshot(); }
            catch (RuntimeException error) {
                Log.w("LumaGallery", "Lettura indice", error);
                return Map.<String, VisionIndex.Entry>of();
            }
        }, value -> {
            value.forEach(indexed::putIfAbsent);
            indexReady = true;
            applyFilter();
        });
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        refresh();
    }

    @Override protected void onStop() {
        foreground = false;
        semantic.pause();
        if (player != null) player.pause();
        stopIndex = true;
        super.onStop();
    }

    @Override protected void onDestroy() {
        dead = true;
        stopIndex = true;
        semantic.close();
        getContentResolver().unregisterContentObserver(observer);
        main.removeCallbacksAndMessages(null);
        stopVideo();
        queries.shutdown();
        work.shutdown();
        vision.shutdown();
        previews.shutdownNow();
        thumbPool.shutdownNow();
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == READ) refresh();
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean partial() {
        return Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                && !(granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO));
    }

    private boolean canRead() {
        if (Build.VERSION.SDK_INT < 33) return granted(Manifest.permission.READ_EXTERNAL_STORAGE);
        return granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) || partial();
    }

    private void requestMedia() {
        String[] permissions;
        if (Build.VERSION.SDK_INT >= 34) permissions = new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        else if (Build.VERSION.SDK_INT >= 33) permissions = new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO};
        else permissions = new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        requestPermissions(permissions, READ);
    }

    private void openSettings() {
        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null)));
    }

    private void refresh() {
        if (dead) return;
        final int ticket = ++generation;
        if (!canRead()) {
            all = List.of();
            loaded = true;
            if (overview) renderOverview(false);
            return;
        }
        boolean currentTrash = trash;
        run(queries, () -> store.list(currentTrash), rows -> {
            if (ticket != generation) return;
            all = rows;
            loaded = true;
            if (overview) {
                if (grid == null || (tab == 1 && album == null) || tab == 3) renderOverview(false);
                else applyFilter();
            }
        });
    }

    int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }

    TextView text(String content, int size, int color) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    GradientDrawable block(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    TextView button(String label, boolean active, Runnable action) {
        TextView view = text(label, 14, active ? BG : INK);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setMinHeight(dp(48));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff),
                block(active ? ACCENT : PANEL, 15), null));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    void add(LinearLayout row, View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMarginEnd(dp(7));
        row.addView(view, params);
    }

    private void setLayout() {
        screen = column();
        screen.setBackgroundColor(BG);
        screen.setOnApplyWindowInsetsListener((view, insets) -> {
            InsetsCompat.apply(view, insets);
            return insets;
        });
        setContentView(screen);
        renderOverview(true);
    }

    private static class InsetsCompat {
        static void apply(View view, WindowInsets insets) {
            android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
        }
    }

    private void clear() {
        if (tracing) restoreTracingWindow();
        tracing = false;
        tracingExitTaps = 0;
        tracingButton = null;
        viewerImage = null;
        viewerBottomBar = null;
        stopVideo();
        screen.removeAllViews();
        grid = null;
        search = null;
        heading = null;
        status = null;
        selectionBar = null;
    }

    private void header(String title, String detail, Runnable back) {
        top = row();
        top.setPadding(dp(16), dp(10), dp(16), dp(10));
        if (back != null) add(top, button("‹ Indietro", false, back));
        LinearLayout words = column();
        heading = text(title, back == null ? 31 : 21, INK);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setMaxLines(1);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(heading);
        if (!detail.isEmpty()) {
            TextView caption = text(detail, 13, MUTED);
            caption.setMaxLines(1);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(caption);
        }
        top.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
        screen.addView(top, new LinearLayout.LayoutParams(-1, -2));
    }

    private void renderOverview(boolean reset) {
        int position = !reset && grid != null ? grid.getFirstVisiblePosition() : 0;
        overview = true;
        viewPosition = -1;
        viewed = List.of();
        clear();
        boolean extra = trash || duplicateRows != null || album != null;
        String title = trash ? "Cestino" : duplicateRows != null ? (similarityView ? "Foto simili" : "Duplicati esatti")
                : album != null ? folderLabel(album) : tab == 0 ? "Luma Gallery" : NAV[tab];
        header(title, "", extra ? this::leaveSpecial : null);
        if (!canRead()) {
            LinearLayout welcome = column();
            welcome.setGravity(Gravity.CENTER);
            welcome.setPadding(dp(26), 0, dp(26), 0);
            TextView body = text("Consenti l’accesso a foto e video per sfogliare, cercare e organizzare i contenuti del telefono.", 16, MUTED);
            body.setGravity(Gravity.CENTER);
            welcome.addView(body);
            View grant = button("Consenti accesso", true, this::requestMedia);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.topMargin = dp(24);
            welcome.addView(grant, params);
            LinearLayout.LayoutParams settingsParams = new LinearLayout.LayoutParams(-2, -2);
            settingsParams.topMargin = dp(8);
            welcome.addView(button("Impostazioni Android", false, this::openSettings), settingsParams);
            screen.addView(welcome, new LinearLayout.LayoutParams(-1, 0, 1));
            return;
        }
        if (partial()) add(top, button("Altre foto", false, this::requestMedia));
        if (tab == 3 && !extra) tools();
        else if (tab == 1 && !extra) albums();
        else gallery(position);
        if (!extra) {
            LinearLayout nav = row();
            nav.setPadding(dp(8), dp(6), dp(8), dp(8));
            for (int i = 0; i < NAV.length; i++) {
                int target = i;
                TextView item = button(NAV[i], tab == i, () -> {
                    dismissKeyboard();
                    selected.clear();
                    pendingCommand = null;
                    selectResults = false;
                    query = "";
                    filter = 0;
                    tab = target;
                    renderOverview(true);
                });
                item.setPadding(dp(2), 0, dp(2), 0);
                LinearLayout.LayoutParams itemParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
                itemParams.setMargins(dp(2), 0, dp(2), 0);
                nav.addView(item, itemParams);
            }
            screen.addView(nav);
        }
    }

    private void gallery(int position) {
        if (!trash && duplicateRows == null) {
            LinearLayout searchRow = row();
            searchRow.setPadding(dp(14), 0, dp(14), dp(7));
            search = new EditText(this);
            search.setSingleLine(true);
            search.setTextSize(15);
            search.setTextColor(INK);
            search.setHintTextColor(MUTED);
            search.setHint("Descrivi una foto o un video");
            search.setPadding(dp(14), 0, dp(14), 0);
            search.setBackground(block(PANEL, 15));
            search.setImeOptions(EditorInfoCompat.SEARCH);
            search.setText(query);
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    query = s.toString();
                    indexPaused = false;
                    selectResults = false;
                    pendingCommand = null;
                    selected.clear();
                    main.removeCallbacks(filterLater);
                    main.postDelayed(filterLater, 115);
                }
                @Override public void afterTextChanged(Editable s) { }
            });
            search.setOnEditorActionListener((v, id, event) -> {
                if (id != EditorInfoCompat.SEARCH) return false;
                dismissKeyboard();
                applyFilter();
                return true;
            });
            searchRow.addView(search, new LinearLayout.LayoutParams(0, dp(48), 1));
            TextView commands = button("Comandi", false, this::commands);
            LinearLayout.LayoutParams commandParams = new LinearLayout.LayoutParams(-2, dp(48));
            commandParams.leftMargin = dp(7);
            searchRow.addView(commands, commandParams);
            screen.addView(searchRow);
            LinearLayout filters = row();
            for (int i = 0; i < FILTER.length; i++) {
                int mode = i;
                add(filters, button(FILTER[i], filter == i, () -> {
                    dismissKeyboard();
                    filter = mode;
                    renderOverview(true);
                }));
            }
            add(filters, button("Ordina", false, this::sortMenu));
            screen.addView(horizontal(filters));
        }
        status = text("", 13, MUTED);
        status.setPadding(dp(15), dp(4), dp(12), dp(4));
        screen.addView(status);
        selectionBar = row();
        screen.addView(horizontal(selectionBar));
        FrameLayout content = new FrameLayout(this);
        grid = new GridView(this);
        int width = getResources().getDisplayMetrics().widthPixels;
        int columns = Math.max(3, Math.min(8, width / dp(112)));
        thumbSide = Math.max(dp(84), (width - dp(12) - dp(4) * (columns - 1)) / columns);
        thumbSize = Math.min(320, thumbSide);
        grid.setNumColumns(columns);
        grid.setVerticalSpacing(dp(4));
        grid.setHorizontalSpacing(dp(4));
        grid.setPadding(dp(6), 0, dp(6), 0);
        grid.setClipToPadding(false);
        grid.setFastScrollEnabled(true);
        empty = text("", 15, MUTED);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(26), 0, dp(26), 0);
        content.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        content.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        screen.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        tiles = new Tiles();
        grid.setAdapter(tiles);
        grid.setOnItemClickListener((parent, cell, pos, id) -> {
            if (!selected.isEmpty()) toggle(shown.get(pos));
            else open(shown, pos);
        });
        grid.setOnItemLongClickListener((parent, cell, pos, id) -> { toggle(shown.get(pos)); return true; });
        grid.setRecyclerListener(v -> {
            if (v.getTag() instanceof Tile tile && tile.pending != null) tile.pending.cancel(false);
        });
        screen.setFocusableInTouchMode(true);
        screen.requestFocus();
        pendingGridPosition = position;
        applyFilter();
    }

    private static class EditorInfoCompat {
        static final int SEARCH = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH;
    }

    private HorizontalScrollView horizontal(LinearLayout child) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        child.setPadding(dp(13), 0, dp(7), dp(5));
        scroll.addView(child);
        return scroll;
    }

    private void applyFilter() {
        if (!overview || grid == null) return;
        int ticket = ++filterGeneration;
        List<GalleryStore.Media> source = duplicateRows != null ? duplicateRows : all;
        String folder = album, entered = query;
        int type = filter, order = sort;
        boolean liked = tab == 2 && !trash, special = trash || duplicateRows != null;
        SemanticQuery description = SemanticQuery.parse(special ? "" : entered);
        boolean contentSearch = !description.subject().isEmpty() && !special;
        String prompt = description.visualPrompt();
        DocumentSearch document = contentSearch ? DocumentSearch.parse(description.subject()) : null;
        GallerySearch.Query lexical = GallerySearch.parse(description.subject());
        run(queries, () -> filterMedia(source, folder, type, order, liked, special, description, lexical, prompt, document),
                output -> {
            if (ticket != filterGeneration || !entered.equals(query) || !overview || grid == null) return;
            shown = output.matches();
            List<GalleryStore.Media> candidates = output.scope();
            if (contentSearch && loaded && foreground && !indexPaused && !candidates.isEmpty()) {
                if (document == null) semantic.request(description.subject(), prompt, candidates);
                else semantic.pause();
                if (indexing && indexingDocuments != (document != null)) stopIndex = true;
                if (indexReady && !indexing && type != 2) startIndex(candidates, null, true, document != null);
            } else semantic.pause();
            if (shown.isEmpty()) {
                String message;
                if (!loaded) message = "Caricamento…";
                else if (contentSearch && (semantic.working() || indexing && type != 2))
                    message = "Ricerca nei contenuti in corso…";
                else if (contentSearch && indexPaused) message = "Ricerca in pausa";
                else if (document != null) message = document.emptyMessage();
                else if (contentSearch || description.hasDate()) message = "Nessun risultato";
                else message = "Nessun elemento in questa vista";
                empty.setText(message);
                empty.setVisibility(View.VISIBLE);
            } else empty.setVisibility(View.GONE);
            if (selectResults && (!contentSearch || !semantic.working() && (!indexing || type == 2))) {
                selectResults = false;
                for (GalleryStore.Media media : shown) selected.put(media.key(), media);
            }
            tiles.notifyDataSetChanged();
            renderSelection();
            if (pendingGridPosition > 0 && !shown.isEmpty()) {
                grid.setSelection(Math.min(pendingGridPosition, shown.size() - 1));
                pendingGridPosition = 0;
            }
            updateStatus();
        });
    }

    private record RankedMedia(GalleryStore.Media media, boolean lexical, float score) { }
    private record FilterResult(List<GalleryStore.Media> scope, List<GalleryStore.Media> matches) { }

    private FilterResult filterMedia(List<GalleryStore.Media> source, String folder, int type, int order, boolean liked,
                                     boolean special, SemanticQuery description, GallerySearch.Query lexical, String prompt,
                                     DocumentSearch document) {
        var scope = new ArrayList<GalleryStore.Media>();
        var ranked = new ArrayList<RankedMedia>();
        boolean lookForContent = !description.subject().isEmpty();
        float best = -1;
        for (GalleryStore.Media media : source) {
            if (!inScope(media, folder, type, liked, special) || !description.includes(media.time())) continue;
            scope.add(media);
            if (!lookForContent) continue;
            VisionIndex.Entry entry = indexed.get(media.key());
            if (entry != null && !entry.revision().equals(media.revision())) entry = null;
            if (document != null) {
                if (!media.video() && entry != null && document.matches(entry.text()))
                    ranked.add(new RankedMedia(media, true, -1));
                continue;
            }
            String named = VisionIndex.normalize(media.name() + " " + media.folder());
            boolean hasPerson = entry != null && entry.hasPerson();
            boolean exact = lexical.hasText() && (lexical.matches(hasPerson, named)
                    || entry != null && lexical.matches(hasPerson, entry.terms()));
            float score = semantic.score(prompt, media);
            if (lexical.people() && !hasPerson && score < .11f) score = -1;
            if (score >= SemanticVectors.MIN_SCORE || exact) {
                ranked.add(new RankedMedia(media, exact, score));
                best = Math.max(best, score);
            }
        }
        var results = new ArrayList<GalleryStore.Media>();
        if (lookForContent) {
            float cutoff = SemanticVectors.cutoff(best);
            ranked.sort(Comparator
                    .comparingDouble((RankedMedia match) -> match.score() + (match.lexical() ? .025 : 0))
                    .reversed());
            for (RankedMedia match : ranked)
                if (match.lexical() || match.score() >= cutoff) results.add(match.media());
        } else results.addAll(scope);

        if (!special) {
            if (order == 1) results.sort(Comparator.comparingLong(GalleryStore.Media::time));
            if (order == 2) results.sort(Comparator.comparing(GalleryStore.Media::name, String.CASE_INSENSITIVE_ORDER));
            if (order == 3) results.sort(Comparator.comparingLong(GalleryStore.Media::bytes).reversed());
        }
        return new FilterResult(scope, results);
    }

    private int filterGeneration;

    private static boolean inScope(GalleryStore.Media media, String folder, int type, boolean liked, boolean special) {
        if (liked && !media.favorite() || folder != null && !folder.equals(media.folder())) return false;
        return special || switch (type) {
            case 1 -> !media.video();
            case 2 -> media.video();
            case 3 -> isScreenshot(media);
            default -> true;
        };
    }

    private static boolean isScreenshot(GalleryStore.Media media) {
        if (media.video()) return false;
        String value = VisionIndex.normalize(media.folder() + " " + media.name());
        return value.contains("screenshot") || value.contains("schermata");
    }

    private void updateStatus() {
        if (status != null) {
            String count = grid != null ? shown.size() + " elementi" : "";
            String detail = indexing || (duplicateRows == null && (tab == 3 || !query.trim().isEmpty()))
                    ? indexStatus : duplicateRows == null ? "" : workStatus;
            if (busy && tab == 3) detail = workStatus;
            if (grid != null && !query.trim().isEmpty() && !semantic.status().isEmpty()) detail = semantic.status();
            String label = detail.isEmpty() ? count : detail + (count.isEmpty() ? "" : " · " + count);
            status.setText(label);
            status.setVisibility(label.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void sortMenu() {
        String[] options = {"Più recenti", "Meno recenti", "Nome", "File più grandi"};
        new AlertDialog.Builder(this).setTitle("Ordina per").setSingleChoiceItems(options, sort, (dialog, which) -> {
            sort = which;
            applyFilter();
            dialog.dismiss();
        }).show();
    }

    private final class Tile {
        final ImageView image;
        final TextView badge;
        String binding;
        Future<?> pending;
        Tile(ImageView image, TextView badge) { this.image = image; this.badge = badge; }
    }

    private final class Tiles extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public GalleryStore.Media getItem(int position) { return shown.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View reused, android.view.ViewGroup parent) {
            FrameLayout cell;
            Tile tile;
            if (reused == null) {
                cell = new FrameLayout(MainActivity.this);
                cell.setLayoutParams(new AbsListView.LayoutParams(-1, thumbSide));
                cell.setBackground(block(PANEL, 8));
                cell.setClipToOutline(true);
                ImageView image = new ImageView(MainActivity.this);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cell.addView(image, new FrameLayout.LayoutParams(-1, -1));
                TextView badge = text("", 12, INK);
                badge.setPadding(dp(5), dp(2), dp(5), dp(2));
                badge.setBackground(block(0xd0151719, 6));
                FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
                badgeParams.setMargins(dp(3), dp(3), dp(4), dp(4));
                cell.addView(badge, badgeParams);
                tile = new Tile(image, badge);
                cell.setTag(tile);
            } else {
                cell = (FrameLayout) reused;
                tile = (Tile) cell.getTag();
            }
            GalleryStore.Media media = getItem(position);
            boolean checked = selected.containsKey(media.key());
            tile.image.setAlpha(checked ? 0.54f : 1f);
            Integer group = duplicateRows == null ? null : duplicateGroups.get(media.key());
            String glyph = checked ? "✓" : group != null ? "Gruppo " + group
                    : media.video() ? "▶ " + duration(media.duration()) : media.favorite() ? "★" : "";
            tile.badge.setVisibility(glyph.isEmpty() ? View.GONE : View.VISIBLE);
            tile.badge.setText(glyph);
            cell.setContentDescription(media.name() + (checked ? ", selezionato" : ""));
            bindThumb(tile, media);
            return cell;
        }
    }

    private void bindThumb(Tile tile, GalleryStore.Media media) {
        String key = media.key() + "@" + media.revision() + ":" + thumbSize;
        if (tile.pending != null) {
            tile.pending.cancel(false);
            if (tile.pending instanceof Runnable pending) thumbPool.remove(pending);
        }
        tile.binding = key;
        Bitmap cached = thumbCache.get(key);
        tile.image.setImageBitmap(cached);
        if (cached != null) return;
        int size = thumbSize;
        tile.pending = thumbPool.submit(() -> {
            try {
                Bitmap bitmap = getContentResolver().loadThumbnail(media.uri(), new Size(size, size), null);
                thumbCache.put(key, bitmap);
                onMain(() -> { if (key.equals(tile.binding)) tile.image.setImageBitmap(bitmap); });
            } catch (Exception ignored) {
                // Missing or unreadable media retain their placeholder.
            }
        });
    }

    private static String duration(long milliseconds) {
        long seconds = milliseconds / 1000;
        if (seconds >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d",
                seconds / 3600, seconds / 60 % 60, seconds % 60);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private static String folderLabel(String folder) {
        if (folder.trim().isEmpty()) return "Senza album";
        String path = folder.endsWith("/") ? folder.substring(0, folder.length() - 1) : folder;
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private void albums() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = column();
        list.setPadding(dp(14), 0, dp(14), dp(12));
        scroll.addView(list);
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        Map<String, Integer> folders = new TreeMap<>(Comparator.comparing(MainActivity::folderLabel,
                String.CASE_INSENSITIVE_ORDER).thenComparing(Comparator.naturalOrder()));
        for (GalleryStore.Media media : all) folders.merge(media.folder(), 1, Integer::sum);
        if (folders.isEmpty()) list.addView(text(loaded ? "Nessun album disponibile" : "Caricamento…", 15, MUTED));
        for (var folder : folders.entrySet()) {
            menuRow(list, folderLabel(folder.getKey()), folder.getValue() + " elementi · " + folder.getKey(), () -> {
                album = folder.getKey();
                renderOverview(true);
            });
        }
    }

    private void menuRow(LinearLayout list, String title, String detail, Runnable action) {
        LinearLayout card = column();
        card.setPadding(dp(16), dp(13), dp(16), dp(13));
        card.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff), block(PANEL, 15), null));
        TextView label = text(title, 17, INK);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        card.addView(label);
        if (!detail.isEmpty()) card.addView(text(detail, 13, MUTED));
        card.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(7);
        list.addView(card, params);
    }

    private void tools() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = column();
        list.setPadding(dp(14), 0, dp(14), dp(12));
        scroll.addView(list);
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        status = text(workStatus, 14, ACCENT);
        list.addView(status);
        menuRow(list, "Indicizza foto", "Rendi ricercabili il contenuto delle immagini e il testo che contengono.",
                () -> startIndex(all, null));
        menuRow(list, "Ferma indicizzazione", "I risultati già salvati restano disponibili.", () -> {
            indexPaused = true;
            semantic.pause();
            stopIndex = true;
            toast("Richiesta di arresto inviata");
        });
        menuRow(list, "Trova duplicati esatti", "Confronta il contenuto di foto e video con la stessa dimensione.",
                this::findDuplicates);
        menuRow(list, "Cestino", "Ripristina o elimina definitivamente gli elementi.", () -> {
            trash = true;
            all = List.of();
            selected.clear();
            renderOverview(true);
            refresh();
        });
        menuRow(list, "Comandi", "Cerca contenuti e seleziona file con una frase.", this::commands);
        menuRow(list, "Accesso a foto e video", "Gestisci i contenuti visibili a Luma Gallery.", this::requestMedia);
        status.setPadding(0, 0, 0, dp(12));
        updateStatus();
    }

    private void leaveSpecial() {
        boolean wasTrash = trash;
        trash = false;
        duplicateRows = null;
        album = null;
        selected.clear();
        pendingCommand = null;
        if (wasTrash) all = List.of();
        renderOverview(true);
        if (wasTrash) refresh();
    }

    private void toggle(GalleryStore.Media media) {
        if (selected.remove(media.key()) == null) selected.put(media.key(), media);
        if (selected.isEmpty()) pendingCommand = null;
        tiles.notifyDataSetChanged();
        renderSelection();
    }

    private void renderSelection() {
        if (selectionBar == null) return;
        selectionBar.removeAllViews();
        ((View) selectionBar.getParent()).setVisibility(selected.isEmpty() ? View.GONE : View.VISIBLE);
        if (selected.isEmpty()) return;
        add(selectionBar, button("× " + selected.size(), true, () -> {
            selected.clear();
            pendingCommand = null;
            tiles.notifyDataSetChanged();
            renderSelection();
        }));
        add(selectionBar, button("Tutti", false, () -> {
            for (GalleryStore.Media media : shown) selected.put(media.key(), media);
            tiles.notifyDataSetChanged();
            renderSelection();
        }));
        String command = pendingCommand;
        if (command != null && !trash) {
            String label = switch (command) {
                case "cestina" -> "Cestina"; case "condividi" -> "Condividi"; case "preferisci" -> "Preferiti";
                case "copia" -> "Copia in album"; default -> "Sposta in album";
            };
            add(selectionBar, button(label, false, () -> {
                List<GalleryStore.Media> items = List.copyOf(selected.values());
                switch (command) {
                    case "cestina" -> requestMutation(items, "trash", null);
                    case "condividi" -> share(items);
                    case "preferisci" -> requestMutation(items, "favorite", null);
                    case "copia" -> nameDialog("Copia nell’album", "", name -> copy(items, name));
                    default -> nameDialog("Sposta nell’album", "", name -> requestMutation(items, "move", name));
                }
            }));
        }
        add(selectionBar, button("Azioni", false, () -> actions(List.copyOf(selected.values()))));
    }

    void dismissKeyboard() {
        View focused = getCurrentFocus();
        if (focused != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focused.getWindowToken(), 0);
            focused.clearFocus();
        }
    }

    void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    void onMain(Runnable task) {
        main.post(() -> { if (!dead) task.run(); });
    }

    <T> void run(ExecutorService executor, Callable<T> task, Consumer<T> done) {
        executor.execute(() -> {
            try {
                T value = task.call();
                onMain(() -> done.accept(value));
            } catch (Exception error) {
                Log.w("LumaGallery", "Operazione non riuscita: " + error.getClass().getSimpleName());
                onMain(() -> toast("Operazione non riuscita"));
            }
        });
    }

    private void commands() {
        dismissKeyboard();
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("Es. trova foto di cani");
        new AlertDialog.Builder(this).setTitle("Comandi galleria")
                .setMessage("Prova «trova un cane nero sulla neve», «cerca foto di ieri» o «cerca scontrini». Puoi anche scrivere «seleziona screenshot», «condividi video» o «cestina screenshot» e controllare la selezione prima di agire.")
                .setView(input).setNegativeButton("Annulla", null)
                .setPositiveButton("Esegui", (dialog, which) -> executeCommand(input.getText().toString())).show();
    }

    private void executeCommand(String raw) {
        String command = raw.trim().toLowerCase(Locale.ROOT);
        if (command.isEmpty()) return;
        indexPaused = false;
        String actionVerb = command.split("\\s+", 2)[0];
        pendingCommand = switch (actionVerb) {
            case "cestina", "condividi", "preferisci", "copia", "sposta" -> actionVerb;
            default -> null;
        };
        boolean select = command.startsWith("seleziona ") || pendingCommand != null;
        String phrase = command.replaceFirst("^(trova|cerca|mostra|seleziona|apri|cestina|condividi|preferisci|copia|sposta)\\s+", "")
                .replaceFirst("^(i |le |gli |la |il )", "");
        if (phrase.equals("duplicati") || phrase.equals("duplicati esatti")) { findDuplicates(); return; }
        if (phrase.equals("indicizza foto")) { startIndex(all, null); return; }
        if (phrase.equals("cestino")) {
            selected.clear();
            duplicateRows = null;
            album = null;
            trash = true;
            all = List.of();
            renderOverview(true);
            refresh();
            return;
        }
        if (trash) {
            all = List.of();
            trash = false;
            refresh();
        }
        duplicateRows = null;
        album = null;
        selected.clear();
        tab = phrase.equals("preferiti") ? 2 : 0;
        filter = 0;
        query = phrase;
        if (phrase.equals("preferiti") || phrase.equals("tutti")) query = "";
        else if (phrase.equals("foto") || phrase.startsWith("foto ")) {
            filter = 1;
            query = phrase.substring(4).trim().replaceFirst("^(di|con)\\s+", "");
        } else if (phrase.equals("video") || phrase.startsWith("video ")) {
            filter = 2;
            query = phrase.substring(5).trim().replaceFirst("^(di|con)\\s+", "");
        } else if (phrase.equals("screenshot") || phrase.equals("schermate")) {
            filter = 3;
            query = "";
        } else {
            query = phrase;
        }
        selectResults = select;
        renderOverview(true);
    }

    private boolean selectResults;
    private String pendingCommand;
    private int pendingGridPosition;

    private void findDuplicates() {
        if (busy) { toast("Operazione già in corso"); return; }
        if (trash) { toast("Apri la galleria per cercare i duplicati"); return; }
        List<GalleryStore.Media> source = all;
        busy = true;
        workStatus = "Ricerca duplicati…";
        updateStatus();
        run(work, () -> {
            Map<Long, List<GalleryStore.Media>> sizes = new HashMap<>();
            for (GalleryStore.Media media : source) {
                if (media.bytes() > 0) sizes.computeIfAbsent(media.bytes(), key -> new ArrayList<>()).add(media);
            }
            ArrayList<List<GalleryStore.Media>> groups = new ArrayList<>();
            int unreadable = 0;
            for (List<GalleryStore.Media> candidates : sizes.values()) {
                if (dead) break;
                if (candidates.size() < 2) continue;
                Map<String, List<GalleryStore.Media>> hashes = new LinkedHashMap<>();
                for (GalleryStore.Media media : candidates) {
                    try {
                        hashes.computeIfAbsent(store.digest(media), key -> new ArrayList<>()).add(media);
                    } catch (Exception ignored) { unreadable++; }
                }
                for (List<GalleryStore.Media> group : hashes.values()) if (group.size() > 1) groups.add(group);
            }
            groups.sort(Comparator.comparingLong((List<GalleryStore.Media> group) -> group.get(0).time()).reversed());
            return new DuplicateResult(groups, unreadable);
        }, result -> {
            busy = false;
            workStatus = result.groups().size() + " gruppi di duplicati"
                    + (result.unreadable() > 0 ? " · " + result.unreadable() + " file illeggibili" : "");
            duplicateRows = new ArrayList<>();
            similarityView = false;
            Map<String, Integer> ids = new HashMap<>();
            int groupId = 0;
            for (List<GalleryStore.Media> group : result.groups()) {
                groupId++;
                duplicateRows.addAll(group);
                for (GalleryStore.Media media : group) ids.put(media.key(), groupId);
            }
            duplicateGroups = ids;
            album = null;
            trash = false;
            selected.clear();
            renderOverview(true);
        });
    }

    private void findSimilar(GalleryStore.Media reference) {
        Map<String, VisionIndex.Entry> entries = indexed;
        List<GalleryStore.Media> library = all;
        if (entries.isEmpty()) {
            toast("Indicizza le foto da Strumenti per cercare immagini simili");
            return;
        }
        run(previews, () -> {
            VisionIndex.Entry saved = entries.get(reference.key());
            long hash = saved != null && saved.revision().equals(reference.revision()) ? saved.fingerprint()
                    : VisionIndex.fingerprint(VisionIndex.decode(this, reference.uri(), 120, 12000));
            record Match(GalleryStore.Media media, int distance) { }
            ArrayList<Match> matches = new ArrayList<>();
            double referenceRatio = reference.width() / (double) Math.max(1, reference.height());
            for (GalleryStore.Media media : library) {
                if (media.video() || media.key().equals(reference.key())) continue;
                VisionIndex.Entry candidate = entries.get(media.key());
                if (candidate == null || !candidate.revision().equals(media.revision())) continue;
                double ratio = media.width() / (double) Math.max(1, media.height());
                int distance = Long.bitCount(hash ^ candidate.fingerprint());
                if (distance <= 9 && (referenceRatio == 0 || ratio == 0 || Math.abs(Math.log(ratio / referenceRatio)) < .26))
                    matches.add(new Match(media, distance));
            }
            // Lambda invece di Match::distance: con il record locale il
            // method reference non compila (inferenza di tipo).
            matches.sort(Comparator.comparingInt(match -> match.distance()));
            List<GalleryStore.Media> results = new ArrayList<>();
            for (Match match : matches) results.add(match.media());
            return results;
        }, result -> {
            duplicateRows = result;
            duplicateGroups = Map.of();
            similarityView = true;
            album = null;
            selected.clear();
            pendingCommand = null;
            workStatus = "";
            renderOverview(true);
        });
    }

    private record DuplicateResult(List<List<GalleryStore.Media>> groups, int unreadable) { }
    private Map<String, Integer> duplicateGroups = Map.of();

    private void startIndex(List<GalleryStore.Media> rows, GalleryStore.Media inspect) {
        startIndex(rows, inspect, false, false);
    }

    private void startIndex(List<GalleryStore.Media> rows, GalleryStore.Media inspect, boolean automatic,
                            boolean documentsOnly) {
        if (indexing || !indexReady) {
            if (!automatic) toast(indexing ? "Analisi foto già in corso" : "Caricamento dell’indice…");
            return;
        }
        if (trash) {
            if (!automatic) toast("Ripristina la foto per analizzarla");
            return;
        }
        List<GalleryStore.Media> pending = new ArrayList<>();
        Map<String, String> attempts = documentsOnly ? attemptedDocuments : attemptedIndex;
        for (GalleryStore.Media media : rows) {
            if (media.video() || automatic && media.revision().equals(attempts.get(media.key()))) continue;
            VisionIndex.Entry entry = indexed.get(media.key());
            if (entry == null || !entry.revision().equals(media.revision())
                    || !(documentsOnly ? entry.hasDocumentText() : entry.complete())) pending.add(media);
        }
        if (pending.isEmpty()) {
            if (inspect != null) showVision(inspect);
            else if (!automatic) toast("Le foto sono già indicizzate");
            return;
        }
        indexing = true;
        indexingDocuments = documentsOnly;
        indexPaused = false;
        stopIndex = false;
        String indexLabel = documentsOnly ? "Lettura testo " : "Analisi foto ";
        indexStatus = indexLabel + "0 / " + pending.size();
        updateStatus();
        vision.execute(() -> {
            int scanned = 0, complete = 0, partial = 0;
            long lastUpdate = 0;
            try (var labeler = documentsOnly ? null : VisionIndex.labeler();
                 var recognizer = VisionIndex.recognizer();
                 var detector = documentsOnly ? null : VisionIndex.faceDetector();
                 var paddle = documentsOnly ? new PaddleAssets(getApplicationContext()) : null) {
                for (GalleryStore.Media media : pending) {
                    if (stopIndex || dead) break;
                    attempts.put(media.key(), media.revision());
                    try {
                        VisionIndex.Entry entry = index.analyze(media, indexed.get(media.key()), labeler, recognizer, detector, paddle);
                        indexed.put(media.key(), entry);
                        if (documentsOnly ? entry.hasDocumentText() : entry.complete()) complete++;
                        else partial++;
                    } catch (Exception error) {
                        Log.w("LumaGallery", "Analisi foto", error);
                    }
                    scanned++;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastUpdate >= 250 || scanned == pending.size()) {
                        lastUpdate = now;
                        int current = scanned;
                        onMain(() -> {
                            indexStatus = indexLabel + current + " / " + pending.size();
                            updateStatus();
                            if (!query.trim().isEmpty()) applyFilter();
                        });
                    }
                }
            } catch (Exception error) {
                Log.w("LumaGallery", "Avvio modelli", error);
                for (GalleryStore.Media media : pending) attempts.put(media.key(), media.revision());
            }
            int analyzed = complete, incomplete = partial, unreadable = scanned - complete - partial;
            boolean paused = stopIndex && scanned < pending.size();
            boolean failedToStart = !paused && scanned == 0;
            onMain(() -> {
                indexing = false;
                if (failedToStart) indexStatus = "Analisi foto non disponibile";
                else {
                    indexStatus = analyzed + " foto analizzate"
                            + (incomplete > 0 ? " · " + incomplete + " parziali" : "")
                            + (unreadable > 0 ? " · " + unreadable + " non analizzate" : "")
                            + (paused ? " · in pausa" : "");
                }
                updateStatus();
                applyFilter();
                if (inspect != null && !overview && viewPosition >= 0
                        && viewed.get(viewPosition).key().equals(inspect.key()) && !isFinishing()) showVision(inspect);
            });
        });
    }

    private void showVision(GalleryStore.Media media) {
        VisionIndex.Entry entry = indexed.get(media.key());
        if (entry == null || !entry.revision().equals(media.revision())) {
            toast("Analisi non disponibile");
            return;
        }
        String tags = entry.labels().trim().isEmpty() ? "Nessuna categoria rilevata" : entry.labels();
        String body = entry.text().trim().isEmpty() ? "Nessun testo rilevato" : entry.text();
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Analisi della foto")
                .setMessage((entry.hasPerson() ? "Persone rilevate\n\n" : "") + "Categorie\n" + tags + "\n\nTesto\n" + body).setPositiveButton("Chiudi", null);
        if (!entry.text().trim().isEmpty()) dialog.setNeutralButton("Copia testo", (d, which) -> {
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Testo della foto", entry.text()));
            toast("Testo copiato");
        });
        dialog.show();
    }

    private void actions(List<GalleryStore.Media> items) {
        if (items.isEmpty()) return;
        List<String> choices = new ArrayList<>();
        List<Runnable> handlers = new ArrayList<>();
        if (trash) {
            action(choices, handlers, "Ripristina", () -> requestMutation(items, "restore", null));
            action(choices, handlers, "Elimina definitivamente", () -> requestMutation(items, "delete", null));
        } else {
            action(choices, handlers, "Condividi", () -> share(items));
            boolean allFavorite = items.stream().allMatch(GalleryStore.Media::favorite);
            action(choices, handlers, allFavorite ? "Rimuovi dai preferiti" : "Aggiungi ai preferiti",
                    () -> requestMutation(items, allFavorite ? "unfavorite" : "favorite", null));
            action(choices, handlers, "Copia in un album", () -> nameDialog("Copia nell’album", "", name -> copy(items, name)));
            action(choices, handlers, "Sposta in un album", () -> nameDialog("Sposta nell’album", "",
                    name -> requestMutation(items, "move", name)));
            if (items.size() == 1) {
                GalleryStore.Media media = items.get(0);
                int dot = media.name().lastIndexOf('.');
                String base = dot > 0 ? media.name().substring(0, dot) : media.name();
                String ext = dot > 0 ? media.name().substring(dot) : "";
                action(choices, handlers, "Rinomina", () -> nameDialog("Rinomina file", base,
                        name -> requestMutation(items, "rename", name + ext)));
                if (!media.video()) action(choices, handlers, "Cerca foto simili", () -> findSimilar(media));
                action(choices, handlers, "Informazioni", () -> info(media));
            }
            action(choices, handlers, "Sposta nel cestino", () -> requestMutation(items, "trash", null));
        }
        new AlertDialog.Builder(this).setTitle(items.size() == 1 ? items.get(0).name() : items.size() + " elementi")
                .setItems(choices.toArray(new String[0]), (dialog, which) -> handlers.get(which).run())
                .setNegativeButton("Annulla", null).show();
    }

    private static void action(List<String> labels, List<Runnable> handlers, String label, Runnable handler) {
        labels.add(label);
        handlers.add(handler);
    }

    private void nameDialog(String title, String initial, Consumer<String> result) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setText(initial);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(field)
                .setPositiveButton("Conferma", null).setNegativeButton("Annulla", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = field.getText().toString().trim();
            if (value.trim().isEmpty() || value.startsWith(".") || value.length() > 90
                    || value.matches(".*[\\p{Cntrl}\\\\/:*?\"<>|].*")) {
                field.setError("Usa un nome valido di massimo 90 caratteri");
                return;
            }
            dialog.dismiss();
            result.accept(value);
        }));
        dialog.show();
    }

    private void share(List<GalleryStore.Media> items) {
        boolean video = items.stream().allMatch(GalleryStore.Media::video);
        boolean photo = items.stream().noneMatch(GalleryStore.Media::video);
        Intent send = new Intent(items.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
        send.setType(items.size() == 1 ? items.get(0).mime() : video ? "video/*" : photo ? "image/*" : "*/*");
        ArrayList<Uri> uris = new ArrayList<>();
        ClipData clip = ClipData.newRawUri("Luma Gallery", items.get(0).uri());
        for (GalleryStore.Media media : items) {
            if (!uris.isEmpty()) clip.addItem(new ClipData.Item(media.uri()));
            uris.add(media.uri());
        }
        if (items.size() == 1) send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        send.setClipData(clip);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "Condividi"));
    }

    private void copy(List<GalleryStore.Media> items, String albumName) {
        transfer(items, media -> store.copy(media, albumName), "copiati");
    }

    private interface Transfer { void apply(GalleryStore.Media media) throws Exception; }

    private void transfer(List<GalleryStore.Media> items, Transfer operation, String outcome) {
        run(work, () -> {
            int completed = 0;
            for (GalleryStore.Media media : items) {
                try {
                    operation.apply(media);
                    completed++;
                } catch (Exception error) {
                    Log.w("LumaGallery", "Operazione su file: " + error.getClass().getSimpleName());
                }
            }
            return completed;
        }, count -> {
            toast(count + " / " + items.size() + " " + outcome);
            if (!overview) renderOverview(true);
            selected.clear();
            pendingCommand = null;
            renderSelection();
            refresh();
        });
    }

    private void requestMutation(List<GalleryStore.Media> items, String operation, String value) {
        if (items.size() > 2000) { toast("Seleziona al massimo 2000 elementi per questa operazione"); return; }
        ArrayList<Uri> uris = new ArrayList<>();
        for (GalleryStore.Media media : items) uris.add(media.uri());
        try {
            ContentResolver resolver = getContentResolver();
            PendingIntent intent = switch (operation) {
                case "trash", "restore" -> MediaStore.createTrashRequest(resolver, uris, operation.equals("trash"));
                case "favorite", "unfavorite" -> MediaStore.createFavoriteRequest(resolver, uris, operation.equals("favorite"));
                case "delete" -> MediaStore.createDeleteRequest(resolver, uris);
                default -> MediaStore.createWriteRequest(resolver, uris);
            };
            confirmed = () -> {
                if (operation.equals("move")) transfer(items, media -> store.update(media,
                        MediaStore.MediaColumns.RELATIVE_PATH, GalleryStore.path(media.video(), value)), "spostati");
                else if (operation.equals("rename")) transfer(items, media -> store.update(media,
                        MediaStore.MediaColumns.DISPLAY_NAME, value), "rinominati");
                else {
                    Set<String> changed = new HashSet<>();
                    for (GalleryStore.Media item : items) changed.add(item.key());
                    if (duplicateRows != null && List.of("trash", "delete").contains(operation)) {
                        duplicateRows.removeIf(m -> changed.contains(m.key()));
                        if (!similarityView) {
                            Map<Integer, Integer> counts = new HashMap<>();
                            for (GalleryStore.Media media : duplicateRows)
                                counts.merge(duplicateGroups.get(media.key()), 1, Integer::sum);
                            duplicateRows.removeIf(m -> counts.get(duplicateGroups.get(m.key())) < 2);
                        }
                    }
                    selected.clear();
                    pendingCommand = null;
                    renderOverview(false);
                    refresh();
                }
            };
            startIntentSenderForResult(intent.getIntentSender(), ACTION, null, 0, 0, 0);
        } catch (Exception error) {
            confirmed = null;
            toast("Android non ha autorizzato l’operazione");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != ACTION) return;
        Runnable operation = confirmed;
        confirmed = null;
        if (result == RESULT_OK && operation != null) operation.run();
        else refresh();
    }

    private void info(GalleryStore.Media media) {
        String type = media.mime() + (media.video() ? " · " + duration(media.duration()) : "");
        String date = DateFormat.getDateTimeInstance().format(new Date(media.time()));
        new AlertDialog.Builder(this).setTitle(media.name()).setMessage(
                type + "\n" + media.width() + " × " + media.height() + "\n"
                + android.text.format.Formatter.formatFileSize(this, media.bytes()) + "\n"
                + date + "\n" + media.folder()).setPositiveButton("Chiudi", null).show();
    }

    private int lastGridPosition;
    private boolean editorOpen;
    private int viewerVersion;
    private boolean tracing;
    private int tracingExitTaps;
    private TextView tracingButton;
    private ZoomImage viewerImage;
    private View viewerBottomBar;

    private void open(List<GalleryStore.Media> source, int position) {
        dismissKeyboard();
        lastGridPosition = grid == null ? 0 : grid.getFirstVisiblePosition();
        viewed = source;
        viewPosition = position;
        renderViewer();
    }

    private void closeViewer() {
        editorOpen = false;
        renderOverview(true);
        if (grid != null) pendingGridPosition = lastGridPosition;
    }

    private void renderViewer() {
        if (viewPosition < 0 || viewPosition >= viewed.size()) { closeViewer(); return; }
        overview = false;
        editorOpen = false;
        clear();
        int ticket = ++viewerVersion;
        GalleryStore.Media media = viewed.get(viewPosition);
        header(media.name(), (viewPosition + 1) + " di " + viewed.size(), this::closeViewer);
        if (!trash && !media.video()) {
            tracingButton = button("✎ Ricalco", false, this::onTracingButton);
            tracingButton.setContentDescription("Modalità ricalco: luminosità massima e disegno bloccato");
            add(top, tracingButton);
        }
        if (!trash) add(top, button("⋯", false, () -> actions(List.of(media))));
        if (media.video() && !trash) {
            FrameLayout frame = new FrameLayout(this);
            frame.setBackgroundColor(Color.BLACK);
            player = new VideoView(this);
            frame.addView(player, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            screen.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
            MediaController controls = new MediaController(this);
            controls.setAnchorView(frame);
            player.setMediaController(controls);
            player.setOnErrorListener((instance, what, extra) -> {
                toast("Video non riproducibile");
                return true;
            });
            player.setVideoURI(media.uri());
            player.setOnPreparedListener(instance -> {
                if (ticket == viewerVersion && player != null) player.start();
            });
        } else if (trash) {
            TextView body = text("Ripristina il file per aprirlo.", 16, MUTED);
            body.setGravity(Gravity.CENTER);
            screen.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            ZoomImage image = new ZoomImage(this, this::previous, this::next);
            viewerImage = image;
            image.setContentDescription(media.name());
            screen.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));
            Bitmap cached = thumbCache.get(media.key() + "@" + media.revision() + ":" + thumbSize);
            if (cached != null) image.setImageBitmap(cached);
            run(previews, () -> VisionIndex.decode(this, media.uri(), 2800, 4_700_000),
                    bitmap -> { if (ticket == viewerVersion && !overview && !editorOpen) image.setImageBitmap(bitmap); });
        }
        LinearLayout bar = row();
        if (viewPosition > 0) add(bar, button("‹", false, this::previous));
        if (viewPosition < viewed.size() - 1) add(bar, button("›", false, this::next));
        if (trash) add(bar, button("Azioni", true, () -> actions(List.of(media))));
        else {
            add(bar, button(media.favorite() ? "★" : "☆", media.favorite(),
                    () -> requestMutation(List.of(media), media.favorite() ? "unfavorite" : "favorite", null)));
            if (media.video()) add(bar, button("Taglia / silenzia", true, () -> videoEdit(media)));
            else {
                add(bar, button("Modifica", true, () -> {
                    editorOpen = true;
                    ++viewerVersion;
                    clear();
                    new PhotoEditor(this, store, work, screen, media, this::renderViewer).show();
                }));
                add(bar, button("Analisi IA", false, () -> startIndex(List.of(media), media)));
            }
            add(bar, button("Condividi", false, () -> share(List.of(media))));
        }
        viewerBottomBar = horizontal(bar);
        screen.addView(viewerBottomBar);
    }

    // ------------------------------------------------------------------
    // Modalità ricalco: un tocco sul pulsante porta la luminosità al
    // massimo e blocca il disegno; per uscire servono 3 tocchi sullo
    // stesso pulsante.
    // ------------------------------------------------------------------

    private void onTracingButton() {
        if (!tracing) {
            enterTracing();
            return;
        }
        tracingExitTaps++;
        if (tracingExitTaps >= 3) {
            exitTracing();
            return;
        }
        tracingButton.setText("✎ " + tracingExitTaps + "/3");
        int remaining = 3 - tracingExitTaps;
        toast("Ancora " + remaining + (remaining == 1 ? " tocco" : " tocchi")
                + " sul pulsante per uscire dal ricalco");
    }

    private void enterTracing() {
        if (viewerImage == null || tracingButton == null) return;
        tracing = true;
        tracingExitTaps = 0;
        viewerImage.setLocked(true);

        // Luminosità al massimo solo in questa finestra (nessun permesso
        // speciale, la luminosità di sistema non cambia) e schermo acceso.
        WindowManager.LayoutParams attributes = getWindow().getAttributes();
        attributes.screenBrightness = 1.0f;
        getWindow().setAttributes(attributes);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED);

        // Resta visibile solo il pulsante Ricalco: è l'unica via d'uscita.
        // INVISIBLE (non GONE) così pulsante e disegno non si spostano.
        for (int i = 0; i < top.getChildCount(); i++) {
            View child = top.getChildAt(i);
            if (child != tracingButton) child.setVisibility(View.INVISIBLE);
        }
        if (viewerBottomBar != null) viewerBottomBar.setVisibility(View.INVISIBLE);
        tracingButton.setText("✎ 0/3");
        toast("Ricalco attivo: luminosità massima, disegno bloccato. "
                + "Tocca il pulsante 3 volte per uscire");
    }

    private void exitTracing() {
        tracing = false;
        tracingExitTaps = 0;
        restoreTracingWindow();
        if (viewerImage != null) viewerImage.setLocked(false);
        for (int i = 0; i < top.getChildCount(); i++)
            top.getChildAt(i).setVisibility(View.VISIBLE);
        if (viewerBottomBar != null) viewerBottomBar.setVisibility(View.VISIBLE);
        if (tracingButton != null) tracingButton.setText("✎ Ricalco");
        toast("Modalità ricalco disattivata");
    }

    private void restoreTracingWindow() {
        WindowManager.LayoutParams attributes = getWindow().getAttributes();
        attributes.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(attributes);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }

    private void previous() {
        if (!tracing && viewPosition > 0) { viewPosition--; renderViewer(); }
    }

    private void next() {
        if (!tracing && viewPosition < viewed.size() - 1) { viewPosition++; renderViewer(); }
    }

    private void stopVideo() {
        if (player != null) {
            player.stopPlayback();
            player = null;
        }
    }

    @Override public void onBackPressed() {
        if (tracing) toast("Disegno bloccato: tocca il pulsante Ricalco 3 volte per uscire");
        else if (editorOpen) renderViewer();
        else if (!overview) closeViewer();
        else if (!selected.isEmpty()) {
            selected.clear();
            if (tiles != null) tiles.notifyDataSetChanged();
            renderSelection();
        }
        else if (trash || duplicateRows != null || album != null) leaveSpecial();
        else if (tab != 0) { tab = 0; renderOverview(true); }
        else super.onBackPressed();
    }

    private void videoEdit(GalleryStore.Media media) {
        if (player != null) player.pause();
        if (media.duration() <= 0) { toast("Durata del video non disponibile"); return; }
        LinearLayout fields = column();
        fields.setPadding(dp(19), dp(4), dp(19), 0);
        EditText start = new EditText(this), end = new EditText(this);
        start.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        end.setInputType(start.getInputType());
        start.setSingleLine(true);
        end.setSingleLine(true);
        start.setText("0");
        end.setText(java.math.BigDecimal.valueOf(media.duration(), 3).stripTrailingZeros().toPlainString());
        fields.addView(text("Inizio in secondi", 14, MUTED));
        fields.addView(start);
        fields.addView(text("Fine in secondi", 14, MUTED));
        fields.addView(end);
        CheckBox mute = new CheckBox(this);
        mute.setText("Rimuovi audio");
        fields.addView(mute);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Esporta video")
                .setMessage("Il taglio veloce parte dal fotogramma chiave precedente. Salva una copia MP4.")
                .setView(fields).setPositiveButton("Esporta", null).setNegativeButton("Annulla", null).create();
        dialog.setOnShowListener(view -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                long from = Math.round(Double.parseDouble(start.getText().toString().replace(',', '.')) * 1000);
                long until = Math.round(Double.parseDouble(end.getText().toString().replace(',', '.')) * 1000);
                if (from < 0 || from >= until || until > media.duration()) throw new IllegalArgumentException();
                dialog.dismiss();
                boolean silent = mute.isChecked();
                toast("Esportazione video in corso…");
                run(work, () -> VideoExport.save(this, store, media, from, until, silent), uri -> {
                    toast("Video salvato in Luma Edits");
                    refresh();
                });
            } catch (IllegalArgumentException error) {
                end.setError("Controlla inizio e fine");
            }
        }));
        dialog.show();
    }
}
