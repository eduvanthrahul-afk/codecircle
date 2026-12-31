package dev.codecircle.core.auth;

import dev.codecircle.core.common.ApiException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;

import java.time.Duration;

/**
 * Slows down password guessing. Counts live in Redis, shared by every API instance.
 *
 * <p>The tight limit is per account <em>and</em> address, so a stranger guessing at your account
 * doesn't lock you out. The looser ones catch one address trying many accounts, and many
 * addresses trying one account.
 */
public class LoginLimiter {

    public static final int PER_ACCOUNT_AND_IP = 10;
    public static final int PER_IP = 100;
    public static final int PER_ACCOUNT = 100;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final StringRedisTemplate redis;

    public LoginLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Call before checking the password. Counts the attempt up front, so parallel guesses can't slip past. */
    public void check(String account, String ip) {
        if (failures(ipKey(ip)) >= PER_IP || failures(accountKey(account)) >= PER_ACCOUNT
                || increment(pairKey(account, ip)) > PER_ACCOUNT_AND_IP) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts",
                    "Too many wrong passwords. Try again in " + WINDOW.toMinutes() + " minutes.");
        }
    }

    public void failed(String account, String ip) {
        increment(ipKey(ip));
        increment(accountKey(account));
    }

    public void succeeded(String account, String ip) {
        redis.delete(pairKey(account, ip));
    }

    private long failures(String key) {
        String n = redis.opsForValue().get(key);
        return n == null ? 0 : Long.parseLong(n);
    }

    private long increment(String key) {
        Long n = redis.opsForValue().increment(key);
        if (n != null && n == 1) {
            redis.expire(key, WINDOW);
        }
        return n == null ? 0 : n;
    }

    private static String ipKey(String ip) { return "login:rl:ip:" + ip; }
    private static String accountKey(String account) { return "login:rl:acct:" + account; }
    private static String pairKey(String account, String ip) { return "login:rl:pair:" + account + ":" + ip; }
}
