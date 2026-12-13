package com.dsh.watchreader.imports;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * 传书页的一次性访问令牌。
 *
 * 令牌只在本进程内生成和比较，不写日志、不进入 Session；比较使用常量时间实现，
 * 避免通过响应时间推测前缀。
 */
final class TransferAccessToken {
    private static final char[] ALPHABET =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int LENGTH = 12;

    private final String value;

    TransferAccessToken() {
        this(generate());
    }

    TransferAccessToken(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("transfer token must not be empty");
        }
        this.value = value;
    }

    String value() {
        return value;
    }

    boolean matches(String presented) {
        if (presented == null || presented.isEmpty()) return false;
        return MessageDigest.isEqual(
                presented.getBytes(StandardCharsets.UTF_8),
                value.getBytes(StandardCharsets.UTF_8));
    }

    /** 二维码载荷：完整地址 + 令牌；地址未知时返回 null。 */
    String url(String host) {
        return host == null ? null : host + "/?token=" + value;
    }

    private static String generate() {
        StringBuilder builder = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            builder.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        return builder.toString();
    }
}
