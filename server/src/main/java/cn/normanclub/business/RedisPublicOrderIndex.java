package cn.normanclub.business;

import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** Short-lived shared index. Redis stores candidate IDs, never order fields. */
@Component
@ConditionalOnProperty(prefix = "club.redis", name = "enabled", havingValue = "true")
public class RedisPublicOrderIndex {
    public static final int MAX_IDS = 1_000;
    private static final int MAX_ID_LENGTH = 48;
    private static final String IDS_PREFIX = "ids:";
    private static final int MAX_WIRE_LENGTH = IDS_PREFIX.length() + MAX_IDS * (MAX_ID_LENGTH + 1) - 1;
    private static final Duration SNAPSHOT_TTL = Duration.ofSeconds(5);
    private static final Duration INVALIDATION_TTL = Duration.ofSeconds(30);
    private static final Pattern NAMESPACE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9:_-]{0,63}");
    private static final Pattern ORDER_ID = Pattern.compile("[A-Za-z0-9_-]{1," + MAX_ID_LENGTH + "}");
    private static final DefaultRedisScript<Long> SAVE_IF_UNCHANGED = new DefaultRedisScript<>("""
        local current = redis.call('GET', KEYS[1])
        if (ARGV[1] == 'missing' and not current) or (ARGV[1] == 'present' and current == ARGV[2]) then
            redis.call('SET', KEYS[1], ARGV[3], 'PX', ARGV[4])
            return 1
        end
        return 0
        """, Long.class);

    private final StringRedisTemplate redis;
    private final String key;

    // A null ID list is a miss; an empty list is a cached empty pool.
    public record Snapshot(String wireValue, List<String> ids) { }

    public RedisPublicOrderIndex(StringRedisTemplate redis, @Value("${club.redis.key-prefix:}") String keyPrefix) {
        if (!NAMESPACE.matcher(keyPrefix).matches()) {
            throw new IllegalArgumentException("Configured Redis requires a valid CLUB_REDIS_KEY_PREFIX");
        }
        this.redis = redis;
        key = keyPrefix + ":public-orders:v1";
    }

    public Snapshot read() {
        String value = redis.opsForValue().get(key);
        if (value == null || !value.startsWith(IDS_PREFIX) || value.length() > MAX_WIRE_LENGTH) {
            return new Snapshot(value, null);
        }
        if (value.length() == IDS_PREFIX.length()) return new Snapshot(value, List.of());
        List<String> ids = Arrays.asList(value.substring(IDS_PREFIX.length()).split(",", MAX_IDS + 1));
        return new Snapshot(value, validIds(ids) ? List.copyOf(ids) : null);
    }

    public void saveIfUnchanged(Snapshot expected, List<String> ids) {
        if (expected.ids() != null || !validIds(ids)) return;
        String observed = expected.wireValue();
        redis.execute(SAVE_IF_UNCHANGED, List.of(key), observed == null ? "missing" : "present",
            observed == null ? "" : observed, IDS_PREFIX + String.join(",", ids), Long.toString(SNAPSHOT_TTL.toMillis()));
    }

    public void invalidate() {
        // A unique marker prevents a reader that saw the prior value (or no key) from restoring stale IDs.
        redis.opsForValue().set(key, "dirty:" + UUID.randomUUID(), INVALIDATION_TTL);
    }

    private static boolean validIds(List<String> ids) {
        if (ids.size() > MAX_IDS) return false;
        Set<String> unique = new HashSet<>();
        for (String id : ids) {
            if (id == null || !ORDER_ID.matcher(id).matches() || !unique.add(id)) return false;
        }
        return true;
    }
}
