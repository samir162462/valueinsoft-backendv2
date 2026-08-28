package com.example.valueinsoftbackend.Config;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.jsontype.impl.LaissezFaireSubTypeValidator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Configuration
@EnableCaching
public class CacheConfig {

    public static final String CATEGORY_JSON_FLAT = "categoryJsonFlat";
    public static final String CATEGORY_PAIRS = "categoryPairs";
    public static final String MAIN_MAJORS = "mainMajors";
    public static final String COMPANY_BY_OWNER = "companyByOwner";
    public static final String COMPANY_BRANCHES_BY_USER = "companyBranchesByUser";
    public static final String COMPANY_BY_ID = "companyById";
    public static final String BRANCHES_BY_COMPANY = "branchesByCompany";
    public static final String BRANCH_BY_ID = "branchById";
    public static final String BRANCH_SETTINGS_BUNDLE = "branchSettingsBundle";
    public static final String DASHBOARD_BRANCH_SUMMARY = "dashboardBranchSummary";
    public static final String DASHBOARD_COMPANY_SUMMARY = "dashboardCompanySummary";
    public static final String USER_PERFORMANCE = "userPerformance";
    public static final String DASHBOARD_CHARTS = "dashboardCharts";
    public static final String DASHBOARD_TOP_PERFORMERS = "dashboardTopPerformers";

    static final int DEFAULT_LOCAL_MAX_ENTRIES = 256;

    static final Map<String, Duration> CACHE_TTLS = Map.ofEntries(
            Map.entry(CATEGORY_JSON_FLAT, Duration.ofMinutes(5)),
            Map.entry(CATEGORY_PAIRS, Duration.ofMinutes(5)),
            Map.entry(MAIN_MAJORS, Duration.ofMinutes(10)),
            Map.entry(COMPANY_BY_OWNER, Duration.ofMinutes(5)),
            Map.entry(COMPANY_BRANCHES_BY_USER, Duration.ofMinutes(5)),
            Map.entry(COMPANY_BY_ID, Duration.ofMinutes(5)),
            Map.entry(BRANCHES_BY_COMPANY, Duration.ofMinutes(5)),
            Map.entry(BRANCH_BY_ID, Duration.ofMinutes(10)),
            Map.entry(BRANCH_SETTINGS_BUNDLE, Duration.ofMinutes(5)),
            Map.entry(DASHBOARD_BRANCH_SUMMARY, Duration.ofSeconds(60)),
            Map.entry(DASHBOARD_COMPANY_SUMMARY, Duration.ofSeconds(60)),
            Map.entry(USER_PERFORMANCE, Duration.ofSeconds(60)),
            Map.entry(DASHBOARD_CHARTS, Duration.ofSeconds(60)),
            Map.entry(DASHBOARD_TOP_PERFORMERS, Duration.ofSeconds(60))
    );

    @Bean
    @Primary
    public CacheManager cacheManager(RedisConnectionFactory redisConnectionFactory,
                                     RedisCacheConfiguration redisCacheConfiguration,
                                     @Value("${vls.cache.redis.enabled:false}") boolean redisEnabled,
                                     @Value("${vls.cache.local.maximum-entries-per-cache:256}") int localMaximumEntries) {
        if (!redisEnabled) {
            return localCacheManager(localMaximumEntries);
        }

        return RedisCacheManager.builder(redisConnectionFactory)
                .cacheDefaults(redisCacheConfiguration)
                .withInitialCacheConfigurations(CACHE_TTLS.entrySet().stream().collect(
                        java.util.stream.Collectors.toUnmodifiableMap(
                                Map.Entry::getKey,
                                entry -> redisCacheConfiguration.entryTtl(entry.getValue()))))
                .build();
    }

    SimpleCacheManager localCacheManager(int configuredMaximumEntries) {
        int maximumEntries = Math.max(1, configuredMaximumEntries);
        List<CaffeineCache> caches = new ArrayList<>(CACHE_TTLS.size());
        CACHE_TTLS.forEach((cacheName, ttl) -> {
            com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache = Caffeine.newBuilder()
                    .maximumSize(maximumEntries)
                    .expireAfterWrite(ttl)
                    .recordStats()
                    .build();
            caches.add(new CaffeineCache(cacheName, nativeCache, false));
        });

        SimpleCacheManager cacheManager = new SimpleCacheManager();
        cacheManager.setCaches(caches);
        return cacheManager;
    }

    @Bean
    public RedisCacheConfiguration redisCacheConfiguration(
            ObjectMapper objectMapper,
            @Value("${vls.cache.ttl-minutes:5}") long ttlMinutes
    ) {
        ObjectMapper cacheMapper = objectMapper.copy();
        cacheMapper.activateDefaultTyping(
                LaissezFaireSubTypeValidator.instance,
                ObjectMapper.DefaultTyping.NON_FINAL,
                JsonTypeInfo.As.PROPERTY
        );

        return RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofMinutes(Math.max(1, ttlMinutes)))
                .disableCachingNullValues()
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(
                        new GenericJackson2JsonRedisSerializer(cacheMapper)
                ));
    }

    @Bean
    public RedisCacheManagerBuilderCustomizer redisCacheManagerBuilderCustomizer() {
        return builder -> builder.enableStatistics();
    }
}
