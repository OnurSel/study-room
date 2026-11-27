package com.studyroom.integration;

import com.studyroom.config.SecurityConfig;
import com.studyroom.room.RoomController;
import com.studyroom.room.RoomService;
import com.studyroom.security.JwtAuthenticationFilter;
import com.studyroom.security.JwtService;
import com.studyroom.security.RateLimitFilter;
import com.studyroom.security.RateLimitService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Proves the rate limiter is wired into the security chain and keyed per participant. */
@WebMvcTest(RoomController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, RateLimitFilter.class})
@TestPropertySource(properties = "STUDYROOM_JWT_SECRET=0123456789abcdef0123456789abcdef-test")
class RateLimitWiringTest {

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @MockBean RoomService rooms;
    @MockBean RateLimitService limiter;

    @Test
    void overQuotaReturns429WithRetryAfter() throws Exception {
        UUID participant = UUID.randomUUID();
        when(limiter.allow(eq("read"), eq(participant.toString()), anyLong(), any(Duration.class)))
                .thenReturn(false);
        mvc.perform(get("/api/v1/rooms/ABC123")
                        .header("Authorization", "Bearer " + jwt.issueToken(participant, "Ada")))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60"));
        verifyNoInteractions(rooms);
    }

    @Test
    void withinQuotaReachesController() throws Exception {
        when(limiter.allow(anyString(), anyString(), anyLong(), any())).thenReturn(true);
        when(rooms.findRoom("ABC123")).thenReturn(Optional.empty());
        mvc.perform(get("/api/v1/rooms/ABC123")
                        .header("Authorization", "Bearer " + jwt.issueToken(UUID.randomUUID(), "Ada")))
                .andExpect(status().isNotFound());
    }

    @Test
    void redisOutageFailsOpen() throws Exception {
        when(limiter.allow(anyString(), anyString(), anyLong(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));
        when(rooms.findRoom("ABC123")).thenReturn(Optional.empty());
        mvc.perform(get("/api/v1/rooms/ABC123")
                        .header("Authorization", "Bearer " + jwt.issueToken(UUID.randomUUID(), "Ada")))
                .andExpect(status().isNotFound());
    }

    @Test
    void requestsWithoutTokenAreNotCountedAndStillRejected() throws Exception {
        int s = mvc.perform(get("/api/v1/rooms/ABC123")).andReturn().getResponse().getStatus();
        org.junit.jupiter.api.Assertions.assertTrue(s == 401 || s == 403, "status was " + s);
        verifyNoInteractions(limiter);
    }
}
