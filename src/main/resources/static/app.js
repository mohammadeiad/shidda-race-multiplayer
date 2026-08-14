(() => {
  "use strict";

  const app = document.getElementById("app");
  const SESSION_KEY = "shidda-race-online-session-v1";

  let session = loadSession();
  let view = null;
  let ws = null;
  let selected = null;
  let connected = false;
  let actionPending = false;
  let toast = null;
  let reconnectTimer = null;
  let pointerDrag = null;
  let suppressCardClickUntil = 0;
  let dragScrollFrame = null;
  let dragScrollVelocity = 0;
  const expandedLanes = new Set();

  function loadSession() {
    try { return JSON.parse(localStorage.getItem(SESSION_KEY) || "null"); }
    catch (_) { return null; }
  }

  function saveSession(value) {
    session = value;
    if (value) localStorage.setItem(SESSION_KEY, JSON.stringify(value));
    else localStorage.removeItem(SESSION_KEY);
  }

  function escapeHtml(value) {
    return String(value ?? "")
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;")
      .replaceAll('"', "&quot;")
      .replaceAll("'", "&#039;");
  }

  function apiHeaders() {
    return session ? {
      "Content-Type": "application/json",
      "X-Player-Id": session.playerId,
      "X-Player-Token": session.playerToken,
    } : { "Content-Type": "application/json" };
  }

  async function api(url, options = {}) {
    const response = await fetch(url, options);
    const text = await response.text();
    const payload = text ? JSON.parse(text) : null;
    if (!response.ok) {
      const err = new Error(payload?.message || `Request failed (${response.status})`);
      err.code = payload?.code;
      err.status = response.status;
      throw err;
    }
    return payload;
  }

  function showToast(message, isError = false) {
    toast = { message, isError };
    render();
    setTimeout(() => {
      if (toast?.message === message) {
        toast = null;
        render();
      }
    }, 3200);
  }

  async function createRoom(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    try {
      const result = await api("/api/rooms", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          playerName: String(form.get("playerName") || "").trim(),
          maxPlayers: Number(form.get("maxPlayers")),
          jokerCount: Number(form.get("jokerCount")),
        }),
      });
      saveSession(result);
      view = null;
      selected = null;
      await fetchState();
      connectWebSocket();
    } catch (err) {
      showToast(err.message, true);
    }
  }

  async function joinRoom(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const code = String(form.get("roomCode") || "").trim().toUpperCase();
    try {
      const result = await api(`/api/rooms/${encodeURIComponent(code)}/join`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ playerName: String(form.get("playerName") || "").trim() }),
      });
      saveSession(result);
      view = null;
      selected = null;
      await fetchState();
      connectWebSocket();
    } catch (err) {
      showToast(err.message, true);
    }
  }

  async function fetchState() {
    if (!session) return;
    try {
      view = await api(`/api/rooms/${encodeURIComponent(session.roomCode)}/state`, {
        headers: apiHeaders(),
      });
      if (!view.yourTurn) selected = null;
      actionPending = false;
      render();
    } catch (err) {
      if (err.status === 404 || err.status === 401) {
        leaveLocal(false);
        showToast("That room/session no longer exists. Create or join again.", true);
      } else {
        showToast(err.message, true);
      }
    }
  }

  function connectWebSocket() {
    if (!session) return;
    if (ws) {
      try { ws.close(); } catch (_) {}
      ws = null;
    }
    clearTimeout(reconnectTimer);

    const proto = location.protocol === "https:" ? "wss:" : "ws:";
    const params = new URLSearchParams({
      roomCode: session.roomCode,
      playerId: session.playerId,
      token: session.playerToken,
    });
    ws = new WebSocket(`${proto}//${location.host}/ws?${params}`);

    ws.onopen = () => {
      connected = true;
      render();
    };

    ws.onmessage = event => {
      try {
        const message = JSON.parse(event.data);
        if (message.type === "STATE") {
          const previousVersion = view?.version;
          view = message.state;
          if (!view.yourTurn || previousVersion !== view.version) selected = null;
          actionPending = false;
          render();
        }
      } catch (_) {}
    };

    ws.onclose = () => {
      connected = false;
      render();
      if (session) reconnectTimer = setTimeout(connectWebSocket, 1500);
    };

    ws.onerror = () => {
      connected = false;
      render();
    };
  }

  async function startGame() {
    if (!session || actionPending) return;
    actionPending = true;
    render();
    try {
      view = await api(`/api/rooms/${encodeURIComponent(session.roomCode)}/start`, {
        method: "POST",
        headers: apiHeaders(),
      });
      selected = null;
    } catch (err) {
      showToast(err.message, true);
    } finally {
      actionPending = false;
      render();
    }
  }

  async function sendAction(payload) {
    if (!session || !view || !view.yourTurn || actionPending) return;
    const requestVersion = view.version;
    actionPending = true;
    render();
    try {
      view = await api(`/api/rooms/${encodeURIComponent(session.roomCode)}/actions`, {
        method: "POST",
        headers: apiHeaders(),
        body: JSON.stringify({ ...payload, expectedVersion: requestVersion }),
      });
      selected = null;
    } catch (err) {
      selected = null;
      if (err.code === "STALE_STATE" || err.code === "NOT_YOUR_TURN") {
        await fetchState();
      }
      showToast(err.message, true);
    } finally {
      actionPending = false;
      render();
    }
  }

  function selectCard(source, cardId) {
    if (!view?.yourTurn || actionPending) return;
    if (Date.now() < suppressCardClickUntil) return;
    if (selected?.cardId === cardId && selected?.source === source) selected = null;
    else selected = { source, cardId };
    render();
  }

  function legalMoves(cardId) {
    return view?.legalMoves?.[cardId] || [];
  }

  function moveDropKey(move) {
    if (move.actionType === "START_SEQUENCE") return `start:${move.suit}`;
    if (move.actionType === "APPEND_TO_SEQUENCE") return `append:${move.sequenceId}`;
    if (move.actionType === "REPLACE_WILDCARD") return `replace:${move.sequenceId}:${move.slotIndex}`;
    return "";
  }

  function moveForDrop(cardId, dropKey) {
    return legalMoves(cardId).find(move => moveDropKey(move) === dropKey);
  }

  function canDrop(cardId, source, dropKey) {
    if (dropKey === "hand") {
      return source === "GROUND" && view?.exposedGround?.id === cardId && view.exposedGround.wildcard;
    }
    return dropKey === "burn" ? source === "HAND" : Boolean(moveForDrop(cardId, dropKey));
  }

  function dropTargetState(dropKey) {
    if (!selected) return "";
    return canDrop(selected.cardId, selected.source, dropKey) ? " valid-drop" : " invalid-drop";
  }

  function highlightDropTargets(cardId, source, active) {
    document.querySelectorAll("[data-drop-key]").forEach(element => {
      element.classList.toggle("valid-drop", active && canDrop(cardId, source, element.dataset.dropKey));
      element.classList.toggle("invalid-drop", active && !canDrop(cardId, source, element.dataset.dropKey));
    });
    document.body.classList.toggle("dragging-card", active);
  }

  function updateDragAutoScroll(clientY) {
    if (!Number.isFinite(clientY) || clientY <= 0) return;
    const edgeSize = Math.min(130, window.innerHeight * 0.2);
    let velocity = 0;
    if (clientY < edgeSize) {
      velocity = -Math.ceil(4 + 20 * (edgeSize - clientY) / edgeSize);
    } else if (clientY > window.innerHeight - edgeSize) {
      velocity = Math.ceil(4 + 20 * (clientY - (window.innerHeight - edgeSize)) / edgeSize);
    }

    dragScrollVelocity = velocity;
    document.body.classList.toggle("drag-scroll-up", velocity < 0);
    document.body.classList.toggle("drag-scroll-down", velocity > 0);

    if (velocity !== 0 && dragScrollFrame === null) {
      const scrollStep = () => {
        if (dragScrollVelocity === 0) {
          dragScrollFrame = null;
          return;
        }
        window.scrollBy(0, dragScrollVelocity);
        dragScrollFrame = requestAnimationFrame(scrollStep);
      };
      dragScrollFrame = requestAnimationFrame(scrollStep);
    }
  }

  function stopDragAutoScroll() {
    dragScrollVelocity = 0;
    if (dragScrollFrame !== null) cancelAnimationFrame(dragScrollFrame);
    dragScrollFrame = null;
    document.body.classList.remove("drag-scroll-up", "drag-scroll-down");
  }

  function dragStart(event, source, cardId) {
    if (!view?.yourTurn || actionPending) return event.preventDefault();
    selected = { source, cardId };
    event.dataTransfer.effectAllowed = "move";
    event.dataTransfer.setData("text/plain", cardId);
    requestAnimationFrame(() => highlightDropTargets(cardId, source, true));
  }

  function dragMove(event) {
    updateDragAutoScroll(event.clientY);
  }

  function dragEnd() {
    stopDragAutoScroll();
    if (selected) highlightDropTargets(selected.cardId, selected.source, false);
  }

  function allowDrop(event, dropKey) {
    updateDragAutoScroll(event.clientY);
    if (!selected || !canDrop(selected.cardId, selected.source, dropKey)) return;
    event.preventDefault();
    event.dataTransfer.dropEffect = "move";
  }

  function performDrop(dropKey) {
    if (!selected || !canDrop(selected.cardId, selected.source, dropKey)) return;
    stopDragAutoScroll();
    highlightDropTargets(selected.cardId, selected.source, false);
    if (dropKey === "burn") return burnSelected();
    if (dropKey === "hand") return takeGroundWildcard();
    const move = moveForDrop(selected.cardId, dropKey);
    if (!move) return;
    sendAction({
      actionType: move.actionType,
      source: move.source,
      cardId: move.cardId,
      sequenceId: move.sequenceId,
      slotIndex: move.slotIndex,
      suit: move.suit,
    });
  }

  function dropCard(event, dropKey) {
    if (!selected || !canDrop(selected.cardId, selected.source, dropKey)) return;
    event.preventDefault();
    event.stopPropagation();
    performDrop(dropKey);
  }

  function tapDrop(event, dropKey) {
    if (!selected || !canDrop(selected.cardId, selected.source, dropKey)) return;
    event.stopPropagation();
    performDrop(dropKey);
  }

  function pointerDown(event, source, cardId) {
    if (event.pointerType === "mouse" || !view?.yourTurn || actionPending) return;
    pointerDrag = { pointerId: event.pointerId, source, cardId, startX: event.clientX, startY: event.clientY, active: false, ghost: null };
    event.currentTarget.setPointerCapture?.(event.pointerId);
  }

  function pointerMove(event) {
    if (!pointerDrag || pointerDrag.pointerId !== event.pointerId) return;
    const distance = Math.hypot(event.clientX - pointerDrag.startX, event.clientY - pointerDrag.startY);
    if (!pointerDrag.active && distance < 9) return;
    event.preventDefault();
    updateDragAutoScroll(event.clientY);
    if (!pointerDrag.active) {
      pointerDrag.active = true;
      selected = { source: pointerDrag.source, cardId: pointerDrag.cardId };
      pointerDrag.ghost = event.currentTarget.cloneNode(true);
      pointerDrag.ghost.removeAttribute("style");
      pointerDrag.ghost.className += " drag-ghost";
      pointerDrag.ghost.removeAttribute("draggable");
      document.body.appendChild(pointerDrag.ghost);
      highlightDropTargets(pointerDrag.cardId, pointerDrag.source, true);
    }
    pointerDrag.ghost.style.left = `${event.clientX}px`;
    pointerDrag.ghost.style.top = `${event.clientY}px`;
  }

  function pointerUp(event) {
    if (!pointerDrag || pointerDrag.pointerId !== event.pointerId) return;
    const drag = pointerDrag;
    pointerDrag = null;
    stopDragAutoScroll();
    if (!drag.active) return;
    event.preventDefault();
    suppressCardClickUntil = Date.now() + 500;
    drag.ghost?.remove();
    highlightDropTargets(drag.cardId, drag.source, false);
    let target = document.elementFromPoint(event.clientX, event.clientY);
    while (target && (!target.dataset?.dropKey || !canDrop(drag.cardId, drag.source, target.dataset.dropKey))) {
      target = target.parentElement;
    }
    if (target?.dataset?.dropKey) performDrop(target.dataset.dropKey);
    else render();
  }

  function burnSelected() {
    if (!selected || selected.source !== "HAND") return;
    sendAction({ actionType: "BURN_CARD", source: "HAND", cardId: selected.cardId });
  }

  function takeGroundWildcard() {
    if (!selected || selected.source !== "GROUND" || !view?.exposedGround?.wildcard) return;
    sendAction({ actionType: "TAKE_GROUND_WILDCARD", source: "GROUND", cardId: selected.cardId });
  }

  function refillAndEndTurn() {
    sendAction({ actionType: "REFILL_END_TURN" });
  }

  function leaveLocal(confirmFirst = true) {
    if (confirmFirst && !confirm("Leave this room on this device?")) return;
    clearTimeout(reconnectTimer);
    if (ws) {
      try { ws.close(); } catch (_) {}
      ws = null;
    }
    connected = false;
    selected = null;
    view = null;
    saveSession(null);
    render();
  }

  function copyRoomCode() {
    if (!view) return;
    navigator.clipboard?.writeText(view.roomCode);
    showToast(`Copied room code ${view.roomCode}`);
  }

  function copyInviteLink() {
    if (!view) return;
    const url = `${location.origin}/?room=${encodeURIComponent(view.roomCode)}`;
    navigator.clipboard?.writeText(url);
    showToast("Invite link copied.");
  }

  function rankDisplay(rank) {
    const map = { ACE:"A", TWO:"2", THREE:"3", FOUR:"4", FIVE:"5", SIX:"6", SEVEN:"7", EIGHT:"8", NINE:"9", TEN:"10", JACK:"J", QUEEN:"Q", KING:"K", JOKER:"JOKER" };
    return map[rank] || rank || "";
  }

  function suitSymbol(suit) {
    return { HEARTS:"♥", DIAMONDS:"♦", CLUBS:"♣", SPADES:"♠" }[suit] || "";
  }

  function suitName(suit) {
    return { HEARTS:"Hearts", DIAMONDS:"Diamonds", CLUBS:"Clubs", SPADES:"Spades" }[suit] || suit || "";
  }

  function isRed(suit) { return suit === "HEARTS" || suit === "DIAMONDS"; }

  function ordinal(number) {
    const mod100 = number % 100;
    if (mod100 >= 11 && mod100 <= 13) return `${number}th`;
    return `${number}${number%10===1?"st":number%10===2?"nd":number%10===3?"rd":"th"}`;
  }

  function toggleLane(sequenceId) {
    if (expandedLanes.has(sequenceId)) expandedLanes.delete(sequenceId);
    else expandedLanes.add(sequenceId);
    render();
  }

  function cardHtml(card, options = {}) {
    const { mini=false, back=false, removed=false, clickable=false, selectedCard=false, playable=false, source=null, representedRank=null, sequenceSuit=null } = options;
    if (removed) return `<div class="card ${mini?"mini ":""}removed" aria-hidden="true"></div>`;
    if (back) return `<div class="card ${mini?"mini ":""}back" aria-label="Hidden card"><span class="back-mark">S</span></div>`;
    if (!card) return "";

    const classes = ["card", mini?"mini":"", isRed(card.suit)?"red":"", card.wildcard?"wild":"", clickable?"button-card":"", selectedCard?"selected":"", playable?"playable":""].filter(Boolean).join(" ");
    const click = clickable ? `role="button" tabindex="0" draggable="true" onclick="event.stopPropagation();ShiddaOnline.selectCard('${source}','${card.id}')" onkeydown="if(event.key==='Enter'||event.key===' '){event.preventDefault();ShiddaOnline.selectCard('${source}','${card.id}')}" ondragstart="ShiddaOnline.dragStart(event,'${source}','${card.id}')" ondrag="ShiddaOnline.dragMove(event)" ondragend="ShiddaOnline.dragEnd()" onpointerdown="ShiddaOnline.pointerDown(event,'${source}','${card.id}')" onpointermove="ShiddaOnline.pointerMove(event)" onpointerup="ShiddaOnline.pointerUp(event)" onpointercancel="ShiddaOnline.pointerUp(event)"` : "";
    const stateLabel = playable ? `<span class="card-state">Legal move</span>` : "";
    const represented = representedRank
      ? `<div class="rep"><span>ACTS AS</span><strong>${rankDisplay(representedRank)}${suitSymbol(sequenceSuit)}</strong></div>`
      : "";

    if (card.rank === "JOKER") {
      return `<div class="${classes}" ${click} aria-label="Joker${representedRank?` acting as ${rankDisplay(representedRank)} ${suitName(sequenceSuit)}`:""}">
        <div class="wild-name">JOKER</div><div class="joker-symbol">★</div>${represented}${stateLabel}</div>`;
    }

    if (card.rank === "KING") {
      const symbol = suitSymbol(card.suit);
      return `<div class="${classes}" ${click}>
        <div class="corner">K<br>${symbol}</div><div class="wild-name">KING</div><div class="suit-large">♔</div>
        ${represented}${stateLabel}<div class="corner bottom">K<br>${symbol}</div></div>`;
    }

    const rank = rankDisplay(card.rank);
    const symbol = suitSymbol(card.suit);
    return `<div class="${classes}" ${click}>
      <div class="corner">${rank}<br>${symbol}</div><div class="suit-large">${symbol}</div>
      ${stateLabel}<div class="corner bottom">${rank}<br>${symbol}</div></div>`;
  }

  function renderGround(player, interactive = false) {
    const total = 5;
    const remaining = player.groundRemaining;
    if (remaining <= 0) return `<span class="cleared-mark">✓ Table cleared</span>`;
    const cleared = total - remaining;
    const pieces = [];
    for (let i = 0; i < total; i++) {
      if (i < cleared) pieces.push(cardHtml(null, {mini:true, removed:true}));
      else if (i === cleared) {
        const c = player.exposedGround;
        const isMine = player.id === view.viewerPlayerId;
        const selectedCard = selected?.source === "GROUND" && selected?.cardId === c?.id;
        const moves = c ? legalMoves(c.id) : [];
        pieces.push(cardHtml(c, { mini:true, clickable: interactive && isMine, source:"GROUND", selectedCard, playable:moves.length>0 && view.yourTurn }));
      } else pieces.push(cardHtml(null, {mini:true, back:true}));
    }
    return pieces.join("");
  }

  function laneSlotHtml(sequence, slot, index) {
    const key = `replace:${sequence.id}:${index}`;
    return `<div class="slot-drop${dropTargetState(key)}" data-drop-key="${key}" onclick="ShiddaOnline.tapDrop(event,'${key}')" ondragover="ShiddaOnline.allowDrop(event,'${key}')" ondrop="ShiddaOnline.dropCard(event,'${key}')">${cardHtml(slot.card, {
      representedRank: slot.card.wildcard ? slot.representedRank : null,
      sequenceSuit: sequence.suit,
    })}</div>`;
  }

  function laneCardsHtml(sequence) {
    const expanded = expandedLanes.has(sequence.id);
    if (expanded) {
      return sequence.cards.map((slot, index) => `${index ? `<span class="lane-arrow">↓</span>` : ""}${laneSlotHtml(sequence, slot, index)}`).join("");
    }

    const lastIndex = sequence.cards.length - 1;
    const visibleIndices = sequence.cards
      .map((slot, index) => slot.card.wildcard || index === lastIndex ? index : null)
      .filter(index => index !== null);
    const hiddenCount = sequence.cards.length - visibleIndices.length;
    return `${hiddenCount > 0 ? `<div class="collapsed-cards"><span>${hiddenCount}</span><strong>normal card${hiddenCount===1?"":"s"} collapsed</strong><small>Expand to inspect</small></div>` : ""}${visibleIndices.map((index, visibleIndex) => `${visibleIndex || hiddenCount ? `<span class="lane-arrow">↓</span>` : ""}${sequence.cards[index].card.wildcard ? `<span class="wildcard-marker">WILDCARD AS ${rankDisplay(sequence.cards[index].representedRank)}</span>` : `<span class="top-card-marker">TOP CARD</span>`}${laneSlotHtml(sequence, sequence.cards[index], index)}`).join("")}`;
  }

  function renderHome() {
    const roomPrefill = new URLSearchParams(location.search).get("room")?.toUpperCase() || "";
    app.innerHTML = `
      <div class="app-shell">
        <div class="setup-wrap">
          <div class="hero">
            <div class="brand" style="justify-content:center;margin-bottom:18px"><div class="brand-mark">♠</div></div>
            <h2>Shidda Race Online</h2>
            <p>Create a private room, share the code, and play from separate phones or computers. The server controls every turn and rejects simultaneous or out-of-turn moves.</p>
          </div>

          <div class="home-columns">
            <form class="panel home-card" onsubmit="ShiddaOnline.createRoom(event)">
              <h3>Create game</h3>
              <div class="field"><label>Your name</label><input name="playerName" required maxlength="22" placeholder="Mohammad" /></div>
              <div class="setup-grid" style="margin-top:14px">
                <div class="field"><label>Players</label><select name="maxPlayers"><option value="1">1 — Solo test</option><option>2</option><option>3</option><option selected>4</option><option>5</option><option>6</option></select></div>
                <div class="field"><label>Jokers</label><select name="jokerCount"><option>0</option><option>2</option><option selected>4</option><option>6</option><option>8</option></select></div>
              </div>
              <div class="setup-actions"><button class="btn primary" type="submit">Create room</button></div>
            </form>

            <form class="panel home-card" onsubmit="ShiddaOnline.joinRoom(event)">
              <h3>Join game</h3>
              <div class="field"><label>Room code</label><input name="roomCode" required maxlength="6" value="${escapeHtml(roomPrefill)}" placeholder="ABC123" style="text-transform:uppercase" /></div>
              <div class="field" style="margin-top:14px"><label>Your name</label><input name="playerName" required maxlength="22" placeholder="Ahmad" /></div>
              <div class="setup-actions"><button class="btn primary" type="submit">Join room</button></div>
            </form>
          </div>

          <div class="lock-banner" style="margin-top:16px"><span class="lock-icon">🔒</span><span><strong>Strict turns:</strong> only the server's current player may mutate the board. Each move also carries the latest state version, so stale clicks and racing requests are rejected.</span></div>
        </div>
      </div>
      ${toastHtml()}`;
  }

  function renderLobby() {
    const me = view.players.find(p => p.id === view.viewerPlayerId);
    app.innerHTML = `
      <div class="app-shell">
        <div class="topbar">
          <div class="brand"><div class="brand-mark">♠</div><div><h1>Shidda Race</h1><small><span class="connection-dot ${connected?"online":""}"></span>${connected?"Live connection":"Reconnecting…"}</small></div></div>
          <div class="toolbar"><button class="btn danger" onclick="ShiddaOnline.leaveLocal()">Leave room</button></div>
        </div>

        <div class="setup-wrap" style="margin-top:2vh">
          <div class="panel">
            <div class="hero" style="margin-bottom:12px"><p>Room code</p><div class="room-code">${view.roomCode}</div></div>
            <div class="share-row"><button class="btn" onclick="ShiddaOnline.copyRoomCode()">Copy code</button><button class="btn" onclick="ShiddaOnline.copyInviteLink()">Copy invite link</button></div>

            <div class="lobby-list">
              ${view.players.map(p => `<div class="lobby-player"><strong>${escapeHtml(p.name)}</strong><span class="badge ${p.host?"gold":""}">${p.host?"Host":"Joined"}</span></div>`).join("")}
              ${Array.from({length: Math.max(0, view.maxPlayers-view.players.length)}, () => `<div class="lobby-player" style="opacity:.55"><span>Waiting for player…</span><span class="badge">Open seat</span></div>`).join("")}
            </div>

            <div class="lock-banner"><span class="lock-icon">${view.maxPlayers===1?"🧪":"🔒"}</span><span>${view.maxPlayers===1?"Solo test mode: play every turn yourself to check card movement, lanes, burning, ground cards, and the finishing rule.":"Once the match starts, all card actions are serialized by the room's server lock. Only one accepted state transition can happen at a time."}</span></div>

            <div class="setup-actions">
              ${me?.host ? `<button class="btn primary" ${view.canStart && !actionPending?"":"disabled"} onclick="ShiddaOnline.startGame()">${actionPending?"Starting…":view.maxPlayers===1?"Start solo test":"Start game"}</button>` : `<span class="notice">Waiting for the host to start.</span>`}
            </div>
          </div>
        </div>
      </div>
      ${toastHtml()}`;
  }

  function renderGame() {
    const me = view.players.find(p => p.id === view.viewerPlayerId);
    const current = view.players.find(p => p.id === view.currentPlayerId);
    const winner = view.players.find(p => p.id === view.winnerPlayerId);
    const lastBurner = view.players.find(p => p.id === view.lastBurnedByPlayerId);
    const rankedPlayers = view.players.filter(p => p.finishPosition).sort((a,b) => a.finishPosition-b.finishPosition);
    const gameFinished = view.status === "FINISHED";
    const selectedCard = selected?.source === "HAND" ? view.hand.find(c => c.id === selected.cardId) : (selected?.source === "GROUND" ? view.exposedGround : null);
    const moves = selectedCard ? legalMoves(selectedCard.id) : [];

    const playersHtml = view.players.filter(p => p.id !== view.viewerPlayerId).map(p => `
      <div class="player-mini ${p.id===view.currentPlayerId?"active":""} ${p.finishPosition?"ranked":""}">
        <div class="player-mini-head"><span class="name">${escapeHtml(p.name)}</span>${p.finishPosition?`<span class="rank-pill">🏅 ${ordinal(p.finishPosition)}</span>`:p.id===view.currentPlayerId?`<span class="turn-pill">Playing</span>`:""}</div>
        <div class="player-counts">${p.finishPosition?`<span>Finished the race</span>`:`<span>Table <strong>${p.groundRemaining}</strong></span><span>Hand <strong>${p.handCount} cards</strong></span>`}</div>
        <div class="ground-track">${renderGround(p, false)}</div>
      </div>`).join("");

    const lanesHtml = view.sequences.length ? view.sequences.map(seq => {
      const expanded = expandedLanes.has(seq.id);
      const appendMove = selectedCard ? moveForDrop(selectedCard.id, `append:${seq.id}`) : null;
      const closesWithWildcard = Boolean(selectedCard?.wildcard && appendMove?.representedRank === "QUEEN");
      return `
      <div class="lane ${expanded?"expanded":"collapsed"} ${closesWithWildcard?"close-ready":""} drop-target${dropTargetState(`append:${seq.id}`)}" data-drop-key="append:${seq.id}" onclick="ShiddaOnline.tapDrop(event,'append:${seq.id}')" ondragover="ShiddaOnline.allowDrop(event,'append:${seq.id}')" ondrop="ShiddaOnline.dropCard(event,'append:${seq.id}')">
        <div class="lane-head"><div><div class="lane-title">Lane ${seq.number}</div><div class="lane-suit ${isRed(seq.suit)?"red-text":""}">${suitName(seq.suit)} ${suitSymbol(seq.suit)}</div></div><button class="lane-toggle" aria-expanded="${expanded}" onclick="event.stopPropagation();ShiddaOnline.toggleLane('${seq.id}')">${expanded?"Collapse":"Expand"}</button></div>
        <div class="lane-cards">${laneCardsHtml(seq)}</div>
        <div class="lane-next">${closesWithWildcard?"Drop to close as Queen":seq.nextRank?`Next: ${rankDisplay(seq.nextRank)}${suitSymbol(seq.suit)}`:"Lane complete"}</div>
      </div>`;
    }).join("") : `<div class="empty-board"><div><div class="empty-icon">A</div><strong>No lanes yet</strong>Start with an Ace, or use a King/Joker as any suited Ace.</div></div>`;

    const newLaneTargets = ["HEARTS","DIAMONDS","CLUBS","SPADES"].map(suit => {
      const key = `start:${suit}`;
      return `<button class="new-lane-drop drop-target ${isRed(suit)?"red-text":""}${dropTargetState(key)}" data-drop-key="${key}" onclick="ShiddaOnline.tapDrop(event,'${key}')" ondragover="ShiddaOnline.allowDrop(event,'${key}')" ondrop="ShiddaOnline.dropCard(event,'${key}')"><span>${suitSymbol(suit)}</span><strong>New ${suitName(suit)} lane</strong></button>`;
    }).join("");

    const handHtml = view.hand.length ? view.hand.map(c => cardHtml(c, {
      selectedCard: selected?.source === "HAND" && selected.cardId === c.id,
      playable: view.yourTurn && legalMoves(c.id).length > 0,
      clickable: view.yourTurn,
      source: "HAND",
    })).join("") : `<div class="empty-hand"><strong>Hand cleared</strong><span>${view.groundCleared?"Winning state is being confirmed by the server.":"Refill and end your turn."}</span></div>`;
    const dockCardsHtml = `${view.hand.map(c => cardHtml(c, {
      selectedCard: selected?.source === "HAND" && selected.cardId === c.id,
      playable: legalMoves(c.id).length > 0,
      clickable: view.yourTurn,
      source: "HAND",
    })).join("")}${view.exposedGround ? `<div class="dock-ground-card">${cardHtml(view.exposedGround, {
      selectedCard: selected?.source === "GROUND" && selected.cardId === view.exposedGround.id,
      playable: legalMoves(view.exposedGround.id).length > 0,
      clickable: view.yourTurn,
      source: "GROUND",
    })}<span>Table card</span></div>` : ""}`;
    const showDragDock = view.yourTurn && Boolean(view.hand.length || view.exposedGround);
    const selectedGroundWildcard = selected?.source === "GROUND" && view.exposedGround?.id === selected.cardId && view.exposedGround.wildcard;

    const hiddenGround = Math.max(0, (me?.groundRemaining || 0) - 1);
    const ownGroundHtml = view.groundCleared
      ? `<div class="ground-cleared-large"><span>✓</span><strong>All table cards cleared</strong><small>Finish your complete hand in this turn to win.</small></div>`
      : `<div class="own-ground-cards"><div class="current-ground-card">${cardHtml(view.exposedGround, {
          clickable: view.yourTurn, source: "GROUND",
          selectedCard: selected?.source === "GROUND" && selected.cardId === view.exposedGround?.id,
          playable: view.yourTurn && legalMoves(view.exposedGround?.id).length > 0,
        })}<span>Current card</span></div>${hiddenGround?`<div class="hidden-ground-stack">${Array.from({length:hiddenGround},(_,i)=>`<div style="--stack:${i}">${cardHtml(null,{back:true})}</div>`).join("")}<span>${hiddenGround} hidden</span></div>`:""}</div>`;

    const rankingsHtml = rankedPlayers.length ? `<div class="rankings-strip"><span>RACE RANKS</span>${rankedPlayers.map(p => `<div class="ranking-chip place-${p.finishPosition}"><strong>${ordinal(p.finishPosition)}</strong>${escapeHtml(p.name)}</div>`).join("")}<div class="racing-chip">${view.players.length-rankedPlayers.length} still racing</div></div>` : "";

    app.innerHTML = `
      <div class="app-shell">
        <div class="topbar">
          <div class="brand"><div class="brand-mark">♠</div><div><h1>Shidda Race</h1><small><span class="connection-dot ${connected?"online":""}"></span>${connected?"Live · Room "+view.roomCode:"Reconnecting…"}</small></div></div>
          <div class="toolbar"><button class="btn" onclick="ShiddaOnline.copyInviteLink()">Invite</button><button class="btn danger" onclick="ShiddaOnline.leaveLocal()">Leave</button></div>
        </div>

        <div class="turn-banner ${view.yourTurn?"your-turn":"waiting"}" role="status"><div class="turn-symbol">${gameFinished?"🏁":view.yourTurn?"♠":"◷"}</div><div><span>${gameFinished?"RACE COMPLETE":view.yourTurn?"YOUR TURN":`${escapeHtml(current?.name || "Player")}'S TURN`}</span><strong>${gameFinished?"Every player now has a final rank":view.yourTurn?"Drag a card straight to a highlighted lane":"Please wait — your cards are locked"}</strong></div></div>

        <main class="game-table ${showDragDock?"has-dock":""}">
          ${rankingsHtml}
          <section class="opponents-section">
            <div class="section-heading"><div><span>PLAYERS</span><h2>Around the table</h2></div><span class="version-chip">State ${view.version}</span></div>
            <div class="players-row">${playersHtml || `<div class="notice">Waiting for opponents…</div>`}</div>
          </section>

          <section class="board">
            ${winner?`<div class="first-place-banner"><span class="celebration-icon">🏆</span><div><strong>${escapeHtml(winner.name)} won first place!</strong><small>The race continues until everyone is ranked.</small></div><span class="confetti">✦ ✧ ✦</span></div>`:""}
            <div class="board-head"><div><span class="eyebrow">SHARED BOARD</span><h2>Sequence lanes</h2><p>Cards build downward from Ace to Queen.</p></div><span class="badge gold">${view.sequences.length} active lane${view.sequences.length===1?"":"s"}</span></div>
            <div class="lanes">${lanesHtml}</div>
            <div class="new-lane-row"><span>DROP AN ACE OR WILDCARD TO START</span><div>${newLaneTargets}</div></div>
            <div class="pile-row">
              <div class="pile-zone"><div class="pile-copy"><span>DRAW PILE</span><strong>${view.drawPileCount} cards</strong><small>Upcoming cards stay hidden</small></div>${cardHtml(null,{back:true})}</div>
              <div class="pile-zone burn-zone drop-target${dropTargetState("burn")}" data-drop-key="burn" onclick="ShiddaOnline.tapDrop(event,'burn')" ondragover="ShiddaOnline.allowDrop(event,'burn')" ondrop="ShiddaOnline.dropCard(event,'burn')"><div class="pile-copy"><span>BURN & END TURN</span><strong>${view.burnPileCount} card${view.burnPileCount===1?"":"s"} in pile</strong><small>${lastBurner?`Last burned by ${escapeHtml(lastBurner.name)}`:"Drop a hand card here"}</small></div>${view.lastBurnedCard?cardHtml(view.lastBurnedCard):`<div class="empty-burn"><span>♢</span><small>Empty</small></div>`}</div>
            </div>
          </section>

          <section class="personal-zone ${view.yourTurn?"active":""}">
            <div class="own-ground"><div class="section-heading compact"><div><span>YOUR TABLE CARDS</span><h2>${view.groundCleared?"Finishing stage":"Current card"}</h2></div><span class="count-chip">${me?.groundRemaining || 0} remaining</span></div>${ownGroundHtml}</div>
            <div class="hand-zone drop-target take-wildcard-target${dropTargetState("hand")}" data-drop-key="hand" onclick="ShiddaOnline.tapDrop(event,'hand')" ondragover="ShiddaOnline.allowDrop(event,'hand')" ondrop="ShiddaOnline.dropCard(event,'hand')"><div class="section-heading compact"><div><span>PRIVATE</span><h2>Your hand</h2></div><span class="count-chip">${view.hand.length} cards</span></div><p class="hand-help">${selectedGroundWildcard?"Drop this exposed King/Joker here to keep it in your hand.":view.yourTurn?"Outlined cards have a legal board move. Select any hand card to play or burn it.":`Only you can see these cards. Waiting for ${escapeHtml(current?.name || "the current player")}.`}</p><div class="hand ${view.yourTurn?"":"locked"}">${handHtml}</div></div>
            <aside class="drop-guide"><div class="drop-guide-icon">↕</div><div><span class="eyebrow">DRAG & DROP</span><h2>${selectedCard?`${escapeHtml(selectedCard.label)} selected`:view.yourTurn?"Move a card directly":"Waiting for your turn"}</h2><p>${!view.yourTurn?`Cards unlock when ${escapeHtml(current?.name || "the current player")} finishes.`:selectedGroundWildcard?"This exposed King/Joker can be played now or moved into your hand for later.":selectedCard?(moves.length?"Gold targets on the board can take this card.":selected?.source==="HAND"?"No board target is available. Drop it on the burn pile to end your turn.":"This table card has no legal destination yet."):"Drag from the card dock to a glowing board target. You can also tap a card, then tap its target."}</p></div><div class="turn-actions">${selectedGroundWildcard?`<button class="btn primary wide" ${actionPending?"disabled":""} onclick="ShiddaOnline.takeGroundWildcard()">Take into hand</button>`:""}<button class="btn danger wide" ${view.yourTurn && selected?.source==="HAND" && !actionPending?"":"disabled"} onclick="ShiddaOnline.burnSelected()">Burn selected</button>${view.yourTurn&&view.hand.length===0&&!view.groundCleared?`<button class="btn wide" ${actionPending?"disabled":""} onclick="ShiddaOnline.refillAndEndTurn()">Refill & end turn</button>`:""}</div></aside>
          </section>
          ${showDragDock ? `<section class="drag-hand-dock drop-target take-wildcard-target${dropTargetState("hand")}" data-drop-key="hand" onclick="ShiddaOnline.tapDrop(event,'hand')" ondragover="ShiddaOnline.allowDrop(event,'hand')" ondrop="ShiddaOnline.dropCard(event,'hand')"><div><strong>${selectedGroundWildcard?"Drop here to keep it":"Playable cards"}</strong><small>${selectedGroundWildcard?"Move this table King/Joker into your hand":"Drag to a glowing target, or tap a card then its target"}</small></div><div class="dock-cards">${dockCardsHtml}</div></section>`:""}
        </main>
      </div>

      ${gameFinished?`<div class="overlay"><div class="pass-card winner"><div class="trophy">🏁</div><span class="eyebrow">FINAL RANKINGS</span><h2>Race complete</h2><div class="final-standings">${rankedPlayers.map(p=>`<div class="final-place place-${p.finishPosition}"><strong>${ordinal(p.finishPosition)}</strong><span>${escapeHtml(p.name)}</span>${p.finishPosition===1?"🏆":""}</div>`).join("")}</div><div class="winner-actions">${me?.host?`<button class="btn primary" ${actionPending?"disabled":""} onclick="ShiddaOnline.startGame()">Play Again</button>`:""}<button class="btn" onclick="ShiddaOnline.leaveLocal(false)">Leave room</button></div>${!me?.host?`<p class="winner-wait">The host can start a rematch for everyone.</p>`:""}</div></div>`:""}
      ${toastHtml()}`;
  }

  function toastHtml() {
    return toast ? `<div class="toast ${toast.isError?"error":""}">${escapeHtml(toast.message)}</div>` : "";
  }

  function renderLoading() {
    app.innerHTML = `<div class="overlay"><div class="pass-card"><div class="brand-mark" style="margin:0 auto 15px">♠</div><h2>Connecting to room…</h2><p>Loading your private game state.</p></div></div>`;
  }

  function render() {
    if (!session) return renderHome();
    if (!view) return renderLoading();
    if (view.status === "WAITING") return renderLobby();
    return renderGame();
  }

  window.ShiddaOnline = {
    createRoom,
    joinRoom,
    startGame,
    selectCard,
    toggleLane,
    dragStart,
    dragMove,
    dragEnd,
    allowDrop,
    dropCard,
    tapDrop,
    pointerDown,
    pointerMove,
    pointerUp,
    burnSelected,
    takeGroundWildcard,
    refillAndEndTurn,
    leaveLocal,
    copyRoomCode,
    copyInviteLink,
  };

  document.addEventListener("dragover", event => {
    if (document.body.classList.contains("dragging-card")) updateDragAutoScroll(event.clientY);
  });
  document.addEventListener("drop", stopDragAutoScroll);

  if (session) {
    render();
    fetchState().then(connectWebSocket);
  } else {
    render();
  }
})();
