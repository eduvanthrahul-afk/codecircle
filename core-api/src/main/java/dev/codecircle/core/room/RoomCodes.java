package dev.codecircle.core.room;

import java.security.SecureRandom;
import java.util.random.RandomGenerator;

/** Short codes people can read out loud: no 0/O or 1/I/L to confuse. */
public final class RoomCodes {

    static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    static final int LENGTH = 6;   // 31^6 ≈ 887 million codes

    private final RandomGenerator random;

    public RoomCodes() {
        this(new SecureRandom());
    }

    RoomCodes(RandomGenerator random) {
        this.random = random;
    }

    public String next() {
        StringBuilder sb = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    public static String normalize(String code) {
        return code == null ? "" : code.trim().toUpperCase();
    }
}
