package cn.normanclub.security;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.Mockito;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import cn.normanclub.business.AuditService;
import cn.normanclub.config.ClubConfig;
import static org.junit.jupiter.api.Assertions.*;

class RedisRateLimiterTest {
    private static ClubConfig testConfig() {
        return new ClubConfig(new MockEnvironment()
            .withProperty("club.development", "true")
            .withProperty("club.cookie-secure", "false")
            .withProperty("club.allowed-origins", "http://127.0.0.1:4180")
            .withProperty("club.encryption-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="));
    }

    @Test
    void rejectsBlankPrefixAndFallsBackToDatabaseWhenRedisThrows() {
        var template = Mockito.mock(StringRedisTemplate.class);
        assertThrows(IllegalArgumentException.class, () -> new RedisRateLimiter(template, ""));
        assertThrows(IllegalArgumentException.class, () -> new RedisRateLimiter(template, "-invalid"));

        var limiter = Mockito.mock(RedisRateLimiter.class);
        Mockito.when(limiter.allow(Mockito.anyString(), Mockito.eq(2), Mockito.eq(60_000L)))
            .thenThrow(new QueryTimeoutException("simulated redis timeout"));

        var db = Mockito.mock(SecurityMapper.class);
        var bucket = new SecurityMapper.Bucket();
        bucket.hits = 0;
        bucket.windowEnd = Long.MAX_VALUE;
        Mockito.when(db.bucket(Mockito.anyString())).thenReturn(bucket);

        var tx = Mockito.mock(PlatformTransactionManager.class);
        Mockito.when(tx.getTransaction(Mockito.any())).thenReturn(new SimpleTransactionStatus());

        ClubConfig config = testConfig();
        var abuse = new AbuseService(db, new Crypto(config), Clock.systemUTC(), config, tx, Mockito.mock(AuditService.class), Optional.of(limiter));
        assertTrue(abuse.allow("api-ip", "203.0.113.10", 2, 60_000L));
        Mockito.verify(db).ensureBucket(Mockito.anyString(), Mockito.anyLong());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_REDIS_PORT", matches = "[0-9]{4,5}")
    void enforcesWindowLimitInLiveRedis() {
        int port = Integer.parseInt(System.getenv("TEST_REDIS_PORT"));
        var connection = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", port));
        connection.afterPropertiesSet();
        var redis = new StringRedisTemplate(connection);
        String prefix = "junmao:test:" + UUID.randomUUID().toString().replace("-", "");
        try {
            var limiter = new RedisRateLimiter(redis, prefix);
            assertTrue(limiter.allow("login:abc", 2, 5_000L));
            assertTrue(limiter.allow("login:abc", 2, 5_000L));
            assertFalse(limiter.allow("login:abc", 2, 5_000L));
        } finally {
            connection.destroy();
        }
    }
}
