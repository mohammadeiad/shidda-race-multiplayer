package com.shiddarace.features.room;

import com.shiddarace.features.game.GameService;
import com.shiddarace.features.game.dto.*;
import com.shiddarace.websocket.GameWebSocketHub;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private final GameService gameService;
    private final GameWebSocketHub webSocketHub;

    public RoomController(GameService gameService, GameWebSocketHub webSocketHub) {
        this.gameService = gameService;
        this.webSocketHub = webSocketHub;
    }

    @PostMapping
    public RoomSessionResponse create(@Valid @RequestBody CreateRoomRequest request) {
        return gameService.createRoom(request);
    }

    @PostMapping("/{code}/join")
    public RoomSessionResponse join(@PathVariable String code, @Valid @RequestBody JoinRoomRequest request) {
        RoomSessionResponse response = gameService.joinRoom(code, request);
        webSocketHub.broadcastRoom(response.roomCode());
        return response;
    }

    @GetMapping("/{code}/state")
    public GameView state(
            @PathVariable String code,
            @RequestHeader("X-Player-Id") String playerId,
            @RequestHeader("X-Player-Token") String playerToken) {
        return gameService.getView(code, playerId, playerToken);
    }

    @PostMapping("/{code}/start")
    public GameView start(
            @PathVariable String code,
            @RequestHeader("X-Player-Id") String playerId,
            @RequestHeader("X-Player-Token") String playerToken) {
        GameView view = gameService.startRoom(code, playerId, playerToken);
        webSocketHub.broadcastRoom(view.roomCode());
        return view;
    }

    @PostMapping("/{code}/actions")
    public ResponseEntity<GameView> action(
            @PathVariable String code,
            @RequestHeader("X-Player-Id") String playerId,
            @RequestHeader("X-Player-Token") String playerToken,
            @Valid @RequestBody ActionRequest request) {
        GameView view = gameService.executeAction(code, playerId, playerToken, request);
        webSocketHub.broadcastRoom(view.roomCode());
        return ResponseEntity.ok(view);
    }
}
