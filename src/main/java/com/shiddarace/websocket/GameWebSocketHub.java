package com.shiddarace.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shiddarace.features.game.GameService;
import com.shiddarace.features.game.dto.GameView;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

@Component
public class GameWebSocketHub extends TextWebSocketHandler {

    private final GameService gameService;
    private final ObjectMapper objectMapper;
    private final Map<String, Set<ClientSession>> rooms = new ConcurrentHashMap<>();
    private final Map<String, ClientSession> byRawSessionId = new ConcurrentHashMap<>();

    public GameWebSocketHub(GameService gameService, ObjectMapper objectMapper) {
        this.gameService = gameService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession rawSession) throws Exception {
        Credentials c = credentials(rawSession.getUri());
        if (c == null || !gameService.authenticate(c.roomCode(), c.playerId(), c.token())) {
            rawSession.close(CloseStatus.POLICY_VIOLATION.withReason("Invalid player session"));
            return;
        }

        ConcurrentWebSocketSessionDecorator safeSession = new ConcurrentWebSocketSessionDecorator(rawSession, 5000, 256 * 1024);
        ClientSession client = new ClientSession(rawSession.getId(), c.roomCode(), c.playerId(), c.token(), safeSession);
        rooms.computeIfAbsent(c.roomCode(), ignored -> new CopyOnWriteArraySet<>()).add(client);
        byRawSessionId.put(rawSession.getId(), client);
        sendState(client);
        broadcastRoom(c.roomCode());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // Game mutations intentionally do NOT happen over raw WebSocket messages.
        // REST actions pass through the same server-side room lock and version validation.
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        removeSession(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {
        removeSession(session.getId());
        if (session.isOpen()) session.close(CloseStatus.SERVER_ERROR);
    }

    public void broadcastRoom(String rawRoomCode) {
        String roomCode = rawRoomCode.toUpperCase();
        Set<ClientSession> sessions = rooms.get(roomCode);
        if (sessions == null) return;
        for (ClientSession client : sessions) {
            try {
                sendState(client);
            } catch (Exception ex) {
                removeSession(client.rawSessionId());
            }
        }
    }

    private void sendState(ClientSession client) throws IOException {
        if (!client.session().isOpen()) return;
        GameView view = gameService.getView(client.roomCode(), client.playerId(), client.token());
        String payload = objectMapper.writeValueAsString(Map.of("type", "STATE", "state", view));
        client.session().sendMessage(new TextMessage(payload));
    }

    private void removeSession(String rawSessionId) {
        ClientSession client = byRawSessionId.remove(rawSessionId);
        if (client == null) return;
        Set<ClientSession> set = rooms.get(client.roomCode());
        if (set != null) {
            set.remove(client);
            if (set.isEmpty()) rooms.remove(client.roomCode());
        }
    }

    private Credentials credentials(URI uri) {
        if (uri == null) return null;
        var params = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
        String roomCode = params.getFirst("roomCode");
        String playerId = params.getFirst("playerId");
        String token = params.getFirst("token");
        if (roomCode == null || playerId == null || token == null) return null;
        return new Credentials(roomCode.trim().toUpperCase(), playerId, token);
    }

    private record Credentials(String roomCode, String playerId, String token) {}
    private record ClientSession(String rawSessionId, String roomCode, String playerId, String token, WebSocketSession session) {}
}
