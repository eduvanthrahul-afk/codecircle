package dev.codecircle.core.codeforces;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sample tests of a Codeforces problem. The API doesn't expose them, so they are read from
 * the problem page once and kept in Redis; statements don't change after a contest.
 * Page loads share the Codeforces rate limit with API calls.
 */
public class CfSamples {

    public record Sample(String input, String output) {}

    static final Duration TTL = Duration.ofDays(30);
    static final int MAX_SAMPLES = 10;

    private static final Pattern INPUT = Pattern.compile(
            "<div class=\"input\">.*?<pre[^>]*>(.*?)</pre>", Pattern.DOTALL);
    private static final Pattern OUTPUT = Pattern.compile(
            "<div class=\"output\">.*?<pre[^>]*>(.*?)</pre>", Pattern.DOTALL);
    private static final Pattern LINE_DIV = Pattern.compile(
            "<div[^>]*class=\"[^\"]*test-example-line[^\"]*\"[^>]*>(.*?)</div>", Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");

    private final RestClient http;
    private final CfRateLimiter limiter;
    private final StringRedisTemplate redis;
    private final JsonMapper json;

    public CfSamples(RestClient.Builder builder, String siteUrl, CfRateLimiter limiter,
                     StringRedisTemplate redis, JsonMapper json) {
        this.http = builder.baseUrl(siteUrl).build();
        this.limiter = limiter;
        this.redis = redis;
        this.json = json;
    }

    /** @throws CodeforcesException if the page couldn't be loaded (not cached, try later) */
    public List<Sample> get(int contestId, String index) {
        String key = "cf:samples:" + contestId + index;
        String cached = redis.opsForValue().get(key);
        if (cached != null) {
            return json.readValue(cached, new TypeReference<List<Sample>>() {});
        }
        String html;
        try {
            limiter.acquire();
            html = http.get().uri("/problemset/problem/{c}/{i}", contestId, index).retrieve().body(String.class);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CodeforcesException("Interrupted while waiting for Codeforces rate limit", e);
        } catch (RestClientException e) {
            throw new CodeforcesException("Couldn't load the problem page", e);
        }
        if (html == null || !html.contains("problem-statement")) {
            // A challenge page or an error page, not the statement: don't cache that.
            throw new CodeforcesException("Codeforces didn't return the problem statement");
        }
        List<Sample> samples = parse(html);
        redis.opsForValue().set(key, json.writeValueAsString(samples), TTL);
        return samples;
    }

    static List<Sample> parse(String html) {
        List<String> inputs = blocks(INPUT, html), outputs = blocks(OUTPUT, html);
        List<Sample> out = new ArrayList<>();
        for (int i = 0; i < Math.min(inputs.size(), outputs.size()) && out.size() < MAX_SAMPLES; i++) {
            out.add(new Sample(inputs.get(i), outputs.get(i)));
        }
        return out;
    }

    private static List<String> blocks(Pattern p, String html) {
        List<String> out = new ArrayList<>();
        Matcher m = p.matcher(html);
        while (m.find()) out.add(preText(m.group(1)));
        return out;
    }

    /** The text of a sample's {@code <pre>}: either one div per line (new layout) or br-separated. */
    static String preText(String pre) {
        StringBuilder text = new StringBuilder();
        Matcher lines = LINE_DIV.matcher(pre);
        boolean any = false;
        while (lines.find()) {
            text.append(unescape(TAG.matcher(lines.group(1)).replaceAll(""))).append('\n');
            any = true;
        }
        if (!any) {
            String s = pre.replaceAll("(?i)<br\\s*/?>", "\n");
            text.append(unescape(TAG.matcher(s).replaceAll("")));
        }
        String s = text.toString().replace("\r", "");
        StringBuilder clean = new StringBuilder();
        for (String line : s.split("\n", -1)) clean.append(line.stripTrailing()).append('\n');
        String result = clean.toString().replaceAll("^\n+", "").replaceAll("\n+$", "");
        return result.isEmpty() ? "" : result + "\n";
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&nbsp;", " ").replace("&amp;", "&");
    }
}
