package com.dsh.watchreader;

/** Shared file, network, and user-data limits. */
public final class Limits {
    private Limits() {}

    public static final long TXT_BYTES = 32L * 1024L * 1024L;
    public static final long WEB_BYTES = 50L * 1024L * 1024L;
    public static final long SAF_BYTES = 200L * 1024L * 1024L;
    static final int TRANSFER_SOCKET_TIMEOUT_MS = 30_000;
    public static final int MAX_STATS_DAYS = 10000;
    public static final int MAX_STATS_BOOKS = 10000;
    public static final int MAX_STATS_DAY_SECONDS = 366 * 24 * 3600;
    static final int[] TRANSFER_PORTS = {8888, 8080, 8989, 9090, 8889, 0};
    public static final int MAX_IMPORT_FILES = 500;
    public static final int MAX_IMPORT_DEPTH = 6;
    public static final int MAX_BOOKMARK_TITLE = 120;
    public static final int MAX_BOOKMARK_SNIPPET = 80;
    public static final int MAX_BOOKMARKS = 50;
    public static final long MAX_STATS_BACKUP_BYTES = 2L * 1024L * 1024L;

    static long bookBytesFor(String filename, long inputLimit) {
        return filename.toLowerCase(java.util.Locale.ROOT).endsWith(".txt")
                ? Math.min(TXT_BYTES, inputLimit) : inputLimit;
    }

    public static String sizeLabel(long bytes) {
        return (bytes / (1024L * 1024L)) + "MB";
    }
}
