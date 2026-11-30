package dev.codecircle.core.codeforces;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;

@Configuration
public class CodeforcesConfig {

    @Bean
    CfRateLimiter cfRateLimiter(StringRedisTemplate redis,
                                @Value("${codecircle.codeforces.min-interval}") Duration interval) {
        return new RedisCfRateLimiter(redis, interval);
    }

    @Bean
    CodeforcesClient codeforcesClient(RestClient.Builder builder, CfRateLimiter limiter,
                                      @Value("${codecircle.codeforces.base-url}") String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(30)); // problemset.problems is a few MB
        return new CodeforcesClient(builder.requestFactory(factory), baseUrl, limiter);
    }

    @Bean
    CfSamples cfSamples(RestClient.Builder builder, CfRateLimiter limiter, StringRedisTemplate redis, JsonMapper json,
                        @Value("${codecircle.codeforces.site-url}") String siteUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        return new CfSamples(builder.requestFactory(factory), siteUrl, limiter, redis, json);
    }
}
