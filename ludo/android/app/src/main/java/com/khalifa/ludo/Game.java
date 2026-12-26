package com.khalifa.ludo;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Authoritative rules. Coordinates and progress match public/js/geometry.js. */
final class Game {
    static final Gson JSON = new Gson();
    static final int HOME = 56, LAST_TRACK = 50;
    static final String[] COLORS = {"Red", "Green", "Yellow", "Blue"};
    static final String[] BUDDIES = {"🐰", "🌱", "🐥", "🐱"};
    static final String[] AVATARS = {"🐵","🐯","🦁","🐘","🦚","🐉","🦅","🐺","🦊","🐼","🐸","🐮","🐻","🦄","🐷","🐲"};
    static final String[] BOTS = {"Robo Ram", "Bot Bhim", "Chatur AI", "Tin Tara"};
    static final String[] EMOTES = {"😂","😎","😡","😭","🔥","🎉","👏","🙏"};

    static final class Seat {
        String owner, name, avatar;
        boolean bot, extra;

        Seat(String owner, String name, String avatar, boolean extra) {
            this.owner = owner;
            bot = owner == null;
            this.name = name;
            this.avatar = avatar;
            this.extra = extra;
        }
    }

    static final class Capture {
        int seat, token, from;
        Capture(int seat, int token, int from) {
            this.seat = seat;
            this.token = token;
            this.from = from;
        }
    }

    static final class Event {
        String type;
        int seat, token, from, to, value;
        boolean extra, reachedHome, voided, noMoves;
        List<Integer> path = new ArrayList<>();
        List<Capture> captures = new ArrayList<>();

        Event(String type, int seat) {
            this.type = type;
            this.seat = seat;
        }
    }

    static final class Action {
        String kind, name, avatar;
        int slot;
        Action(String kind, int slot) {
            this.kind = kind;
            this.slot = slot;
        }
        Action profile(String name, String avatar) {
            this.name = name;
            this.avatar = avatar;
            return this;
        }
    }

    int format = 1;
    String id = UUID.randomUUID().toString();
    boolean offline;
    // A process that takes over gets a fresh branch. Each entry records how far
    // this copy followed that writer. Equal move counts alone do not prove ancestry.
    Map<String, Long> lineage = new HashMap<>();
    String writer;
    long revision, savedAt;
    String phase = "lobby";
    Seat[] seats = new Seat[4];
    int[][] tokens = new int[4][4];
    int turn, dice, sixes;
    boolean rolled;
    List<Integer> movable = new ArrayList<>();
    List<Integer> ranking = new ArrayList<>();
    List<String> log = new ArrayList<>();
    Event event;

    Game() {
        for (int[] row : tokens) Arrays.fill(row, -1);
    }

    Game copy() { return JSON.fromJson(JSON.toJson(this), Game.class); }
    String code() { return id.substring(0, 6).toUpperCase(java.util.Locale.ROOT); }
    String stamp() { return writer + "/" + revision; }
    boolean includes(Game old) {
        return id.equals(old.id) && revision >= old.revision
                && lineage.getOrDefault(old.writer, 0L) >= old.revision;
    }
    void checkpoint(String branch) {
        writer = branch;
        lineage.put(branch, ++revision);
        savedAt = System.currentTimeMillis();
    }

    boolean playing() { return "playing".equals(phase); }
    boolean lobby() { return "lobby".equals(phase); }
    boolean owns(String owner, int seat) {
        return owner != null && seat >= 0 && seat < 4 && seats[seat] != null
                && owner.equals(seats[seat].owner);
    }
    int first(String owner) {
        for (int i = 0; i < 4; i++) if (owns(owner, i)) return i;
        return -1;
    }
    int count() {
        int n = 0;
        for (Seat s : seats) if (s != null) n++;
        return n;
    }
    static boolean safe(int index) { return index % 13 == 0 || index % 13 == 8; }
    static boolean onTrack(int p) { return p >= 0 && p <= LAST_TRACK; }
    static int cell(int seat, int p) { return (seat * 13 + p) % 52; }

    static void require(boolean ok, String text) {
        if (!ok) throw new IllegalArgumentException(text);
    }

    static String cleanName(String name) {
        require(name != null, "Enter a player name.");
        String clean = name.replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        require(!clean.isEmpty() && clean.length() <= 14, "Use a name of 1–14 characters.");
        return clean;
    }

    private void log(String text) {
        log.add(0, text);
        if (log.size() > 10) log.remove(log.size() - 1);
    }

