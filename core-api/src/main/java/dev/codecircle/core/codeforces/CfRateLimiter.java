package dev.codecircle.core.codeforces;

/**
 * Codeforces allows roughly one API call every two seconds per client. Every process
 * that calls the API (all core-api instances and the cf-poller) must share a single
 * budget, otherwise N instances would make N times the allowed traffic.
 */
public interface CfRateLimiter {

    /** Blocks until this caller may make one request. */
    void acquire() throws InterruptedException;
}
