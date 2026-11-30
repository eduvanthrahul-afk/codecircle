package dev.codecircle.core.events;

/** Kafka topic names. Every topic is keyed by room id, so one room's events stay in order. */
public final class Topics {

    private Topics() {}

    /** A battle started: begin watching these handles on this problem. core-api → cf-poller. */
    public static final String CF_WATCH_REQUESTED = "cf.watch.requested";
    /** A watched player got a final verdict on Codeforces. cf-poller → core-api. */
    public static final String CF_VERDICT_DETECTED = "cf.verdict.detected";
    /** A battle ended (someone won or the clock ran out). core-api → ratings. */
    public static final String MATCH_FINISHED = "match.finished";

    /** Someone pressed Run in a study room. core-api → judge-worker. */
    public static final String CODE_RUN_REQUESTED = "code.run.requested";
    /** The sandbox finished (or failed). judge-worker → core-api. */
    public static final String CODE_RUN_COMPLETED = "code.run.completed";

    /** Records that still fail after retries are parked on {@code <topic>.dlq}. */
    public static final String DLQ_SUFFIX = ".dlq";
}