    void apply(Action action, String owner, boolean host, Random rng) {
        require(action != null && action.kind != null, "Missing action.");
        int slot = action.slot;
        if ("again".equals(action.kind) || "reset".equals(action.kind)) {
            require(host, "Only the host can restart the game.");
            require("finished".equals(phase) || ("reset".equals(action.kind) && playing()), "No match to reset.");
            phase = "lobby";
            for (int[] row : tokens) Arrays.fill(row, -1);
            turn = dice = sixes = 0;
            rolled = false;
            ranking.clear();
            movable.clear();
            log.clear();
            event = null;
            return;
        }
        if (lobby()) {
            require(slot >= 0 && slot < 4, "Invalid seat.");
            switch (action.kind) {
                case "sit":
                    require(seats[slot] == null, "That colour is taken.");
                    require(Arrays.asList(AVATARS).contains(action.avatar), "Choose an avatar.");
                    seats[slot] = new Seat(owner, cleanName(action.name), action.avatar, first(owner) >= 0);
                    break;
                case "profile":
                    require(owns(owner, slot), "Choose your own seat.");
                    require(Arrays.asList(AVATARS).contains(action.avatar), "Choose an avatar.");
                    seats[slot].name = cleanName(action.name);
                    seats[slot].avatar = action.avatar;
                    break;
                case "bot":
                    require(host, "Only the host can add bots.");
                    require(seats[slot] == null, "That colour is taken.");
                    seats[slot] = new Seat(null, BOTS[slot], "🤖", false);
                    break;
                case "leave":
                    require(seats[slot] != null && (host || owns(owner, slot)), "That is not your seat.");
                    seats[slot] = null;
                    break;
                case "start":
                    require(host && first(owner) >= 0, "The host needs a colour to start.");
                    require(count() >= 2, "Add another player or bot first.");
                    phase = "playing";
                    for (turn = 0; seats[turn] == null; turn++) { /* first occupied seat */ }
                    event = new Event("start", turn);
                    log("Game started. Roll a six to leave the yard.");
                    break;
                default: throw new IllegalArgumentException("Choose a seat first.");
            }
            return;
        }
        require(playing() && owns(owner, turn), "It’s not your turn.");
        if ("roll".equals(action.kind)) roll(1 + rng.nextInt(6));
        else if ("move".equals(action.kind)) move(slot);
        else throw new IllegalArgumentException("Unknown action.");
    }

    private List<Integer> legal() {
        List<Integer> moves = new ArrayList<>();
        if (sixes == 3) return moves;
        for (int t = 0; t < 4; t++) {
            int p = tokens[turn][t];
            if (p == -1 ? dice == 6 : p + dice <= HOME) moves.add(t);
        }
        return moves;
    }

    void roll(int value) {
        require(playing() && !rolled && value >= 1 && value <= 6, "Already rolled.");
        rolled = true;
        dice = value;
        sixes = dice == 6 ? sixes + 1 : 0;
        movable = legal();
        event = new Event("roll", turn);
        event.value = dice;
        event.voided = sixes == 3;
        event.noMoves = movable.isEmpty();
        log(seats[turn].name + (event.voided ? " rolled three sixes. Turn lost." : " rolled " + dice + "."));
    }

    void pass() {
        require(playing() && rolled && movable.isEmpty(), "There is still a legal move.");
        event = new Event("pass", turn);
        nextTurn();
    }

    private void nextTurn() {
        rolled = false;
        sixes = 0;
        movable.clear();
        for (int i = 0; i < 4; i++) {
            turn = (turn + 1) % 4;
            if (seats[turn] != null && !ranking.contains(turn)) return;
        }
    }

    void move(int token) {
        require(playing() && rolled && movable.contains(token), "Choose a glowing piece.");
        Event e = event = new Event("move", turn);
        e.token = token;
        e.value = dice;
        e.from = tokens[turn][token];
        e.to = e.from < 0 ? 0 : e.from + dice;
        for (int i = e.from + 1; i <= e.to; i++) e.path.add(i);
        tokens[turn][token] = e.to;
        String who = seats[turn].name;
        int dest = cell(turn, e.to);
        if (onTrack(e.to) && !safe(dest)) {
            for (int other = 0; other < 4; other++) {
                if (other == turn || seats[other] == null) continue;
                for (int t = 0; t < 4; t++) {
                    int p = tokens[other][t];
                    if (onTrack(p) && cell(other, p) == dest) {
                        e.captures.add(new Capture(other, t, p));
                        tokens[other][t] = -1;
                        log(who + " sent " + seats[other].name + " back to the yard.");
                    }
                }
            }
        }
        e.reachedHome = e.to == HOME;
        e.extra = dice == 6 || e.reachedHome || !e.captures.isEmpty();
        if (e.reachedHome) log(who + " brought a piece home.");
        rolled = false;
        movable.clear();
        if (finished(turn)) {
            ranking.add(turn);
            log(who + " finished #" + ranking.size() + ".");
            if (count() == ranking.size() + 1) {
                for (int i = 0; i < 4; i++) if (seats[i] != null && !ranking.contains(i)) ranking.add(i);
                phase = "finished";
            } else nextTurn();
        } else if (!e.extra) nextTurn();
    }

