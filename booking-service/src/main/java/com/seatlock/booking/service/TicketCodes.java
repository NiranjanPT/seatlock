package com.seatlock.booking.service;

import java.security.SecureRandom;

/**
 * Ticket codes, encoded in the ticket's QR code: {@code XXXX-XXXX-XXXX-XXXX}, 16 characters of Crockford base32
 * (no I, L, O, U, so nothing is misread) = 80 random bits from {@link SecureRandom}.
 *
 * <p>Random, not derived from the booking id: whoever sees one ticket learns nothing about any other, and 2^80
 * possibilities cannot be enumerated at a gate. The database's unique index catches the (astronomically unlikely)
 * collision.
 */
public final class TicketCodes {

    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Matches a well-formed code. */
    public static final String PATTERN = "[0-9A-HJKMNP-TV-Z]{4}(-[0-9A-HJKMNP-TV-Z]{4}){3}";

    private TicketCodes() {
    }

    public static String next() {
        byte[] bytes = new byte[10];
        RANDOM.nextBytes(bytes);
        StringBuilder code = new StringBuilder(19);
        long bits = 0;
        int bitCount = 0;
        int chars = 0;
        for (byte b : bytes) {
            bits = (bits << 8) | (b & 0xFF);
            bitCount += 8;
            while (bitCount >= 5) {
                bitCount -= 5;
                if (chars > 0 && chars % 4 == 0) {
                    code.append('-');
                }
                code.append(ALPHABET[(int) ((bits >> bitCount) & 0x1F)]);
                chars++;
            }
        }
        return code.toString();
    }
}
