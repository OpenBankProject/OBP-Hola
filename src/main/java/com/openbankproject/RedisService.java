package com.openbankproject;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.ui.Model;

import javax.servlet.http.HttpSession;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
public class RedisService {
    private static final Logger logger = LoggerFactory.getLogger(RedisService.class);

    @Autowired
    private RedisTemplate<String, Object> redisTemplate;

    public void save(String key, String value) {
        redisTemplate.opsForValue().set(key, value);
    }

    // Save a value with a TTL (Time-to-Live)
    public void saveWithTTL(String key, String value, long timeoutInSeconds) {
        save(key, value);
        // Set TTL for the key
        redisTemplate.expire(key, timeoutInSeconds, TimeUnit.SECONDS);
    }

    // Save a value with a TTL (Time-to-Live)
    public void appendWithTTL(String key, String value, long timeoutInSeconds) {
        String currentValue = get(key);
        String currentValuePrintFriendly = currentValue != null ? currentValue : "";
        save(key, currentValuePrintFriendly + value);
        // Set TTL for the key
        redisTemplate.expire(key, timeoutInSeconds, TimeUnit.SECONDS);
    }


    public String get(String key) {
        return (String) redisTemplate.opsForValue().get(key);
    }

    /**
     * Adds an entry to the call log shown on Hola's pages. The log is a convenience, so when Redis
     * cannot be reached the entry is dropped with a warning and the call it describes goes ahead.
     */
    public void saveLogToRedis(String key, String value) {
        try {
            appendToListWithTTL(key, value, 300);
        } catch (RuntimeException e) {
            logger.warn("Call log entry not saved, Redis is not reachable: {}", e.getMessage());
        }
    }

    /** The session's call log for the page; empty when Redis cannot be reached. */
    public void readLogFromRedis(HttpSession session, Model model) {
        String key = "log-entry-for-session-id: " + session.getId();
        List<Object> logEntries;
        try {
            logEntries = getStringList(key);
        } catch (RuntimeException e) {
            logger.warn("Call log not read, Redis is not reachable: {}", e.getMessage());
            logEntries = null;
        }
        List<Object> logEntriesAsStrings = logEntries == null ? Collections.emptyList()
                : logEntries.stream().map(Object::toString).collect(Collectors.toList());
        model.addAttribute("logEntriesForHtml", logEntriesAsStrings);
    }


    public void appendToListWithTTL(String key, String value, long timeoutInSeconds) {
        // Add each string in the list to Redis list
        redisTemplate.opsForList().rightPush(key, value);
        // Set TTL for the key
        redisTemplate.expire(key, timeoutInSeconds, TimeUnit.SECONDS);
    }

    public List<Object> getStringList(String key) {
        // Retrieve the entire list from Redis
        return redisTemplate.opsForList().range(key, 0, -1);
    }
}
