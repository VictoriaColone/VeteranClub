package cn.normanclub.security;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Atomic fixed-window rate limiter backed by Redis.
 * Keys store only HMAC-digested bucket identifiers, never plaintext IPs or phones.
 */
@Component
@ConditionalOnProperty(prefix = "club.redis", name = "enabled", havingValue = "true")
public class RedisRateLimiter {
    private static final Pattern NAMESPACE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9:_-]{0,63}");
    private static final Pattern BUCKET = Pattern.compile("[A-Za-z0-9:_-]{1,120}");
    private static final DefaultRedisScript<Long> INCREMENT_WINDOW = new DefaultRedisScript<>("""
        local hits = redis.call('INCR', KEYS[1])
        if hits == 1 then
            redis.call('PEXPIRE', KEYS[1], ARGV[1])
        elseif redis.call('PTTL', KEYS[1]) < 0 then
            redis.call('PEXPIRE', KEYS[1], ARGV[1])
        end
        return hits
        """, Long.class);

    private final StringRedisTemplate redis;
    private final String prefix;

    public RedisRateLimiter(StringRedisTemplate redis, @Value("${club.redis.key-prefix:}") String keyPrefix) {
        if (!NAMESPACE.matcher(keyPrefix).matches()) {
            throw new IllegalArgumentException("Configured Redis requires a valid CLUB_REDIS_KEY_PREFIX");
        }
        this.redis = redis;
        this.prefix = keyPrefix + ":rate-limit:v1:";
    }

    public boolean allow(String bucketKey, int max, long windowMillis) {
        if (bucketKey == null || !BUCKET.matcher(bucketKey).matches()) {
            throw new IllegalArgumentException("Invalid rate-limit bucket key");
        }
        long ttlMillis = Math.max(1L, windowMillis);
        Long hits = redis.execute(INCREMENT_WINDOW, List.of(prefix + bucketKey), Long.toString(ttlMillis));
        return hits != null && hits <= max;
    }
}
