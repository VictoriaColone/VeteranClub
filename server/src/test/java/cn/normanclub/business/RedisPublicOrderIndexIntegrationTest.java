package cn.normanclub.business;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "TEST_REDIS_PORT", matches = "[0-9]{4,5}")
class RedisPublicOrderIndexIntegrationTest {
    @Test
    void sharesShortLivedIdsAndRejectsAPreInvalidationFill() {
        int port = Integer.parseInt(System.getenv("TEST_REDIS_PORT"));
        var connection = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        connection.afterPropertiesSet();
        var redis = new StringRedisTemplate(connection);
        String prefix = "redis-order-test-" + UUID.randomUUID();
        String key = prefix + ":public-orders:v1";
        try {
            var first = new RedisPublicOrderIndex(redis, prefix);
            var second = new RedisPublicOrderIndex(redis, prefix);
            var previous = first.read();
            assertNull(previous.ids());

            second.invalidate();
            first.saveIfUnchanged(previous, List.of("order-before-commit"));
            assertNull(first.read().ids());

            first.saveIfUnchanged(first.read(), List.of("order-after-commit"));
            assertEquals(List.of("order-after-commit"), second.read().ids());
            Long ttl = redis.getExpire(key, TimeUnit.MILLISECONDS);
            assertNotNull(ttl);
            assertTrue(ttl > 0 && ttl <= 5_000);

            second.invalidate();
            assertNull(first.read().ids());
            second.saveIfUnchanged(second.read(), List.of());
            assertEquals(List.of(), first.read().ids());
        } finally {
            try {
                redis.delete(key);
            } finally {
                connection.destroy();
            }
        }
    }
}
