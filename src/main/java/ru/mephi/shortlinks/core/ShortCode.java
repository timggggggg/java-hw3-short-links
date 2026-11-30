package ru.mephi.shortlinks.core;

import java.util.regex.Pattern;

public final class ShortCode {
    private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final int MIN_LENGTH = 6;
    private static final Pattern FORMAT = Pattern.compile("[0-9A-Za-z]{6,11}");

    private ShortCode() {
    }

    static boolean hasValidFormat(String code) {
        return FORMAT.matcher(code).matches();
    }

    public static boolean isIssued(String code, long nextId) {
        if (!hasValidFormat(code)) {
            return false;
        }
        try {
            long id = 0;
            for (int index = 0; index < code.length(); index++) {
                int digit = ALPHABET.indexOf(code.charAt(index));
                id = Math.addExact(Math.multiplyExact(id, ALPHABET.length()), digit);
            }
            return id > 0 && id < nextId && encode(id).equals(code);
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    static String encode(long id) {
        StringBuilder code = new StringBuilder();
        while (id > 0) {
            code.append(ALPHABET.charAt((int) (id % ALPHABET.length())));
            id /= ALPHABET.length();
        }
        while (code.length() < MIN_LENGTH) {
            code.append(ALPHABET.charAt(0));
        }
        return code.reverse().toString();
    }
}