    boolean finished(int seat) {
        for (int p : tokens[seat]) if (p != HOME) return false;
        return true;
    }

    private boolean threatened(int square) {
        if (safe(square)) return false;
        for (int i = 0; i < 4; i++) {
            if (i == turn || seats[i] == null) continue;
            for (int p : tokens[i]) {
                int d = (square - cell(i, p) + 52) % 52;
                if (onTrack(p) && d > 0 && d <= 6 && p + d <= LAST_TRACK) return true;
            }
        }
        return false;
    }

    int choose(Random rng) {
        int best = -1;
        double score = -1e6;
        for (int t : movable) {
            int from = tokens[turn][t], to = from < 0 ? 0 : from + dice;
            double s = to / 10.0 + rng.nextDouble() * 2;
            if (from < 0) s += 30;
            if (to == HOME) s += 45;
            else if (to > LAST_TRACK && from <= LAST_TRACK) s += 25;
            if (onTrack(to)) {
                int dest = cell(turn, to);
                if (safe(dest)) s += 12;
                else for (int i = 0; i < 4; i++) {
                    if (i == turn || seats[i] == null) continue;
                    for (int p : tokens[i]) if (onTrack(p) && cell(i, p) == dest) s += 50 + p / 2.0;
                }
                if (threatened(dest)) s -= 28 + to / 4.0;
            }
            if (onTrack(from) && threatened(cell(turn, from))) s += 18 + from / 4.0;
            if (best < 0 || s > score) {
                best = t;
                score = s;
            }
        }
        return best;
    }

    int animationMs() {
        if (event == null || !playing()) return 0;
        if ("roll".equals(event.type)) return 1300;
        if ("move".equals(event.type)) return 260 * event.path.size() + (event.captures.isEmpty() ? 0 : 1100)
                + (event.reachedHome ? 550 : 0) + 400;
        return "start".equals(event.type) ? 850 : 0;
    }

    /** Check stored and incoming data before it can replace a working copy. */
    void validate() {
        String bad = "Invalid or incompatible game save.";
        require(format == 1 && id != null && id.matches("[a-f0-9-]{36}") && writer != null
                && revision > 0 && lineage.getOrDefault(writer, 0L) == revision && lineage.size() <= 1024, bad);
        require(lobby() || playing() || "finished".equals(phase), bad);
        require(turn >= 0 && turn < 4 && dice >= 0 && dice <= 6 && sixes >= 0 && sixes <= 3, bad);
        require(seats.length == 4 && tokens.length == 4 && ranking.size() <= 4 && log.size() <= 10, bad);
        for (int i = 0; i < 4; i++) {
            Seat s = seats[i];
            if (s != null) {
                require(s.bot == (s.owner == null) && (s.bot || s.owner.matches("[a-f0-9]{64}")), bad);
                require(cleanName(s.name).equals(s.name) && (s.bot ? "🤖".equals(s.avatar) :
                        Arrays.asList(AVATARS).contains(s.avatar)), bad);
            }
            require(tokens[i].length == 4, bad);
            for (int p : tokens[i]) require(p >= -1 && p <= HOME && (s != null || p == -1), bad);
        }
        for (int i = 0; i < ranking.size(); i++) {
            int seat = ranking.get(i);
            require(seat >= 0 && seat < 4 && seats[seat] != null && ranking.indexOf(seat) == i, bad);
            if (playing() || i < ranking.size() - 1) require(finished(seat), bad);
        }
        require(lobby() || count() >= 2 && seats[turn] != null, bad);
        require(!playing() || !ranking.contains(turn), bad);
        require(!"finished".equals(phase) || ranking.size() == count(), bad);
        require(rolled ? playing() && dice > 0 && movable.equals(legal()) : movable.isEmpty(), bad);
        if (event != null) {
            require(event.seat >= 0 && event.seat < 4 && event.token >= 0 && event.token < 4, bad);
            require(event.path.size() <= 6 && event.captures.size() <= 12, bad);
            for (int p : event.path) require(p >= 0 && p <= HOME, bad);
            for (Capture c : event.captures) require(c.seat >= 0 && c.seat < 4 && c.token >= 0 && c.token < 4, bad);
        }
    }
}
