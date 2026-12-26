package com.khalifa.ludo;

import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.ServerHandshake;
import org.java_websocket.server.WebSocketServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Single writer for one match. All decisions, timers and saves run on the room thread. */
final class Room {
    static final String PATH = "/ludo-1";
    private static final int MAX_FRAME = GameStore.LIMIT + 8192;
    private static final int BACKUP_TIMEOUT = 8000;

    interface Listener {
        void changed(View view);
        void message(String text);
        void signal(Signal signal);
    }

    static final class Signal {
        String kind, emoji, reaction, text;
        int seat, token;
    }

    static final class View {
        final Game game;
        final GameStore.Conflict conflict;
        final String me, host, problem;
        final int port;
        final boolean paused, saving, lost;
        final long deadline;
        final List<String> online, away;

        View(Game game, String me, int port, Wire status, String problem, GameStore.Conflict conflict) {
            this.conflict = conflict;
            this.game = game;
            this.me = me;
            host = status.host;
            this.port = port;
            paused = status.paused;
            saving = status.saving;
            this.problem = problem;
            lost = problem != null;
            online = status.online;
            away = status.away;
            deadline = status.remaining > 0 ? System.currentTimeMillis() + status.remaining : 0;
        }

        boolean hosting() { return me.equals(host); }
        boolean mine() { return game != null && game.owns(me, game.turn); }
        boolean missing(Game.Seat s) { return s != null && !s.bot && !online.contains(s.owner); }
        int savedPhones() {
            Set<String> devices = new HashSet<>();
            for (Game.Seat s : game.seats) if (s != null && !s.bot && !missing(s)) devices.add(s.owner);
            return devices.size();
        }
    }

    private static final class Wire {
        String kind, host, stamp, key, proof, challenge, error;
        Game game;
        Game.Action action;
        Signal signal;
        List<String> online = new ArrayList<>(), away = new ArrayList<>();
        boolean paused, saving;
        long remaining;
        Wire(String kind) { this.kind = kind; }
    }

    private final ScheduledThreadPoolExecutor loop = new ScheduledThreadPoolExecutor(1);
    private final GameStore store;
    private final Listener listener;
    private final SecureRandom rng = new SecureRandom();
    private final String branch = UUID.randomUUID().toString();
    private final Map<WebSocket, String> challenges = new HashMap<>(), players = new HashMap<>();
    private final Map<String, Long> lastSignal = new HashMap<>();
    private final Set<WebSocket> pending = new HashSet<>();
    private final Set<String> away = new HashSet<>();
    private Game game;
    private GameStore.Conflict approved;
    private String me = "", expected;
    private int port;
    private boolean host, paused, lost;
    private volatile boolean closed;
    private Wire lastStatus = new Wire("status");
    private WebSocketClient client;
    private WebSocketServer server;
    private ScheduledFuture<?> timer, ackTimer;
    private long deadline;

