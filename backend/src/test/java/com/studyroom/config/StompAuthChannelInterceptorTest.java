package com.studyroom.config;

import com.studyroom.presence.PresenceService;
import com.studyroom.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** STOMP frames: token on CONNECT, membership on SUBSCRIBE, no client SEND. */
class StompAuthChannelInterceptorTest {

    private static final String ROOM = "ABC123";

    private final JwtService jwt = new JwtService("0123456789abcdef0123456789abcdef-test");
    private final MessageChannel channel = mock(MessageChannel.class);
    private PresenceService presence;
    private StompAuthChannelInterceptor interceptor;
    private UUID participant;

    @BeforeEach
    void setUp() {
        presence = mock(PresenceService.class);
        interceptor = new StompAuthChannelInterceptor(jwt, presence);
        participant = UUID.randomUUID();
    }

    private static Message<byte[]> frame(StompHeaderAccessor accessor) {
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private Message<byte[]> connect(String authorization) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        if (authorization != null) accessor.addNativeHeader("Authorization", authorization);
        return frame(accessor);
    }

    private Principal user() {
        return new UsernamePasswordAuthenticationToken(
                new JwtService.AnonymousIdentity(participant, "Ada", java.time.Instant.now().plusSeconds(60)),
                null, List.of());
    }

    private Message<byte[]> subscribe(String destination, Principal user) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination(destination);
        accessor.setSubscriptionId("sub-0");
        accessor.setUser(user);
        return frame(accessor);
    }

    @Test
    void connectWithoutTokenIsRejected() {
        assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(connect(null), channel));
        assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(connect("Bearer nope"), channel));
    }

    @Test
    void connectWithValidTokenSetsTheParticipantAsUser() {
        String token = jwt.issueToken(participant, "Ada");
        Message<?> result = interceptor.preSend(connect("Bearer " + token), channel);

        Principal user = StompHeaderAccessor.wrap(result).getUser();
        assertNotNull(user);
        var identity = (JwtService.AnonymousIdentity) ((UsernamePasswordAuthenticationToken) user).getPrincipal();
        assertEquals(participant, identity.participantId());
    }

    @Test
    void memberMaySubscribeToTheirRoomTopics() {
        when(presence.isMember(ROOM, participant)).thenReturn(true);
        for (String topic : List.of("timer", "tasks", "presence")) {
            assertDoesNotThrow(() -> interceptor.preSend(
                    subscribe("/topic/rooms/" + ROOM + "/" + topic, user()), channel));
        }
    }

    @Test
    void nonMemberCannotListenToARoom() {
        when(presence.isMember(ROOM, participant)).thenReturn(false);
        assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(
                subscribe("/topic/rooms/" + ROOM + "/timer", user()), channel));
    }

    @Test
    void unknownDestinationsAndAnonymousSubscriptionsAreRejected() {
        when(presence.isMember(anyString(), any())).thenReturn(true);
        assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(
                subscribe("/topic/rooms/" + ROOM + "/secret", user()), channel));
        assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(
                subscribe("/topic/rooms/" + ROOM + "/timer", null), channel));
    }

    @Test
    void clientsCannotPublishForgedEvents() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
        accessor.setDestination("/topic/rooms/" + ROOM + "/timer");
        accessor.setUser(user());
        assertThrows(MessageDeliveryException.class, () -> interceptor.preSend(frame(accessor), channel));
    }
}
