import { LudoBoard } from './js/board3d.js';
import { phoneGarden } from './garden.js';
import { COLORS, HOME } from './js/geometry.js';
import { sfx } from './js/sfx.js';

// Widen the vertical field of view on tall screens. The original camera's
// distance limit would otherwise crop the sides of the board in portrait.
class PhoneBoard extends LudoBoard {
  resize() {
    super.resize();
    this.fitDist = this.exploring ? 32 : 39;
    const w = this.container.clientWidth || 1;
    const h = this.container.clientHeight || 1;
    // Leave room for the native controls along the bottom edge.
    this.camera.setViewOffset(w, h, 0, w > 1.5 * h ? 42 : 24, w, h);
    this.frameBoard();
  }

  frameBoard() {
    const { camera, controls } = this;
    // Allow extra space for the corners when looking along a diagonal.
    // Fit at the reset distance, so pinch zoom still works independently.
    const diagonal = this.exploring ? Math.abs(Math.sin(2 * controls.getAzimuthalAngle())) : 0;
    const tilt = this.exploring ? Math.sin(controls.getPolarAngle()) : 0.65;
    const halfWidth = 9.3 + 2.2 * tilt + 3 * diagonal;
    const { fullHeight, offsetY } = camera.view;
    const clearHeight = Math.max(0.38, 1 - 2 * (128 - offsetY) / fullHeight);
    const halfHeight = Math.max(halfWidth / camera.aspect, (9.6 + 3.8 * diagonal) / clearHeight);
    camera.fov = 2 * Math.atan(halfHeight / 32) * 180 / Math.PI;
    camera.updateProjectionMatrix();
  }

  wake() {
    this.activeUntil = performance.now() + 1500;
  }

  burst(...args) {
    this.wake();
    super.burst(...args);
  }

  tick() {
    if (document.hidden) return;
    const now = performance.now();
    // Keep full speed for play, gestures and effects. Between turns the only
    // motion is the characters idling and the die waiting to be picked up.
    const active = now < this.activeUntil || this.tweens.length || this.dieState.held ||
      this.inter?.pawns?.length || this.bubbles.length || this.shake;
    const interval = active ? 15 : this.exploring ? 48 : 64;
    if (now - this.lastFrame < interval) return;
    this.lastFrame = now;
    super.tick();
  }
}

const result = document.getElementById('result');
const board = new PhoneBoard(document.getElementById('stage'), {
  onDie: roll,
  onPawn: token => play('move', token),
  onHop: (i, n) => sfx.hop(i, n),
  onCapture: () => sfx.capture(),
  onHome: () => sfx.home(),
  onPoke: p => { if (latest) window.Phone?.poke(JSON.stringify({ ...p, kind: 'poke' })); },
  onPreview: p => { if (p.capture || p.home) flash(p.capture ? 'Capture!' : 'Home!'); },
  onDieBounce: strength => sfx.dieBounce(strength),
  sfx: (name, ...args) => sfx[name]?.(...args),
}, { garden: phoneGarden });
board.renderer.setPixelRatio(Math.min(devicePixelRatio, 1.5));
board.sun.shadow.mapSize.set(1024, 1024);
board.renderer.domElement.addEventListener('pointerdown', () => board.wake(), { passive: true });
board.controls.addEventListener('change', () => {
  board.wake();
  if (board.exploring) board.frameBoard();
});

const players = document.getElementById('players');
let latest = null, applied = null, animating = false, requested = false;
let topView = false, seatView = 0, flashTimer, session = 0;
const stamp = g => g.writer + '/' + g.revision;
const seatFor = ({ game: g, me }) => {
  if (g.seats[g.turn]?.owner === me) return g.turn;
  return Math.max(0, g.seats.findIndex(s => s?.owner === me));
};

function flash(message) {
  clearTimeout(flashTimer);
  result.textContent = message;
  result.hidden = false;
  flashTimer = setTimeout(() => { result.hidden = true; }, 1100);
}

function resetPieces() {
  board.setSeated([true,true,true,true]);
  board.setTokens(Array.from({length:4}, () => [-1,-1,-1,-1]));
  board.placeDie(0,6);
}

function showBoard(open) {
  session++;
  latest = applied = null;
  requested = topView = false;
  players.replaceChildren();
  board.exploring = open;
  board.resize();
  seatView = 0;
  board.setView(0, { top: false, instant: !open });
  board.cancelThrow();
  board.cancelDrops();
  resetPieces();
  board.setInteractive(open ? { turnSeat: 0, canRoll: true } : null);
  result.hidden = true;
}

async function roll() {
  if (latest) return play('roll', 0);
  if (!board.exploring || board.dieState.rolling) return;
  result.hidden = true;
  board.setInteractive(null);
  const started = session;
  const value = 1 + Math.floor(Math.random() * 6);
  await board.rollDice(0, value);
  if (started !== session || latest || !board.exploring) {
    if (!latest) resetPieces();
    else if (!animating) board.placeDie(latest.game.turn, latest.game.dice || 6);
    return;
  }
  board.setInteractive({ turnSeat: 0, canRoll: true });
  if (value === 6) sfx.six();
  flash('You rolled ' + value);
}