    Room(GameStore store, Listener listener) {
        this.store = store;
        this.listener = listener;
        loop.setRemoveOnCancelPolicy(true);
        loop.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    private void enqueue(Runnable work) {
        if (closed) return;
        try {
            loop.execute(() -> {
                if (!closed && !lost) work.run();
            });
        } catch (RejectedExecutionException ignored) { /* a socket closed after the room */ }
    }

    void create(boolean offline, int seat, String name, String avatar) {
        enqueue(() -> {
            try {
                me = store.owner();
                Game g = new Game();
                g.offline = offline;
                g.apply(new Game.Action("sit", seat).profile(name, avatar), me, true, rng);
                if (offline) g.apply(new Game.Action("bot", (seat + 2) % 4), me, true, rng);
                g.checkpoint(branch);
                store.save(g);
                open(g);
            } catch (Exception e) { fail("Cannot create a saved room. " + e.getMessage()); }
        });
    }

    void restore(String id) {
        enqueue(() -> {
            try {
                me = store.owner();
                Game g = store.load(id);
                Game.require(g != null && g.first(me) >= 0, "No seat on this phone for that save.");
                // Do not increment the revision, reroll, or start any timers during handoff.
                paused = g.playing();
                open(g);
            } catch (Exception e) { fail("Cannot resume this game. " + e.getMessage()); }
        });
    }

    private void open(Game saved) {
        game = saved;
        host = true;
        if (game.offline) { publish(); return; }
        server = new WebSocketServer(new InetSocketAddress(0), 1,
                Collections.singletonList(new Draft_6455(Collections.emptyList(), MAX_FRAME))) {
            @Override public void onStart() {
                enqueue(() -> { port = getPort(); publish(); });
            }
            @Override public void onOpen(WebSocket peer, ClientHandshake request) {
                enqueue(() -> {
                    InetSocketAddress endpoint = peer.getRemoteSocketAddress();
                    if (endpoint == null || !local(endpoint.getAddress()) ||
                            !PATH.equals(request.getResourceDescriptor()) || request.hasFieldValue("Origin")
                            || players.size() + challenges.size() >= 12) {
                        peer.close(1008);
                        return;
                    }
                    Wire w = new Wire("challenge");
                    w.challenge = game.id + "/" + UUID.randomUUID();
                    challenges.put(peer, w.challenge);
                    write(peer, w);
                    loop.schedule(() -> {
                        if (challenges.remove(peer) != null) peer.close(1008);
                    }, 7, TimeUnit.SECONDS);
                });
            }
            @Override public void onClose(WebSocket peer, int code, String reason, boolean remote) {
                enqueue(() -> dropped(peer));
            }
            @Override public void onMessage(WebSocket peer, String body) {
                enqueue(() -> receiveFromPlayer(peer, body));
            }
            @Override public void onError(WebSocket peer, Exception ex) {
                enqueue(() -> {
                    if (peer != null) peer.close();
                    else fail("The Wi-Fi server stopped. Your saved game is still available.");
                });
            }
        };
        server.setConnectionLostTimeout(5);
        server.setDaemon(true);
        server.start();
    }

    static boolean local(InetAddress ip) {
        return ip.isSiteLocalAddress() || ip.isLinkLocalAddress() || ip.isLoopbackAddress();
    }

    void join(String endpoint, String roomId) { join(endpoint, roomId, null); }

    void join(String endpoint, String roomId, GameStore.Conflict approval) {
        enqueue(() -> {
            try {
                approved = approval;
                me = store.owner();
                expected = roomId;
                String[] parts = endpoint.trim().split(":", -1);
                Game.require(parts.length == 2 && parts[0].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"), "Use the host’s Wi-Fi address and port.");
                InetAddress ip = InetAddress.getByName(parts[0]);
                int target = Integer.parseInt(parts[1]);
                Game.require(local(ip) && target > 0 && target <= 65535, "Choose a local Wi-Fi room.");
                client = new WebSocketClient(new URI("ws", null, ip.getHostAddress(), target, PATH, null, null),
                        new Draft_6455(Collections.emptyList(), MAX_FRAME), null, 5000) {
                    @Override public void onOpen(ServerHandshake handshake) { }
                    @Override public void onMessage(String body) { enqueue(() -> receiveFromHost(body)); }
                    @Override public void onClose(int code, String reason, boolean remote) {
                        enqueue(() -> fail(game == null ? "Couldn’t reach that room. Check the Wi-Fi and address."
                                : "Host disconnected. Play is paused."));
                    }
                    @Override public void onError(Exception error) {
                        enqueue(() -> fail("Connection interrupted. Check Wi-Fi or resume a saved copy."));
                    }
                };
                client.setConnectionLostTimeout(5);
                client.connect();
                loop.schedule(() -> {
                    if (game == null) fail("The host didn’t answer. Check the room address.");
                }, 10, TimeUnit.SECONDS);
            } catch (Exception ex) { fail("Couldn’t join. " + ex.getMessage()); }
        });
    }

    private static void write(WebSocket socket, Wire data) {
        if (socket == null || !socket.isOpen()) return;
        try { socket.send(Game.JSON.toJson(data)); }
        catch (RuntimeException ex) { socket.close(); }
    }

    private static void error(WebSocket socket, String text) {
        Wire w = new Wire("error");
        w.error = text;
        write(socket, w);
    }

    private static Wire decode(String json) {
        Game.require(json.length() <= MAX_FRAME, "Message too large.");
        Wire w = Game.JSON.fromJson(json, Wire.class);
        Game.require(w != null && w.kind != null, "Invalid message.");
        return w;
    }

    private void receiveFromPlayer(WebSocket peer, String body) {
        try {
            Game.require(body.length() <= 2048, "Invalid request.");
            Wire w = decode(body);
            String owner = players.get(peer);
            if (owner == null) {
                String nonce = challenges.remove(peer);
                Game.require(nonce != null && "hello".equals(w.kind), "Join the room first.");
                owner = GameStore.verify(w.key, nonce, w.proof);
                if (me.equals(owner) || (!game.lobby() && game.first(owner) < 0)) {
                    error(peer, "This match is reserved for its original players.");
                    peer.close(1008);
                    return;
                }
                // A just-reconnected device replaces only its own old connection.
                for (WebSocket old : new ArrayList<>(players.keySet())) {
                    if (owner.equals(players.get(old))) {
                        players.remove(old);
                        pending.remove(old);
                        old.close();
                    }
                }
                players.put(peer, owner);
                away.remove(owner);
                sendState(peer);
                publish();
                return;
            }
            if ("ack".equals(w.kind)) {
                if (game.stamp().equals(w.stamp) && pending.remove(peer) && pending.isEmpty()) settle();
            } else if ("signal".equals(w.kind)) {
                relay(owner, w.signal);
            } else if ("here".equals(w.kind)) {
                if (away.remove(owner)) { schedule(false); publish(); }
            } else if ("act".equals(w.kind)) {
                action(w.stamp, w.action, owner);
            }
        } catch (IllegalArgumentException e) {
            error(peer, e.getMessage());
            if (!players.containsKey(peer)) peer.close(1008);
        } catch (GeneralSecurityException | RuntimeException | StackOverflowError e) {
            peer.close(1008);
        }
    }

    private void receiveFromHost(String body) {
        try {
            Wire w = decode(body);
            switch (w.kind) {
                case "challenge":
                    Game.require(game == null && w.challenge.matches("[a-f0-9-]{36}/[a-f0-9-]{36}"), "Invalid room.");
                    String id = w.challenge.substring(0,36);
                    Game.require(expected == null || expected.equals(id), "Different game at this address.");
                    expected = id;
                    Wire reply = new Wire("hello");
                    reply.key = store.publicKey();
                    reply.proof = store.sign(w.challenge);
                    write(client, reply);
                    return;
                case "error":
                    if (game == null) fail(w.error);
                    else listener.message(w.error);
                    return;
                case "signal":
                    if (valid(w.signal)) listener.signal(w.signal);
                    return;
                case "state":
                    Game next = w.game;
                    next.validate();
                    Game.require(!next.offline && next.id.equals(expected) && next.stamp().equals(w.stamp)
                            && next.owns(w.host, next.first(w.host)), "Wrong room.");
                    Game.require(game == null || next.includes(game), "This room has older progress.");
                    if (next.first(me) >= 0) {
                        String kept = store.save(next, approved);
                        if (kept != null) listener.message("Your previous copy is in Saved games as " + kept + ".");
                    } else {
                        Game saved = store.load(next.id);
                        Game.require(saved == null || next.includes(saved), "Your saved game is newer. Resume it here.");
                    }
                    approved = null;
                    game = next;
                    Wire ack = new Wire("ack");
                    ack.stamp = game.stamp();
                    write(client, ack);
                    break;
                case "status":
                    if (game == null || !game.stamp().equals(w.stamp)) return;
                    break;
                default: throw new IllegalArgumentException("Unknown room message.");
            }
            Game.require(w.online != null && w.away != null && w.host != null, "Incomplete room status.");
            lastStatus = w;
            listener.changed(new View(game, me, 0, w, null, null));
        } catch (GameStore.Conflict conflict) {
            game = conflict.local;
            fail(conflict.getMessage(), conflict);
        } catch (IOException e) {
            fail("Couldn’t save on this phone. Free some space before reconnecting.");
        } catch (IllegalArgumentException e) {
            fail(e.getMessage());
        } catch (GeneralSecurityException | RuntimeException | StackOverflowError e) {
            fail("Couldn’t verify the game. Your existing saves are unchanged.");
        }
    }

    private Wire status() {
        Wire status = new Wire("status");
        status.host = me;
        status.stamp = game.stamp();
        status.paused = paused;
        status.saving = !pending.isEmpty();
        status.online.add(me);
        status.online.addAll(players.values());
        status.away.addAll(away);
        status.remaining = Math.max(0, deadline - System.currentTimeMillis());
        return status;
    }

    private void publish() {
        Wire s = status();
        lastStatus = s;
        for (WebSocket p : players.keySet()) write(p, s);
        listener.changed(new View(game, me, port, s, null, null));
    }

    private void sendState(WebSocket p) {
        if (game.first(players.get(p)) >= 0) {
            stopTimer();
            pending.add(p);
            if (ackTimer == null) {
                ackTimer = loop.schedule(() -> {
                    for (WebSocket slow : new ArrayList<>(pending)) {
                        dropped(slow);
                        slow.close();
                    }
                }, BACKUP_TIMEOUT, TimeUnit.MILLISECONDS);
            }
        }
        Wire w = status();
        w.kind = "state";
        w.game = game;
        write(p, w);
    }

    private void dropped(WebSocket p) {
        challenges.remove(p);
        String player = players.remove(p);
        if (player == null) return;
        boolean waiting = pending.remove(p);
        if (game.playing() && game.first(player) >= 0) {
            paused = true;
            stopTimer();
        }
        if (waiting && pending.isEmpty()) settle();
        else publish();
    }

    private void commit(Game next) {
        stopTimer();
        try {
            next.checkpoint(branch);
            store.save(next);
        } catch (IOException | RuntimeException e) {
            paused = game.playing();
            publish();
            listener.message("Save failed. The last saved turn is intact. Check available storage.");
            return;
        }
        game = next;
        if (!game.playing()) {
            paused = false;
            away.clear();
        }
        for (WebSocket p : players.keySet()) sendState(p);
        if (pending.isEmpty()) settle();
        else publish();
    }

    private void settle() {
        if (ackTimer != null) ackTimer.cancel(false);
        ackTimer = null;
        schedule(true);
        publish();
    }

    private void action(String stamp, Game.Action a, String owner) {
        Game.require(pending.isEmpty() && !paused, "Wait for the room to resume.");
        Game.require(game.stamp().equals(stamp), "The board changed. Try again.");
        if (a != null && "start".equals(a.kind)) {
            for (Game.Seat seat : game.seats) {
                Game.require(seat == null || seat.bot || online(seat.owner),
                        "Wait for friends to reconnect or remove their seats.");
            }
        }
        Game next = game.copy();
        next.apply(a, owner, me.equals(owner), rng);
        Game.require(next.first(me) >= 0, "The host must keep one colour.");
        away.remove(owner);
        commit(next);
    }

    void act(String stamp, Game.Action action) {
        enqueue(() -> {
            if (game == null) return;
            if (host) {
                try { action(stamp, action, me); }
                catch (IllegalArgumentException e) { listener.message(e.getMessage()); }
            } else {
                Wire w = new Wire("act");
                w.stamp = stamp;
                w.action = action;
                write(client, w);
            }
        });
    }

    void pause(boolean on) {
        enqueue(() -> {
            if (!host || game == null || !game.playing()) return;
            paused = on;
            away.remove(me);
            schedule(false);
            publish();
        });
    }

    void here() {
        enqueue(() -> {
            if (!host) write(client, new Wire("here"));
            else if (away.remove(me)) {
                schedule(false);
                publish();
            }
        });
    }

    private boolean online(String owner) { return me.equals(owner) || players.containsValue(owner); }

    private void stopTimer() {
        if (timer != null) timer.cancel(false);
        timer = null;
        deadline = 0;
    }

    private void schedule(boolean animate) {
        stopTimer();
        if (closed || lost || paused || game == null || !game.playing() || !pending.isEmpty()) return;
        Game.Seat seat = game.seats[game.turn];
        boolean auto = seat.bot || !online(seat.owner) || away.contains(seat.owner);
        boolean pass = game.rolled && game.movable.isEmpty();
        boolean single = game.rolled && !pass;
        for (int t : game.movable) {
            if (game.tokens[game.turn][t] != game.tokens[game.turn][game.movable.get(0)]) single = false;
        }
        if (!pass && !auto && !single && game.offline) return;
        int delay = animate ? game.animationMs() : 0;
        delay += pass ? 450 : auto ? 650 : single ? 4000 : 30000;
        boolean idleLimit = !pass && !auto && !single;
        if (!pass && !auto) deadline = System.currentTimeMillis() + delay;
        timer = loop.schedule(() -> {
            if (closed || lost || paused || !pending.isEmpty()) return;
            if (idleLimit) {
                away.add(seat.owner);
                boolean present = false;
                for (Game.Seat s : game.seats) {
                    if (s != null && !s.bot && online(s.owner) && !away.contains(s.owner)) present = true;
                }
                if (!present) {
                    paused = true;
                    stopTimer();
                    publish();
                    return;
                }
            }
            Game next = game.copy();
            if (pass) next.pass();
            else if (next.rolled) next.move(next.choose(rng));
            else next.roll(rng.nextInt(6) + 1);
            commit(next);
        }, delay, TimeUnit.MILLISECONDS);
    }

    private boolean valid(Signal signal) {
        if (signal == null || signal.seat < 0 || signal.seat > 3) return false;
        if ("emote".equals(signal.kind)) return Arrays.asList(Game.EMOTES).contains(signal.emoji);
        return "poke".equals(signal.kind) && signal.token >= 0 && signal.token < 4
                && signal.text != null && signal.text.length() <= 32
                && Arrays.asList("giggle","jump","spin","wave","dance","love","shakeNo","dizzy").contains(signal.reaction);
    }

    void signal(Signal signal) {
        enqueue(() -> {
            if (game == null || !game.playing() || !valid(signal)) return;
            if (host) relay(me, signal);
            else {
                Wire w = new Wire("signal");
                w.signal = signal;
                write(client, w);
            }
        });
    }

    private void relay(String owner, Signal signal) {
        if (!game.playing() || game.first(owner) < 0 || !valid(signal)) return;
        long now = System.currentTimeMillis();
        boolean emote = "emote".equals(signal.kind);
        if (now - lastSignal.getOrDefault(owner, 0L) < (emote ? 600 : 120)) return;
        lastSignal.put(owner, now);
        if (emote) signal.seat = game.owns(owner, game.turn) ? game.turn : game.first(owner);
        Wire w = new Wire("signal");
        w.signal = signal;
        for (Map.Entry<WebSocket,String> peer : players.entrySet()) {
            if (emote || !peer.getValue().equals(owner)) write(peer.getKey(), w);
        }
        if (emote || !me.equals(owner)) listener.signal(signal);
    }

    private void fail(String reason) { fail(reason, null); }

    private void fail(String reason, GameStore.Conflict conflict) {
        if (closed || lost) return;
        lost = true;
        stopTimer();
        if (client != null) client.close();
        if (host && game != null) lastStatus = status();
        listener.changed(new View(game, me, port, lastStatus,
                reason == null ? "Disconnected from the room." : reason, conflict));
    }

    void close() {
        if (closed) return;
        closed = true;
        loop.execute(() -> {
            loop.shutdown();
            stopTimer();
            if (client != null) client.close();
            if (server != null) {
                try { server.stop(500); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        });
    }
}
