package com.openbankproject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.ui.ExtendedModelMap;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The call log is a convenience: Redis being down must not break the call it describes, or the page. */
class RedisServiceTest {

    private RedisTemplate<String, Object> redisTemplate;
    private ListOperations<String, Object> lists;
    private RedisService redisService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(RedisTemplate.class);
        lists = mock(ListOperations.class);
        when(redisTemplate.opsForList()).thenReturn(lists);
        redisService = new RedisService();
        ReflectionTestUtils.setField(redisService, "redisTemplate", redisTemplate);
    }

    @Test
    @DisplayName("saving a log entry while Redis is down is a warning, not an error")
    void saveWithoutRedis() {
        when(lists.rightPush(anyString(), anyString())).thenThrow(new RedisConnectionFailureException("refused"));

        assertThatCode(() -> redisService.saveLogToRedis("log-entry-for-session-id: s", "entry"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the page gets an empty call log while Redis is down")
    void readWithoutRedis() {
        when(lists.range(anyString(), anyLong(), anyLong())).thenThrow(new RedisConnectionFailureException("refused"));
        ExtendedModelMap model = new ExtendedModelMap();

        redisService.readLogFromRedis(new MockHttpSession(), model);

        assertThat(model.get("logEntriesForHtml")).isEqualTo(Collections.emptyList());
    }

    @Test
    @DisplayName("with Redis up the page gets the session's entries in order")
    void readWithRedis() {
        MockHttpSession session = new MockHttpSession(null, "session-under-test");
        when(lists.range("log-entry-for-session-id: session-under-test", 0, -1))
                .thenReturn(Arrays.<Object>asList("first", "second"));
        ExtendedModelMap model = new ExtendedModelMap();

        redisService.readLogFromRedis(session, model);

        assertThat(model.get("logEntriesForHtml")).isEqualTo(Arrays.asList("first", "second"));
    }

    @Test
    @DisplayName("values are stored, appended to and read back, each write renewing the time to live")
    @SuppressWarnings("unchecked")
    void valuesAndTimeToLive() {
        org.springframework.data.redis.core.ValueOperations<String, Object> values =
                mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(values);

        redisService.saveWithTTL("k", "v", 60);
        org.mockito.Mockito.verify(values).set("k", "v");
        org.mockito.Mockito.verify(redisTemplate).expire("k", 60, java.util.concurrent.TimeUnit.SECONDS);

        when(values.get("k")).thenReturn("v");
        assertThat(redisService.get("k")).isEqualTo("v");
        redisService.appendWithTTL("k", "w", 30);
        org.mockito.Mockito.verify(values).set("k", "vw");

        when(values.get("new")).thenReturn(null);
        redisService.appendWithTTL("new", "first", 30);
        org.mockito.Mockito.verify(values).set("new", "first");
        org.mockito.Mockito.verify(redisTemplate).expire("new", 30, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("a log entry is pushed to the end of the session's list, which lives five minutes")
    void logEntryIsAppended() {
        redisService.saveLogToRedis("log-entry-for-session-id: s", "entry");
        org.mockito.Mockito.verify(lists).rightPush("log-entry-for-session-id: s", "entry");
        org.mockito.Mockito.verify(redisTemplate).expire("log-entry-for-session-id: s", 300, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("a session with no log yet gets an empty list")
    void noLogYet() {
        when(lists.range(anyString(), anyLong(), anyLong())).thenReturn(null);
        ExtendedModelMap model = new ExtendedModelMap();
        redisService.readLogFromRedis(new MockHttpSession(), model);
        assertThat(model.get("logEntriesForHtml")).isEqualTo(Collections.emptyList());
    }
}
