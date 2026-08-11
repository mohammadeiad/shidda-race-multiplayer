# Shidda Race Online Multiplayer

A server-authoritative online version of **Shidda Race** built with Java 17, Spring Boot 3.5.16, REST, native WebSockets, and a browser frontend.

## What is implemented

- 1-player solo testing or 2–6 players in private rooms
- 6-character room codes
- Create room / join room / host starts match
- Each player uses a separate phone or computer
- Each player sees only their own private hand
- Everyone sees exposed ground cards and shared lanes
- Shared Ace → Queen sequences
- 2 copies of every standard card
- Configurable Jokers
- Multiple lanes of the same suit
- Ace starts its own suit lane
- King or Joker can start **any** suit lane while acting as that suit's Ace
- King/Joker can represent the next missing rank in an existing lane
- King/Joker can optionally act as Queen to close a lane after Jack
- An exposed table King/Joker can be moved into the player's hand for later
- Sequence lanes are compact by default while keeping wildcard positions visible and replaceable
- The real card can replace a King/Joker and the player takes the wildcard into hand
- Completed Queen lanes move to the burn pile
- Burn pile is reshuffled when the draw pile runs out
- 5 hand cards + 5 ground cards
- Final-stage win rule
- Drag-and-drop play with highlighted legal destinations and a persistent hand dock
- Continuing race positions: finishers are ranked and play continues until everyone has a place
- Real-time board updates through WebSocket
- Reconnect support using the player's stored browser session
- Server-side move validation
- Strict turn locking and stale-request protection

## The important multiplayer rule: only one player can play

The browser does **not** decide whose turn it is.

Each `GameRoom` has a fair `ReentrantLock`. Every mutation enters that lock before checking or changing game state.

Every action must also include the exact `expectedVersion` of the board that the player saw. Inside the lock the backend checks, in this order:

1. Player id/token are valid.
2. Game is active.
3. Request version equals the current room version.
4. Requesting player is the current player.
5. The player really owns the card.
6. The requested move is legal on the current board.
7. Only then is the room mutated.
8. The room version is incremented.
9. A personalized state is broadcast to every connected player.

This means two players clicking at nearly the same time cannot both change the game. The included concurrency test sends simultaneous requests and verifies that exactly one request can succeed for a turn/version.

## Run locally

Requirements:

- JDK 17+
- Maven 3.9+

From the project folder:

```bash
mvn spring-boot:run
```

Then open:

```text
http://localhost:8080
```

## Let friends join on the same Wi-Fi

Run the server on one computer.

On Windows, find that computer's IPv4 address:

```bash
ipconfig
```

For example, if it is `192.168.1.25`, your friends open:

```text
http://192.168.1.25:8080
```

The host creates a room and shares the room code or invite link.

If Windows Firewall asks about Java/network access, allow the private network if you want other devices on that LAN to reach the server.

## Let friends join from different places

The Spring Boot server must be reachable from the public internet. Deploy this project/JAR or Docker image to a public server and give everyone the same HTTPS URL.

Docker build/run:

```bash
docker build -t shidda-race .
docker run --rm -p 8080:8080 shidda-race
```

For a real public deployment, put HTTPS in front of the application so the browser uses `wss://` for the WebSocket connection.

## Current persistence behavior

Rooms are stored in memory. If the Spring Boot process restarts, active rooms disappear. The browser keeps its player id/token for reconnecting while the same server process and room still exist.

A later production version can store games in PostgreSQL/Redis and use a distributed room lock if multiple backend instances are deployed.

## Project structure

```text
src/main/java/com/shiddarace
├── common
├── features
│   ├── game
│   │   ├── dto
│   │   ├── model
│   │   └── GameService.java
│   └── room
│       └── RoomController.java
└── websocket
    ├── GameWebSocketHub.java
    └── WebSocketConfig.java
```

Static web UI:

```text
src/main/resources/static
├── index.html
├── styles.css
└── app.js
```

## API overview

```text
POST /api/rooms
POST /api/rooms/{code}/join
GET  /api/rooms/{code}/state
POST /api/rooms/{code}/start
POST /api/rooms/{code}/actions
WS   /ws
```

Authenticated game calls use:

```text
X-Player-Id
X-Player-Token
```

The WebSocket receives a personalized `STATE` snapshot after every accepted game change.
