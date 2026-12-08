package com.dsh.watchreader;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Results use the same block character coordinates as ReaderView. */
final class BookSearch {
    static final int LIMIT = 200;
    interface Cancelled { boolean get(); }
    static final class Result {
        final int chapter, offset, length;
        final String title, snippet;
        Result(int chapter, int offset, int length, String title, String snippet) {
            this.chapter = chapter; this.offset = offset; this.length = length;
            this.title = title; this.snippet = snippet;
        }
    }
    static List<Result> search(Book book, String query, Cancelled cancelled) throws IOException {
        List<Result> results = new ArrayList<Result>();
        if (query.trim().isEmpty()) return results;
        for (int ch = 0; ch < book.chapterCount() && !cancelled.get(); ch++) {
            String title = book.chapterTitle(ch);
            if (indexOf(title, query, 0) >= 0)
                results.add(new Result(ch, 0, 0, title, "章节标题 · " + title));
            if (results.size() >= LIMIT) break;
            Chapter chapter = book.chapter(ch);
            StringBuilder text = new StringBuilder(Math.max(16, Math.min(chapter.chars, 262144)));
            for (Block block : chapter.blocks) {
                if (cancelled.get()) return results;
                if ((block.type == Block.TEXT || block.type == Block.HEADING) && block.text != null)
                    text.append(block.text);
            }
            String source = text.toString();
            for (int from = 0; from <= source.length() - query.length() && !cancelled.get();) {
                int hit = indexOf(source, query, from, cancelled);
                if (hit < 0) break;
                int start = Math.max(0, hit - 14), end = Math.min(source.length(), hit + query.length() + 24);
                if (start > 0 && Character.isLowSurrogate(source.charAt(start))) start--;
                if (end < source.length() && Character.isLowSurrogate(source.charAt(end))) end++;
                String snippet = (start > 0 ? "…" : "") + source.substring(start, end).replace('\n', ' ')
                        + (end < source.length() ? "…" : "");
                results.add(new Result(ch, hit, query.length(), title, snippet));
                if (results.size() >= LIMIT) return results;
                from = hit + 1;
            }
        }
        return results;
    }
    // regionMatches preserves UTF-16 offsets even for case mappings that change length.
    static int indexOf(String text, String query, int from) {
        return indexOf(text, query, from, null);
    }
    static int indexOf(String text, String query, int from, Cancelled cancelled) {
        for (int i = from; i <= text.length() - query.length(); i++) {
            if ((i & 1023) == 0 && cancelled != null && cancelled.get()) return -1;
            if (text.regionMatches(true, i, query, 0, query.length())) return i;
        }
        return -1;
    }
}
