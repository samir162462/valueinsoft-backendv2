package com.example.valueinsoftbackend.Config;

import com.github.benmanes.caffeine.cache.Cache;
import org.junit.jupiter.api.Test;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class CacheConfigTest {

    @Test
    void localCachesIncludeEveryDeclaredCacheAndStayBounded() {
        CacheConfig config = new CacheConfig();
        SimpleCacheManager manager = config.localCacheManager(256);
        manager.initializeCaches();

        assertThat(manager.getCacheNames()).hasSize(14)
                .contains(CacheConfig.DASHBOARD_CHARTS, CacheConfig.DASHBOARD_TOP_PERFORMERS);

        CaffeineCache springCache = (CaffeineCache) manager.getCache(CacheConfig.COMPANY_BY_OWNER);
        assertThat(springCache).isNotNull();
        for (int index = 0; index < 1_000; index++) {
            springCache.put("tenant-user-" + index, "company-" + index);
        }

        Cache<Object, Object> nativeCache = springCache.getNativeCache();
        nativeCache.cleanUp();
        assertThat(nativeCache.estimatedSize()).isLessThanOrEqualTo(256);
        assertThat(nativeCache.stats().evictionCount()).isGreaterThan(0);
    }

    @Test
    void localAndRedisDefinitionsShareTheRequiredTtls() {
        assertThat(CacheConfig.CACHE_TTLS.get(CacheConfig.CATEGORY_JSON_FLAT))
                .isEqualTo(Duration.ofMinutes(5));
        assertThat(CacheConfig.CACHE_TTLS.get(CacheConfig.MAIN_MAJORS))
                .isEqualTo(Duration.ofMinutes(10));
        assertThat(CacheConfig.CACHE_TTLS.get(CacheConfig.DASHBOARD_BRANCH_SUMMARY))
                .isEqualTo(Duration.ofSeconds(60));
        assertThat(CacheConfig.CACHE_TTLS.get(CacheConfig.DASHBOARD_CHARTS))
                .isEqualTo(Duration.ofSeconds(60));
        assertThat(CacheConfig.CACHE_TTLS.get(CacheConfig.DASHBOARD_TOP_PERFORMERS))
                .isEqualTo(Duration.ofSeconds(60));
    }
}
