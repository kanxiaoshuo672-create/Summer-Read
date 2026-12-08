package com.dsh.watchreader;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextPaint;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

public class MainActivity extends Activity {

    private static final int REQ_IMPORT_TREE = 1201;
    private static final int REQ_IMPORT_FILES = 1202;
    private static final int REQ_RESTORE_STATS = 1203;


    FrameLayout root;
    Screen screen;
    TransferServer server;
    Book currentBook;
    private ImportBatch activeImport;
    private boolean incomingImportConsumed;
    private static final String STATE_IMPORT_CONSUMED = "incomingImportConsumed";

    public static File booksDir(Context c) {
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        File d = new File(base, "books");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        setContentView(root);
        applyThemeBackground();
        incomingImportConsumed = b != null && b.getBoolean(STATE_IMPORT_CONSUMED, false);
        if (!Prefs.onboardingDone(this)) {
            setScreen(new OnboardingView(this, new Runnable() {
                @Override public void run() {
                    Prefs.finishOnboarding(MainActivity.this);
                    resumeReadingOrLibrary();
                }
            }));
        } else {
            resumeReadingOrLibrary();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putBoolean(STATE_IMPORT_CONSUMED, incomingImportConsumed);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        incomingImportConsumed = false;
        // The onboarding completion callback consumes the latest incoming intent.
        if (Prefs.onboardingDone(this)) consumeIncomingImport();
    }

    private boolean consumeIncomingImport() {
        if (incomingImportConsumed) return false;
        Intent intent = getIntent();
        if (intent == null) return false;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)
                && !Intent.ACTION_VIEW.equals(action)) return false;
        incomingImportConsumed = true;
        List<Uri> uris = importUris(intent);
        if (uris.isEmpty()) {
            showLibrary();
            importMessage("没有可读取的书籍文件，请在文件管理器中选择 TXT / EPUB 后分享");
        } else startImport(null, uris);
        return true;
    }

    /** Merge provider conventions without importing one URI twice. Never accept remote schemes. */
    private static List<Uri> importUris(Intent data) {
        java.util.LinkedHashSet<Uri> unique = new java.util.LinkedHashSet<Uri>();
        try {
            ClipData clip = data.getClipData();
            if (clip != null) for (int i = 0; i < clip.getItemCount(); i++)
                addImportUri(unique, clip.getItemAt(i).getUri());
            Object stream = data.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) addImportUri(unique, (Uri) stream);
        } catch (RuntimeException ignored) { }
        try {
            ArrayList<Uri> streams = data.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null) for (Object stream : streams)
                if (stream instanceof Uri) addImportUri(unique, (Uri) stream);
        } catch (RuntimeException ignored) { }
        addImportUri(unique, data.getData());
        return new ArrayList<Uri>(unique);
    }

    private static void addImportUri(java.util.Set<Uri> out, Uri uri) {
        if (uri == null || out.size() >= Limits.MAX_IMPORT_FILES) return;
        String scheme = uri.getScheme();
        if ("content".equalsIgnoreCase(scheme) || "file".equalsIgnoreCase(scheme))
            out.add(uri.normalizeScheme());
    }

    private void resumeReadingOrLibrary() {
        if (consumeIncomingImport()) return;
        String last = Prefs.lastBook(this);
        File resume = last == null ? null : new File(booksDir(this), last);
        if (Prefs.readingActive(this) && resume != null && resume.isFile()) {
            openBook(resume);
        } else {
            showLibrary();
        }
    }

    void setScreen(Screen s) {
        // 先彻底摘掉旧页，再加新页，避免两页同时挂在窗口上叠加绘制
        Screen old = screen;
        if (old != s) cancelImport();
        screen = s;
        if (old != null && old != s) {
            old.setVisibility(View.GONE);
            root.removeView(old);
        }
        root.removeAllViews();
        root.addView(s, new FrameLayout.LayoutParams(-1, -1));
        s.setVisibility(View.VISIBLE);
        s.setBackgroundColor(Ui.palette(this)[0]);
        s.requestLayout();
        root.requestLayout();
        root.invalidate();
        s.onShown();
        s.requestFocus();
    }

    int libraryScroll;
    File libraryAnchor;
    float libraryAnchorFraction;

    void showLibrary() {
        setScreen(new LibraryView(this));
    }

    void openBook(final File f) {
        openBook(f, -1, 0);
    }

    void openBookAt(final File f, final int chapter, final int offset) {
        openBook(f, chapter, offset);
    }

    private void openBook(final File f, final int chapter, final int offset) {
        final LoadingView loading = new LoadingView(this);
        setScreen(loading);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Book book = f.getName().toLowerCase().endsWith(".epub")
                            ? new EpubBook(f) : new TxtBook(f);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (screen != loading || isFinishing() || isDestroyed()) {
                                book.close();
                                return;
                            }
                            if (currentBook != null) currentBook.close();
                            currentBook = book;
                            ReaderView rv = new ReaderView(MainActivity.this, book);
                            if (chapter >= 0) rv.setInitialBookmark(chapter, offset);
                            setScreen(rv);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (screen != loading || isFinishing() || isDestroyed()) return;
                            Toast.makeText(MainActivity.this, "打开失败：" + e.getMessage(),
                                    Toast.LENGTH_LONG).show();
                            if (f.getName().equals(Prefs.lastBook(MainActivity.this))) {
                                Prefs.clearLastBook(MainActivity.this);
                            }
                            showLibrary();
                        }
                    });
                }
            }
        }, "open-book").start();
    }

    void applyBrightness() {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            int b = Prefs.brightness(this);
            lp.screenBrightness = b < 0 ? -1f : Math.max(0.1f, b / 100f);
            getWindow().setAttributes(lp);
        } catch (Exception ignored) {
        }
    }

    void applyThemeBackground() {
        int[] t = Ui.palette(this);
        root.setBackgroundColor(t[0]);
    }

    // ---- 从手表文件夹导入 ----

    void pickFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_IMPORT_TREE);
        } catch (Exception e) {
            importMessage("当前手表没有文件夹选择器，请用传书导入");
        }
    }

    void pickFiles() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "text/plain", "application/epub+zip", "application/octet-stream"
            });
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_IMPORT_FILES);
        } catch (Exception e) {
            importMessage("当前手表没有文件选择器，请用传书导入");
        }
    }

    void pickOtherFiles() {
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            // Some file managers label EPUB as zip/octet-stream. Validate filenames after picking.
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(Intent.createChooser(i, "选择文件管理器（支持多选）"), REQ_IMPORT_FILES);
        } catch (Exception e) {
            importMessage("没有可用的文件管理器，可在其他文件管理器中多选后分享给 Summer Read");
        }
    }

    private void importMessage(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (screen instanceof ImportView) {
                    ((ImportView) screen).onMessage(message);
                } else {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_IMPORT_TREE) {
            Uri tree = data.getData();
            if (tree != null) startImport(tree, null);
        } else if (requestCode == REQ_RESTORE_STATS) {
            Uri uri = data.getData();
            if (uri != null) restoreStats(uri);
        } else if (requestCode == REQ_IMPORT_FILES) {
            List<Uri> uris = importUris(data);
            if (!uris.isEmpty()) startImport(null, uris);
        }
    }

    void pickStatsFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/json", "text/json", "text/plain", "application/octet-stream"
            });
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_RESTORE_STATS);
        } catch (Exception e) {
            backupMessage("当前手表没有文件选择器，请用手机传书页恢复");
        }
    }

    private void backupMessage(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (screen instanceof BackupView) {
                    ((BackupView) screen).onMessage(message);
                } else {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void restoreStats(final Uri uri) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                String text = null;
                final String[] error = new String[1];
                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new IOException("empty");
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > Limits.MAX_STATS_BACKUP_BYTES) throw new IOException("too large");
                        out.write(buf, 0, n);
                    }
                    text = new String(out.toByteArray(), StandardCharsets.UTF_8);
                } catch (Exception e) {
                    error[0] = "备份文件读取失败";
                } finally {
                    if (in != null) try { in.close(); } catch (IOException ignored) { }
                }
                final StatsBackup.Result result = text == null
                        ? new StatsBackup.Result(false, 0, 0, error[0] == null ? "备份文件读取失败" : error[0])
                        : StatsBackup.restoreJson(MainActivity.this, text);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (screen instanceof BackupView) {
                            ((BackupView) screen).onRestored(result.message);
                        } else {
                            Toast.makeText(MainActivity.this, result.message, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "restore-stats").start();
    }

    void cancelImport() {
        ImportBatch batch = activeImport;
        if (batch == null) return;
        activeImport = null;
        // Serialize cancellation with the short final publication, never with file copying.
        synchronized (TransferServer.class) {
            batch.cancelled = true;
        }
        batch.worker.interrupt();
        batch.view.onMessage("已取消 · 已导入 " + batch.saved + " 本");
    }

    private void startImport(Uri tree, List<Uri> uris) {
        if (isFinishing() || isDestroyed()) return;
        // The system picker can return to a newly created activity.
        if (!(screen instanceof ImportView)) setScreen(new ImportView(this, new TransferHubView(this)));
        cancelImport();
        ImportBatch batch = new ImportBatch((ImportView) screen, tree, uris);
        activeImport = batch;
        batch.view.onScanning();
        batch.worker.start();
    }

    private final class ImportBatch implements Runnable {
        final ImportView view;
        final Uri tree;
        final List<Uri> uris;
        final Thread worker = new Thread(this, "import-books");
        volatile boolean cancelled;
        int saved; // Incremented under the publication lock as soon as a book reaches the shelf.
        int skippedForSize;

        ImportBatch(ImportView view, Uri tree, List<Uri> uris) {
            this.view = view;
            this.tree = tree;
            this.uris = uris;
        }

        void update(Runnable action) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (activeImport == ImportBatch.this && screen == view && !isFinishing() && !isDestroyed()) action.run();
                }
            });
        }

        boolean askKeepBoth(String name) throws InterruptedException {
            if (cancelled) return false;
            CompletableFuture<Boolean> choice = new CompletableFuture<Boolean>();
            update(new Runnable() {
                @Override public void run() { view.onDuplicate(name, choice); }
            });
            try {
                return choice.get();
            } catch (ExecutionException e) {
                return false;
            }
        }

        @Override
        public void run() {
            List<ImportItem> items = new ArrayList<ImportItem>();
            try {
                if (tree != null) {
                    collectTree(this, tree, DocumentsContract.getTreeDocumentId(tree), 0, items);
                } else {
                    for (Uri uri : uris) {
                        if (cancelled) return;
                        ImportItem item = queryItem(uri);
                        if (item != null && supported(item.name)) items.add(item);
                    }
                }
                for (int i = 0; i < items.size(); i++) {
                    if (cancelled) return;
                    final int index = i;
                    ImportItem item = items.get(i);
                    update(new Runnable() {
                        @Override public void run() { view.onProgress(index, items.size(), item.name); }
                    });
                    copyOne(this, item);
                }
                update(new Runnable() {
                    @Override public void run() {
                        activeImport = null;
                        if (items.isEmpty()) view.onMessage("没有找到 .txt / .epub 文件");
                        else view.onFinished(saved, items.size() - saved);
                        if (skippedForSize > 0) view.onMessage("已导入 " + saved + " 本 · 跳过 " + skippedForSize + " 个超出格式大小上限的文件（TXT " + Limits.sizeLabel(Limits.TXT_BYTES) + "，SAF " + Limits.sizeLabel(Limits.SAF_BYTES) + "）");
                    }
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                update(new Runnable() {
                    @Override public void run() {
                        activeImport = null;
                        view.onMessage("读取文件失败");
                    }
                });
            }
        }
    }

    private void collectTree(ImportBatch batch, Uri tree, String parentId, int depth, List<ImportItem> out) {
        if (batch.cancelled || depth > Limits.MAX_IMPORT_DEPTH || out.size() >= Limits.MAX_IMPORT_FILES) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        Cursor c = null;
        try {
            c = getContentResolver().query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
            }, null, null, null);
            while (!batch.cancelled && c != null && c.moveToNext() && out.size() < Limits.MAX_IMPORT_FILES) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.getLong(3);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    collectTree(batch, tree, id, depth + 1, out);
                } else if (name != null && supported(name)) {
                    out.add(new ImportItem(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, size));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
    }

    private ImportItem queryItem(Uri uri) {
        if ("file".equals(uri.getScheme())) {
            try {
                // Legacy file managers may send file://. Do not let exported intents read app-private files.
                if (uri.getPath() == null || (uri.getAuthority() != null && !uri.getAuthority().isEmpty())) return null;
                File file = new File(uri.getPath()).getCanonicalFile();
                String shared = android.os.Environment.getExternalStorageDirectory().getCanonicalPath() + File.separator;
                if (!file.getPath().startsWith(shared) || !file.isFile() || !file.canRead()) return null;
                return new ImportItem(Uri.fromFile(file), file.getName(), file.length());
            } catch (IOException | RuntimeException e) { return null; }
        }
        if (!"content".equals(uri.getScheme())) return null;
        String name = null;
        long size = -1;
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{
                    OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE
            }, null, null, null);
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                size = c.getLong(1);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (name == null) {
            String segment = uri.getLastPathSegment();
            if (segment != null) name = segment;
        }
        return name == null ? null : new ImportItem(uri, name, size);
    }

    private void copyOne(ImportBatch batch, ImportItem item) throws InterruptedException {
        String name = cleanName(item.name);
        if (name == null || !supported(name) || item.size > Limits.bookBytesFor(name, Limits.SAF_BYTES)) return;
        File dir = booksDir(this);
        File original = new File(dir, name);
        boolean keepBoth = false;
        if (original.exists()) {
            keepBoth = batch.askKeepBoth(name);
            if (!keepBoth) return;
        }
        File temp = null;
        try {
            if (batch.cancelled) return;
            temp = File.createTempFile(".import-", ".tmp", dir);
            try (InputStream in = getContentResolver().openInputStream(item.uri);
                 OutputStream out = new FileOutputStream(temp)) {
                if (in == null) return;
                long total = 0;
                byte[] buf = new byte[32768];
                int n;
                while (!batch.cancelled && (n = in.read(buf)) != -1) {
                    total += n;
                    if (total > Limits.bookBytesFor(name, Limits.SAF_BYTES)) {
                        batch.skippedForSize++;
                        return;
                    }
                    out.write(buf, 0, n);
                }
            }
            while (!batch.cancelled) {
                // Web uploads take the same lock for their final check and rename.
                synchronized (TransferServer.class) {
                    if (batch.cancelled) return;
                    if (keepBoth || !original.exists()) {
                        File target = keepBoth ? uniqueFile(dir, name) : original;
                        if (target != null && temp.renameTo(target)) batch.saved++;
                        return;
                    }
                }
                // A concurrent import claimed the name while these bytes were being copied.
                keepBoth = batch.askKeepBoth(name);
                if (!keepBoth) return;
            }
        } catch (IOException | RuntimeException e) {
            // An unreadable item counts as skipped. Continue with the rest of the batch.
        } finally {
            if (temp != null) temp.delete();
        }
    }

    private File uniqueFile(File dir, String name) {
        String base = name;
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        File f = new File(dir, name);
        if (!f.exists()) return f;
        for (int n = 1; n <= 99; n++) {
            f = new File(dir, base + "-" + n + ext);
            if (!f.exists()) return f;
        }
        return null;
    }

    private static boolean supported(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".txt") || lower.endsWith(".epub");
    }

    private static String cleanName(String raw) {
        if (raw == null) return null;
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t' || ch == '\u0000') continue;
            sb.append(ch < 0x20 ? '_' : ch);
        }
        name = sb.toString().trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) return null;
        return name;
    }

    private static class ImportItem {
        final Uri uri;
        final String name;
        final long size;

        ImportItem(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
        }
    }

    private android.net.wifi.WifiManager.WifiLock transferWifiLock;

    private void holdTransferWifi() {
        if (transferWifiLock != null && transferWifiLock.isHeld()) return;
        android.net.wifi.WifiManager wifi = (android.net.wifi.WifiManager)
                getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi == null) return;
        try {
            transferWifiLock = wifi.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                    "SummerRead:transfer");
            transferWifiLock.setReferenceCounted(false);
            transferWifiLock.acquire();
        } catch (SecurityException ignored) { transferWifiLock = null; }
    }

    /** 需要时启动传书服务；返回 null 表示端口被占用。 */
    TransferServer ensureServer() {
        if (server != null && server.isRunning()) return server;
        if (server != null) {
            server.stop();
            server = null;
        }
        server = new TransferServer(booksDir(this), loadTransferPage(), new TransferServer.Listener() {
            @Override
            public void onUploadStarted(final String name, final long totalBytes) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (screen instanceof UploadView) {
                            ((UploadView) screen).onTransferStarted(name, totalBytes);
                        }
                    }
                });
            }

            @Override
            public void onUploadProgress(final String name, final float progress,
                                         final long bytesRead, final long totalBytes) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (screen instanceof UploadView) {
                            ((UploadView) screen).onTransferProgress(name, progress, bytesRead, totalBytes);
                        }
                    }
                });
            }

            @Override
            public void onUploadSaved(final String name) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (screen instanceof UploadView) {
                            ((UploadView) screen).onTransferSaved(name);
                        }
                    }
                });
            }

            @Override
            public void onUploadAborted() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (screen instanceof UploadView) {
                            ((UploadView) screen).onTransferAborted();
                        }
                    }
                });
            }

            @Override
            public void onBookDeleted(String name) {
                if (name != null) {
                    Bookmarks.clear(MainActivity.this, name);
                    if (name.equals(Prefs.lastBook(MainActivity.this))) {
                        Prefs.clearLastBook(MainActivity.this);
                        Prefs.setReadingActive(MainActivity.this, false);
                    }
                }
            }
        });
        server.setAddressProvider(new TransferServer.AddressProvider() {
            @Override public String address() {
                // Watches can expose Bluetooth proxy, VPN and Wi-Fi interfaces together.
                // Only advertise the address belonging to a real Wi-Fi network.
                android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                        getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm == null) return null;
                for (android.net.Network network : cm.getAllNetworks()) {
                    android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                    if (caps == null || !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                            || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue;
                    android.net.LinkProperties links = cm.getLinkProperties(network);
                    if (links == null) continue;
                    for (android.net.LinkAddress link : links.getLinkAddresses()) {
                        java.net.InetAddress ip = link.getAddress();
                        if (ip instanceof java.net.Inet4Address && !ip.isLoopbackAddress()
                                && !ip.isLinkLocalAddress()) return ip.getHostAddress();
                    }
                }
                return null;
            }
        });
        server.setStatsProvider(new TransferServer.StatsProvider() {
            @Override
            public String exportJson() throws Exception {
                return StatsBackup.exportJson(MainActivity.this);
            }

            @Override
            public String exportCsv() throws Exception {
                return StatsBackup.exportCsv(MainActivity.this);
            }

            @Override
            public StatsBackup.Result importJson(String json) throws Exception {
                return StatsBackup.restoreJson(MainActivity.this, json);
            }
        });
        if (!server.start()) {
            server = null;
            return null;
        }
        holdTransferWifi();
        return server;
    }

    /** 读取打包在 assets 里的传书网页；缺失时服务端有兜底页。 */
    private String loadTransferPage() {
        InputStream in = null;
        try {
            in = getAssets().open("transfer.html");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    void stopServer() {
        if (transferWifiLock != null) {
            if (transferWifiLock.isHeld()) transferWifiLock.release();
            transferWifiLock = null;
        }
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (screen != null && screen.onBack()) return;
        if (!(screen instanceof LibraryView)) {
            showLibrary();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (screen != null && e.getAction() == KeyEvent.ACTION_DOWN
                && screen.handleKey(e.getKeyCode())) {
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (screen != null && screen.handleRotary(e)) return true;
        return super.dispatchGenericMotionEvent(e);
    }

    @Override
    protected void onDestroy() {
        cancelImport();
        stopServer();
        if (currentBook != null) {
            currentBook.close();
            currentBook = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        if (screen != null) screen.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyBrightness();
        if (screen != null) screen.onResume();
    }

    static class LoadingView extends Screen {
        private final TextPaint brand = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        private final TextPaint hint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        LoadingView(MainActivity a) {
            super(a);
            brand.setTextSize(Ui.sp(a, 28));
            brand.setTypeface(Ui.TITLE_FACE);
            hint.setTypeface(Ui.BODY_FACE);
            brand.setTextAlign(Paint.Align.CENTER);
            hint.setTextSize(Ui.sp(a, 11));
            hint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            int[] t = Ui.palette(act);
            c.drawColor(t[0]);
            float w = getWidth(), h = getHeight();
            float d = Ui.unit(act);
            brand.setColor(t[Ui.C_PRIMARY]);
            c.drawText("Summer Read", w / 2f, h / 2f - 12 * d, brand);

            float tw = 110 * d;
            float th = 6 * d;
            float left = (w - tw) / 2f;
            float top = h / 2f + 10 * d;
            track.setColor(t[Ui.C_SURFACE_HIGH]);
            c.drawRoundRect(left, top, left + tw, top + th, th / 2f, th / 2f, track);

            long now = android.os.SystemClock.uptimeMillis();
            float phase = (now % 1200L) / 1200f;
            float seg = 38 * d;
            float sx = left - seg + (tw + seg) * phase;
            fill.setColor(t[Ui.C_PRIMARY]);
            c.save();
            c.clipRect(left, top, left + tw, top + th);
            c.drawRoundRect(sx, top, sx + seg, top + th, th / 2f, th / 2f, fill);
            c.restore();

            hint.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            c.drawText("正在打开…", w / 2f, top + 26 * d, hint);
            postInvalidateOnAnimation();
        }
    }
}
