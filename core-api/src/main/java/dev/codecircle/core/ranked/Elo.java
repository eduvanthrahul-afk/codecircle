package dev.codecircle.core.ranked;

/**
 * Standard Elo. Beating a stronger player pays more than beating a weaker one,
 * and new players move faster (higher K) until their rating settles.
 */
public final class Elo {

    private Elo() {}

    public static final int PROVISIONAL_GAMES = 10;
    public static final int K_PROVISIONAL = 40;
    public static final int K_ESTABLISHED = 24;
    public static final int FLOOR = 100;

    /** Probability that a player rated {@code a} beats one rated {@code b}. */
    public static double expected(int a, int b) {
        return 1.0 / (1.0 + Math.pow(10, (b - a) / 400.0));
    }

    public static int k(int gamesPlayed) {
        return gamesPlayed < PROVISIONAL_GAMES ? K_PROVISIONAL : K_ESTABLISHED;
    }

    /**
     * @param score 1 for a win, 0.5 for a draw, 0 for a loss
     * @return the player's new rating
     */
    public static int next(int rating, int opponent, double score, int gamesPlayed) {
        int delta = (int) Math.round(k(gamesPlayed) * (score - expected(rating, opponent)));
        return Math.max(FLOOR, rating + delta);
    }
}
