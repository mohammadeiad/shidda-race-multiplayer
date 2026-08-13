(() => {
  "use strict";

  const reducedMotionQuery = window.matchMedia("(prefers-reduced-motion: reduce)");
  const timing = Object.freeze({
    fast: 170,
    normal: 260,
    card: 360,
    dealStagger: 65,
    sequence: 620,
  });
  const easing = Object.freeze({
    standard: "cubic-bezier(.2,.8,.2,1)",
    spring: "cubic-bezier(.18,.9,.32,1.18)",
    exit: "cubic-bezier(.4,0,1,1)",
  });

  const reducedMotion = () => reducedMotionQuery.matches;
  const animate = (element, keyframes, options) => {
    if (!element || !element.animate || reducedMotion()) return null;
    return element.animate(keyframes, { fill: "none", ...options });
  };

  function keyedElements(root) {
    return [...root.querySelectorAll("[data-anim-key]")];
  }

  function captureLayout(root) {
    const positions = new Map();
    keyedElements(root).forEach(element => {
      if (!positions.has(element.dataset.animKey)) {
        positions.set(element.dataset.animKey, element.getBoundingClientRect());
      }
    });
    return positions;
  }

  function cardElement(root, cardId, preferredZone) {
    const cards = [...root.querySelectorAll(".card[data-card-id]")];
    return cards.find(card => card.dataset.cardId === cardId && (!preferredZone || card.dataset.zone === preferredZone))
      || cards.find(card => card.dataset.cardId === cardId)
      || null;
  }

  function cloneSnapshot(element) {
    if (!element) return null;
    const rect = element.getBoundingClientRect();
    const clone = element.cloneNode(true);
    clone.removeAttribute("id");
    clone.removeAttribute("role");
    clone.removeAttribute("tabindex");
    clone.removeAttribute("draggable");
    clone.classList.remove("selected", "playable", "button-card", "invalid-shake");
    return { clone, rect };
  }

  function prepareAction(root, payload, selected) {
    if (!selected?.cardId) return null;
    const sourceZone = selected.source === "GROUND" ? "ground" : "hand";
    const source = cardElement(root, selected.cardId, sourceZone);
    return {
      payload: { ...payload },
      cardId: selected.cardId,
      source: selected.source,
      snapshot: cloneSnapshot(source),
    };
  }

  function prepareState(root, previous, next, meta = {}) {
    const plan = {
      layout: captureLayout(root),
      previousStatus: previous?.status || null,
      nextStatus: next?.status || null,
      screenChanged: (previous?.status || null) !== (next?.status || null),
      started: (previous?.status === "WAITING" || previous?.status === "FINISHED") && next?.status === "STARTED",
      turnChanged: Boolean(previous && next && previous.currentPlayerId !== next.currentPlayerId),
      yourTurnBegan: Boolean(previous && next && !previous.yourTurn && next.yourTurn),
      winnerAppeared: Boolean(next?.winnerPlayerId && previous?.winnerPlayerId !== next.winnerPlayerId),
      finished: Boolean(previous && previous.status !== "FINISHED" && next?.status === "FINISHED"),
      action: meta.action || null,
      addedHandIds: [],
      addedSequenceCardIds: [],
      changedPlayerIds: [],
      joinedPlayerIds: [],
      completedSequences: [],
      oldCardOrigins: new Map(),
      screenSnapshot: null,
    };

    if (plan.screenChanged) plan.screenSnapshot = cloneSnapshot(root.querySelector(".app-shell"));

    if (!previous || !next || previous.version === next.version) return plan;

    const oldHand = new Set((previous.hand || []).map(card => card.id));
    plan.addedHandIds = (next.hand || []).map(card => card.id).filter(id => !oldHand.has(id));

    const oldSequenceCards = new Set();
    (previous.sequences || []).forEach(sequence => {
      (sequence.cards || []).forEach(slot => {
        const id = slot.card?.id;
        if (!id) return;
        oldSequenceCards.add(id);
        const element = cardElement(root, id, "sequence");
        if (element) plan.oldCardOrigins.set(id, element.getBoundingClientRect());
      });
    });
    (next.sequences || []).forEach(sequence => {
      (sequence.cards || []).forEach(slot => {
        const id = slot.card?.id;
        if (id && !oldSequenceCards.has(id)) plan.addedSequenceCardIds.push(id);
      });
    });

    const nextSequenceIds = new Set((next.sequences || []).map(sequence => sequence.id));
    (previous.sequences || []).filter(sequence => !nextSequenceIds.has(sequence.id)).forEach(sequence => {
      const lane = root.querySelector(`[data-sequence-id="${sequence.id}"]`);
      const snapshot = cloneSnapshot(lane);
      if (snapshot) plan.completedSequences.push(snapshot);
    });

    const oldPlayers = new Map((previous.players || []).map(player => [player.id, player]));
    plan.joinedPlayerIds = (next.players || []).map(player => player.id).filter(id => !oldPlayers.has(id));
    plan.changedPlayerIds = (next.players || []).filter(player => {
      const old = oldPlayers.get(player.id);
      return old && (old.handCount !== player.handCount || old.groundRemaining !== player.groundRemaining || old.finishPosition !== player.finishPosition);
    }).map(player => player.id);
    if (previous.lastBurnedCard?.id !== next.lastBurnedCard?.id && next.lastBurnedByPlayerId) {
      plan.changedPlayerIds.push(next.lastBurnedByPlayerId);
    }

    return plan;
  }

  function flipLayout(root, previousPositions) {
    if (!previousPositions || reducedMotion()) return;
    keyedElements(root).forEach(element => {
      const before = previousPositions.get(element.dataset.animKey);
      if (!before) return;
      const after = element.getBoundingClientRect();
      const x = before.left - after.left;
      const y = before.top - after.top;
      if (Math.abs(x) < 1 && Math.abs(y) < 1) return;
      animate(element, [
        { transform: `translate3d(${x}px, ${y}px, 0)` },
        { transform: "translate3d(0, 0, 0)" },
      ], { duration: timing.normal, easing: easing.standard });
    });
  }

  function animateCardFrom(card, origin, delay = 0, isDeal = false) {
    if (!card || reducedMotion()) return;
    const target = card.getBoundingClientRect();
    const fallback = document.querySelector(".draw-zone .card")?.getBoundingClientRect();
    const source = origin || fallback;
    const x = source ? source.left + source.width / 2 - target.left - target.width / 2 : 0;
    const y = source ? source.top + source.height / 2 - target.top - target.height / 2 : -90;
    animate(card, [
      { opacity: 0, transform: `translate3d(${x}px, ${y}px, 0) rotate(${isDeal ? -8 : -5}deg) scale(.76)` },
      { opacity: 1, offset: .72, transform: "translate3d(0, 0, 0) rotate(1deg) scale(1.035)" },
      { opacity: 1, transform: "translate3d(0, 0, 0) rotate(0) scale(1)" },
    ], { delay, duration: timing.card, easing: easing.spring });
  }

  function destinationForAction(root, action) {
    if (!action) return null;
    if (action.payload.actionType === "BURN_CARD") return root.querySelector(".burn-zone");
    if (action.payload.actionType === "TAKE_GROUND_WILDCARD") return cardElement(root, action.cardId, "hand");
    return cardElement(root, action.cardId, "sequence") || root.querySelector(".burn-zone");
  }

  function flyActionCard(root, action) {
    if (!action?.snapshot || reducedMotion()) return;
    const target = destinationForAction(root, action);
    if (!target) return;
    const destination = target.getBoundingClientRect();
    const { clone, rect } = action.snapshot;
    clone.classList.add("card-flight");
    if (action.payload.actionType === "BURN_CARD") clone.classList.add("burn-flight");
    if (clone.classList.contains("wild")) clone.classList.add("special-flight");
    Object.assign(clone.style, {
      position: "fixed",
      zIndex: "1200",
      left: `${rect.left}px`,
      top: `${rect.top}px`,
      width: `${rect.width}px`,
      height: `${rect.height}px`,
      margin: "0",
      pointerEvents: "none",
    });
    document.body.appendChild(clone);
    const x = destination.left + destination.width / 2 - rect.left - rect.width / 2;
    const y = destination.top + destination.height / 2 - rect.top - rect.height / 2;
    const burn = action.payload.actionType === "BURN_CARD";
    const animation = animate(clone, [
      { opacity: 1, transform: "translate3d(0,0,0) rotate(0) scale(1)" },
      { opacity: 1, offset: .72, transform: `translate3d(${x * .82}px, ${y * .82}px, 0) rotate(${burn ? 18 : -3}deg) scale(${burn ? .7 : 1.04})` },
      { opacity: burn ? 0 : .15, transform: `translate3d(${x}px, ${y}px, 0) rotate(${burn ? 28 : 0}deg) scale(${burn ? .42 : .94})` },
    ], { duration: burn ? 390 : 330, easing: burn ? easing.exit : easing.standard });
    if (animation) animation.onfinish = () => clone.remove();
    else clone.remove();

    animate(target, [
      { transform: "scale(.94)", filter: "brightness(1.35)" },
      { transform: "scale(1.025)", filter: "brightness(1.12)" },
      { transform: "scale(1)", filter: "brightness(1)" },
    ], { delay: 220, duration: 230, easing: easing.spring });
  }

  function completeSequence(root, snapshot, index) {
    if (reducedMotion()) return;
    const burn = root.querySelector(".burn-zone")?.getBoundingClientRect();
    if (!burn) return;
    const { clone, rect } = snapshot;
    clone.classList.add("sequence-flight");
    Object.assign(clone.style, {
      position: "fixed",
      zIndex: "1100",
      left: `${rect.left}px`,
      top: `${rect.top}px`,
      width: `${rect.width}px`,
      height: `${rect.height}px`,
      margin: "0",
      pointerEvents: "none",
    });
    document.body.appendChild(clone);
    const x = burn.left + burn.width / 2 - rect.left - rect.width / 2;
    const y = burn.top + burn.height / 2 - rect.top - rect.height / 2;
    const animation = animate(clone, [
      { opacity: 1, transform: "translate3d(0,0,0) scale(1)", boxShadow: "0 0 0 rgba(240,198,106,0)" },
      { opacity: 1, offset: .28, transform: "translate3d(0,0,0) scale(1.04)", boxShadow: "0 0 32px rgba(240,198,106,.85)" },
      { opacity: .75, offset: .62, transform: `translate3d(${x * .6}px, ${y * .6}px, 0) scale(.78)` },
      { opacity: 0, transform: `translate3d(${x}px, ${y}px, 0) scale(.3)` },
    ], { delay: index * 70, duration: timing.sequence, easing: easing.standard });
    if (animation) animation.onfinish = () => clone.remove();
    else clone.remove();
  }

  function pulseTurn(root, plan) {
    if (!plan.turnChanged) return;
    const banner = root.querySelector(".turn-banner");
    animate(banner, [
      { opacity: .72, transform: "translateY(-5px) scale(.985)" },
      { opacity: 1, transform: "translateY(0) scale(1.015)", offset: .65 },
      { opacity: 1, transform: "translateY(0) scale(1)" },
    ], { duration: 430, easing: easing.spring });
    if (plan.yourTurnBegan) banner?.classList.add("turn-arrived");
  }

  function animatePlayers(root, plan) {
    [...new Set([...plan.changedPlayerIds, ...plan.joinedPlayerIds])].forEach((id, index) => {
      const player = [...root.querySelectorAll("[data-player-id]")].find(element => element.dataset.playerId === id);
      if (!player) return;
      const joined = plan.joinedPlayerIds.includes(id);
      animate(player, joined ? [
        { opacity: 0, transform: "translate3d(22px,0,0) scale(.96)" },
        { opacity: 1, transform: "translate3d(0,0,0) scale(1)" },
      ] : [
        { transform: "scale(1)", filter: "brightness(1)" },
        { transform: "scale(1.025)", filter: "brightness(1.24)" },
        { transform: "scale(1)", filter: "brightness(1)" },
      ], { delay: index * 35, duration: joined ? 300 : 360, easing: easing.spring });
    });
  }

  function celebrateWinner(root) {
    const overlay = root.querySelector(".overlay.game-over");
    const modal = overlay?.querySelector(".winner");
    animate(overlay, [{ opacity: 0 }, { opacity: 1 }], { duration: 240, easing: easing.standard });
    animate(modal, [
      { opacity: 0, transform: "translateY(18px) scale(.82)" },
      { opacity: 1, offset: .72, transform: "translateY(-3px) scale(1.025)" },
      { opacity: 1, transform: "translateY(0) scale(1)" },
    ], { duration: 520, easing: easing.spring });
  }

  function afterRender(root, plan) {
    if (!plan) return;
    requestAnimationFrame(() => {
      flipLayout(root, plan.layout);

      if (plan.started) {
        const cards = [...root.querySelectorAll('.hand .card[data-zone="hand"]')];
        cards.forEach((card, index) => animateCardFrom(card, null, index * timing.dealStagger, true));
      } else {
        plan.addedHandIds.forEach((id, index) => {
          const card = cardElement(root, id, "hand");
          animateCardFrom(card, plan.oldCardOrigins.get(id), index * 45, false);
        });
      }

      const actionCardId = plan.action?.cardId;
      plan.addedSequenceCardIds.filter(id => id !== actionCardId).forEach((id, index) => {
        const card = cardElement(root, id, "sequence");
        animate(card, [
          { opacity: 0, transform: "translateY(18px) rotate(-4deg) scale(.78)" },
          { opacity: 1, transform: "translateY(0) rotate(0) scale(1)" },
        ], { delay: index * 35, duration: 300, easing: easing.spring });
      });

      flyActionCard(root, plan.action);
      plan.completedSequences.forEach((snapshot, index) => completeSequence(root, snapshot, index));
      animatePlayers(root, plan);
      pulseTurn(root, plan);

      if (plan.winnerAppeared && !plan.finished) {
        const banner = root.querySelector(".first-place-banner");
        animate(banner, [
          { opacity: 0, transform: "translateY(-10px) scale(.97)" },
          { opacity: 1, transform: "translateY(0) scale(1.015)", offset: .72 },
          { opacity: 1, transform: "translateY(0) scale(1)" },
        ], { duration: 480, easing: easing.spring });
      }

      if (plan.screenChanged) {
        const shell = root.querySelector(".app-shell");
        if (plan.screenSnapshot && !reducedMotion()) {
          const { clone, rect } = plan.screenSnapshot;
          clone.classList.add("screen-exit-clone");
          Object.assign(clone.style, {
            position: "fixed",
            zIndex: "1050",
            inset: "auto",
            left: `${rect.left}px`,
            top: `${rect.top}px`,
            width: `${rect.width}px`,
            height: `${rect.height}px`,
            margin: "0",
            pointerEvents: "none",
          });
          document.body.appendChild(clone);
          const exit = animate(clone, [
            { opacity: 1, transform: "translateY(0) scale(1)" },
            { opacity: 0, transform: "translateY(-9px) scale(.99)" },
          ], { duration: timing.fast, easing: easing.exit });
          if (exit) exit.onfinish = () => clone.remove();
          else clone.remove();
        }
        animate(shell, [
          { opacity: 0, transform: "translateY(10px) scale(.995)" },
          { opacity: 1, transform: "translateY(0) scale(1)" },
        ], { delay: plan.screenSnapshot ? 55 : 0, duration: 280, easing: easing.standard });
      }
      if (plan.finished) celebrateWinner(root);
    });
  }

  function animateSelection(root, cardId, isSelected) {
    if (!cardId || reducedMotion()) return;
    const cards = [...root.querySelectorAll(`.card[data-card-id="${cardId}"]`)];
    cards.forEach(card => animate(card, isSelected ? [
      { transform: "translateY(0) scale(1)" },
      { transform: "translateY(-23px) scale(1.055)" },
    ] : [
      { transform: "translateY(-23px) scale(1.055)" },
      { transform: "translateY(0) scale(1)" },
    ], { duration: 220, easing: easing.spring }));
  }

  function shakeInvalid(root, cardId, target) {
    const card = cardElement(root, cardId, "hand") || cardElement(root, cardId);
    animate(card, [
      { transform: "translateX(0)" },
      { transform: "translateX(-8px)" },
      { transform: "translateX(8px)" },
      { transform: "translateX(-6px)" },
      { transform: "translateX(5px)" },
      { transform: "translateX(0)" },
    ], { duration: 340, easing: "ease-in-out" });
    animate(target, [
      { borderColor: "rgba(216,100,100,.25)" },
      { borderColor: "rgba(216,100,100,.9)", backgroundColor: "rgba(216,100,100,.16)" },
      { borderColor: "rgba(216,100,100,.25)" },
    ], { duration: 360, easing: easing.standard });
  }

  function beginWinnerExit(root) {
    const overlay = root.querySelector(".overlay.game-over");
    animate(overlay, [
      { opacity: 1, transform: "scale(1)" },
      { opacity: 0, transform: "scale(.985)" },
    ], { duration: timing.fast, easing: easing.exit });
  }

  window.ShiddaAnimations = Object.freeze({
    timing,
    easing,
    prepareAction,
    prepareState,
    afterRender,
    animateSelection,
    shakeInvalid,
    beginWinnerExit,
    reducedMotion,
  });
})();
