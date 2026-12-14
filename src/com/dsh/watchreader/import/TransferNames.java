package com.dsh.watchreader.imports;

import java.text.Normalizer;
import java.util.Locale;

/**
 * 传书文件名归一化。
 *
 * 这里只负责“把客户端给的名字变成书架目录内的安全文件名”，不碰文件系统。
 * 独立出来后可以直接在 host JVM 验证路径穿越和扩展名规则，不需要开端口。
 */
final class TransferNames {
    private TransferNames() {
    }

    static boolean isSupported(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".txt") || lower.endsWith(".epub");
    }

    static String clean(String raw) {
        if (raw == null) return null;
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        StringBuilder clean = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t' || ch == '\u0000') continue;
            clean.append(ch < 0x20 ? '_' : ch);
        }
        name = Normalizer.normalize(clean.toString(), Normalizer.Form.NFC).trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name) || name.startsWith(".")) return null;
        return name;
    }

    static String first(String a, String b) {
        if (a != null && !a.isEmpty()) return a;
        return b;
    }
}
