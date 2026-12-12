package com.mealplanner.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
@Configuration
@EnableCaching
public class CacheConfig {

    @Bean
    public CacheManager cacheManager() {
        return new ConcurrentMapCacheManager("meal-search", "meal-options");
    }

    // Periodically clear in-memory MealDB caches so entries stay bounded and fresh
    @Scheduled(fixedRate = 3_600_000)
    @CacheEvict(value = {"meal-search", "meal-options"}, allEntries = true)
    public void evictMealCaches() {
        log.debug("Cleared MealDB caches");
    }
}