function play(kind, token) {
  if (!latest || animating || requested || !latest.enabled) return;
  const g = latest.game;
  if (g.seats[g.turn].owner !== latest.me) return;
  if (kind === 'roll' ? g.rolled : !g.movable.includes(token)) return;
  requested = true;
  board.setInteractive(null);
  sfx.click();
  window.Phone?.play(stamp(g), kind, token);
}

function cards({ game: g, me, online, away }) {
  players.replaceChildren();
  for (let i=0; i<4; i++) {
    const s = g.seats[i];
    if (!s) continue;
    const card = document.createElement('div');
    card.className = 'player' + (g.turn === i ? ' active' : '');
    card.style.setProperty('--color', COLORS[i].hex);
    const face = document.createElement('b');
    const rank = g.ranking.indexOf(i);
    face.textContent = rank >= 0 ? ['🥇','🥈','🥉','4'][rank] : s.avatar;
    const label = document.createElement('span');
    const offline = !s.bot && !online.includes(s.owner);
    label.textContent = (offline ? '○ ' : away.includes(s.owner) ? '⏳ ' : s.owner === me ? '★ ' : '') + s.name;
    card.append(face, label);
    for (const p of g.tokens[i]) {
      const pip = document.createElement('i');
      pip.className = p === HOME ? 'home' : p >= 0 ? 'out' : '';
      card.append(pip);
    }
    players.append(card);
  }
}

function interactive() {
  if (!latest || animating || applied !== stamp(latest.game)) return;
  const { game:g, me, enabled } = latest;
  const active = enabled && !requested && g.phase === 'playing' && g.seats[g.turn].owner === me;
  board.setInteractive({
    turnSeat: g.turn, seat: g.turn, dice: g.dice, canRoll: active && !g.rolled,
    pawns: active && g.rolled ? g.movable : [],
  });
  window.Phone?.rendered(applied);
}

// The Java session owns the state. Never replay a roll on reconnect and never
// let an animation queued before a disconnect submit a move for a later turn.
async function applyLatest() {
  if (animating || !latest) return;
  animating = true;
  try {
    while (latest && stamp(latest.game) !== applied) {
      const snapshot = latest, started = session;
      const g = snapshot.game, e = g.event;
      const animate = applied && snapshot.animate && !document.hidden;
      board.setInteractive(null);
      board.setSeated(g.seats.map(Boolean));
      const seat = seatFor(snapshot);
      if (seat !== seatView || !applied) {
        seatView = seat;
        board.setView(seat, { top: topView });
      }
      if (animate && e?.type === 'roll') {
        await board.rollDice(e.seat, e.value);
        if (started !== session) {
          if (!latest) resetPieces();
          continue;
        }
        if (e.voided) { flash('Three sixes!'); sfx.noMove(); }
        else if (e.noMoves) { flash('No moves'); sfx.noMove(); }
        else if (e.value === 6) sfx.six();
      } else if (animate && e?.type === 'move') {
        await board.animateMove(e, g.tokens);
        if (started !== session) {
          if (!latest) resetPieces();
          continue;
        }
        if (e.captures.length) flash('Capture!');
        else if (e.reachedHome) flash('Home!');
        else if (e.extra && g.phase === 'playing') flash('Bonus roll!');
      } else {
        board.cancelThrow();
        board.cancelDrops();
        board.placeDie(g.turn, g.dice || 6);
      }
      if (!latest || latest.game.id !== g.id) continue;
      board.setTokens(g.tokens);
      applied = stamp(g);
      if (g.phase === 'finished') {
        board.fireworks(COLORS[g.ranking[0]].hex);
        sfx.win();
      } else if (g.seats[g.turn].owner === snapshot.me && !g.rolled && snapshot.enabled) {
        sfx.yourTurn();
      }
    }
  } finally {
    animating = false;
    interactive();
  }
}

function match(snapshot) {
  if (!latest) {
    session++;
    board.exploring = true;
    board.resize();
    result.hidden = true;
    applied = null;
    topView = snapshot.top;
  }
  if (!snapshot.enabled || !latest || stamp(latest.game) !== stamp(snapshot.game)) requested = false;
  latest = snapshot;
  cards(snapshot);
  if (!snapshot.enabled) {
    board.cancelThrow();
    board.cancelDrops();
    board.setInteractive(null);
  }
  applyLatest();
}

function signal(s) {
  if (!latest) return;
  if (s.kind === 'poke') {
    board.poke(s.seat, s.token, { reaction:s.reaction, text:s.text, remote:true });
  } else {
    const el = document.createElement('div');
    el.className = 'reaction';
    el.textContent = (latest.game.seats[s.seat]?.name || '') + '  ' + s.emoji;
    document.body.append(el);
    sfx.pop();
    setTimeout(() => el.remove(), 1700);
  }
}

window.ludo = {
  match, signal, showBoard, roll,
  freeze() { if (latest) latest.enabled = false; board.setInteractive(null); },
  retry() { requested = false; board.cancelThrow(); board.cancelDrops(); interactive(); },
  view(top) { topView = top; board.setView(seatView, { top }); },
  night: on => board.setNight(on),
  mute: on => { if (sfx.muted !== on) sfx.toggle(); },
};
