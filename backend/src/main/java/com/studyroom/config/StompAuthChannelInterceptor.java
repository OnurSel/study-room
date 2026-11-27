package com.studyroom.config;

import com.studyroom.presence.PresenceService;
import com.studyroom.security.JwtService;
import io.jsonwebtoken.JwtException;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Authenticates and authorizes every inbound STOMP frame.
 *
 * <ul>
 *   <li><b>CONNECT</b>: requires {@code Authorization: Bearer <jwt>}; the
 *       verified anonymous identity becomes the session's user.</li>
 *   <li><b>SUBSCRIBE</b>: only to {@code /topic/rooms/{code}/(timer|tasks|presence)}
 *       and only for participants who have joined that room. Nobody can listen
 *       to a room without appearing in its presence list.</li>
 *   <li><b>SEND</b>: rejected. All changes go through the REST API. Without
 *       this rule the in-memory broker would relay a client's SEND to
 *       {@code /topic/...} straight to every subscriber, letting anyone with a
 *       connection broadcast a forged timer state.</li>
 * </ul>
 * A rejected frame raises an exception; Spring answers with a STOMP ERROR
 * frame and closes the connection.
 */
@Component
public class StompAuthChannelInterceptor implements ChannelInterceptor {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final Pattern ROOM_TOPIC =
            Pattern.compile("^/topic/rooms/([A-Z0-9]{6,12})/(timer|tasks|presence)$");

    private final JwtService jwtService;
    private final PresenceService presence;

    /** {@code @Lazy} breaks the cycle WebSocketConfig -> interceptor -> PresenceService -> broker template. */
    public StompAuthChannelInterceptor(JwtService jwtService, @Lazy PresenceService presence) {
        this.jwtService = Objects.requireNonNull(jwtService, "jwtService");
        this.presence = Objects.requireNonNull(presence, "presence");
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor =
                MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message; // heartbeats and other non-STOMP frames
        }
        StompCommand command = accessor.getCommand();
        switch (command) {
            case CONNECT, STOMP -> accessor.setUser(authenticate(accessor));
            case SUBSCRIBE -> authorizeSubscription(accessor);
            case SEND -> throw new MessageDeliveryException("Clients cannot publish messages; use the REST API");
            default -> { } // UNSUBSCRIBE, DISCONNECT, ACK, NACK need no checks
        }
        return message;
    }

    private Principal authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX) || header.length() == BEARER_PREFIX.length()) {
            throw new MessageDeliveryException("Missing bearer token");
        }
        try {
            JwtService.AnonymousIdentity identity =
                    jwtService.verifyToken(header.substring(BEARER_PREFIX.length()));
            return new UsernamePasswordAuthenticationToken(identity, null, List.of());
        } catch (JwtException | IllegalArgumentException e) {
            throw new MessageDeliveryException("Invalid or expired token");
        }
    }

    private void authorizeSubscription(StompHeaderAccessor accessor) {
        JwtService.AnonymousIdentity identity = identityOf(accessor.getUser());
        String destination = accessor.getDestination();
        Matcher matcher = destination == null ? null : ROOM_TOPIC.matcher(destination);
        if (matcher == null || !matcher.matches()) {
            throw new MessageDeliveryException("Subscription destination is not allowed");
        }
        String roomCode = matcher.group(1);
        boolean member;
        try {
            member = presence.isMember(roomCode, identity.participantId());
        } catch (IllegalArgumentException e) { // room expired or does not exist
            member = false;
        }
        if (!member) {
            throw new MessageDeliveryException("Join the room before subscribing to it");
        }
    }

    private static JwtService.AnonymousIdentity identityOf(Principal user) {
        if (user instanceof UsernamePasswordAuthenticationToken token
                && token.getPrincipal() instanceof JwtService.AnonymousIdentity identity) {
            return identity;
        }
        throw new MessageDeliveryException("Not authenticated");
    }
}
