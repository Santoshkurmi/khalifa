package com.khalifa.ludo;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import static org.junit.Assert.*;

/** Real WebSocket peers on loopback, with different device identities and save directories. */
public class RoomTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final List<Phone> phones = new ArrayList<>();

    final class Phone implements Room.Listener {
        final File files;
        final GameStore store;
        final Room room;
        volatile Room.View v;
        volatile String note;
        Phone(File files) {
            this.files = files;
            store = new GameStore(files);
            room = new Room(store, this);
            phones.add(this);
        }
        public void changed(Room.View v) { this.v = v; }
        public void message(String s) { note = s; }
        public void signal(Room.Signal s) { note = s.emoji; }
        void await(Predicate<Room.View> condition) throws Exception {
            long end = System.nanoTime() + 10_000_000_000L;
            while (System.nanoTime() < end) {
                Room.View x = v;
                if (x != null && condition.test(x)) return;
                if (x != null && x.lost) fail(x.problem);
                Thread.sleep(20);
            }
            fail("Timed out: " + note + " " + (v == null ? "No room" : Game.JSON.toJson(v.game)));
        }
        void synced(long n) throws Exception {
            await(x -> x.game != null && !x.saving && x.game.revision >= n);
        }
        void join(Phone host) throws Exception {
            room.join("127.0.0.1:" + host.v.port, host.v.game.id);
            synced(host.v.game.revision);
        }
        void sit(int seat) { room.act(v.game.stamp(),
                new Game.Action("sit",seat).profile("Friend " + seat, Game.AVATARS[seat])); }
    }

    @After public void close() { for (Phone p : phones) p.room.close(); }

    @Test public void hostDiesPlayersRehostAndOriginalReturns() throws Exception {
        Phone a = new Phone(tmp.newFolder()), b = new Phone(tmp.newFolder()), c = new Phone(tmp.newFolder());
        a.room.create(false, 0, "Alice", "🐵");
        a.synced(1);
        b.join(a);
        b.sit(1);
        a.synced(2);
        c.join(a);
        c.sit(2);
        a.synced(3);
        String id = a.v.game.id;
        a.room.act(a.v.game.stamp(), new Game.Action("start", 0));
        a.synced(4);
        b.synced(4);
        c.synced(4);
        String old = a.v.game.stamp();
        a.room.act(old, new Game.Action("roll",0));
        a.room.act(old, new Game.Action("roll",0)); // duplicated tap
        a.synced(5);
        assertEquals(3, a.v.savedPhones());
        assertEquals(5, c.store.load(id).revision);
        assertEquals(5, b.store.load(id).revision);
        int roll = a.v.game.dice;
        a.room.close(); // No final save or logout handshake
        b.await(v -> v.lost);
        c.await(v -> v.lost);
        b.room.close();
        c.room.close();

        Phone newHost = new Phone(b.files);
        newHost.room.restore(id);
        newHost.synced(5);
        assertTrue(newHost.v.paused);
        assertEquals(roll, newHost.v.game.dice);
        assertTrue(newHost.v.game.rolled);
        assertEquals(1, newHost.v.game.first(newHost.v.me));
        Phone guest = new Phone(c.files), original = new Phone(a.files);
        guest.join(newHost);
        original.join(newHost);
        newHost.await(v -> !v.saving && v.savedPhones() == 3);
        assertEquals(2, guest.v.game.first(guest.v.me));
        assertTrue(original.v.mine());
        assertFalse(original.v.hosting());
        Thread.sleep(2000);
        assertTrue(newHost.v.paused);
        assertEquals(5, newHost.v.game.revision);
        newHost.room.pause(false);
        original.await(v -> !v.paused && !v.saving);
        if (roll == 6) original.room.act(original.v.game.stamp(),new Game.Action("move",0));
        newHost.synced(6);
        guest.synced(6);
        assertEquals(newHost.v.game.stamp(), guest.store.load(id).stamp());
        assertEquals(newHost.v.game.stamp(), original.store.load(id).stamp());
        guest.room.close();
        newHost.await(v -> v.paused && v.savedPhones() == 2);
    }

    @Test public void sharedDeviceResumePreservesUnspentSix() throws Exception {
        Phone p = new Phone(tmp.newFolder());
        p.room.create(true, 0, "Alice", "🐵");
        p.synced(1);
        p.sit(3);
        p.synced(2);
        p.room.act(p.v.game.stamp(),new Game.Action("start",0));
        p.synced(3);
        p.room.close();
        Game g = p.store.load(p.v.game.id);
        g.roll(6);
        g.checkpoint("next");
        p.store.save(g);
        Phone restart = new Phone(p.files);
        restart.room.restore(g.id);
        restart.synced(4);
        assertTrue(restart.v.paused);
        assertEquals(4, restart.v.game.movable.size());
        assertTrue(restart.v.game.owns(restart.v.me,3));
        restart.room.pause(false);
        restart.room.act(g.stamp(), new Game.Action("move",2));
        restart.synced(5);
        assertEquals(0, restart.v.game.tokens[0][2]);
        assertEquals(0, restart.v.game.turn);
    }
    @Test public void staleHostCannotReplaceNewerGuestProgress() throws Exception {
        Phone a = new Phone(tmp.newFolder()), b = new Phone(tmp.newFolder());
        a.room.create(false,0,"Alice","🐵");
        a.synced(1);
        b.join(a);
        b.sit(1);
        a.synced(2);
        b.synced(2);
        String id = a.v.game.id;
        b.room.close();
        a.room.close();
        // The other phone has already started a newer match in this same room.
        Game newer = b.store.load(id);
        newer.apply(new Game.Action("start",0), b.store.owner(), true, new java.util.Random(1));
        newer.checkpoint("other");
        b.store.save(newer);
        Phone oldHost = new Phone(a.files), guest = new Phone(b.files);
        oldHost.room.restore(id);
        oldHost.synced(2);
        guest.room.join("127.0.0.1:" + oldHost.v.port, id);
        guest.await(v -> v.lost);
        assertTrue(guest.v.problem.contains("newer"));
        assertEquals(newer.stamp(),guest.store.load(id).stamp());
        assertEquals(newer.stamp(),guest.v.game.stamp());
        assertNotNull(guest.v.conflict);
        assertEquals(1, guest.store.list(guest.v.me).size());
    }

    @Test public void originalHostCanKeepBothVersionsAndRejoinAfterSplit() throws Exception {
        Phone a = new Phone(tmp.newFolder()), b = new Phone(tmp.newFolder());
        a.room.create(false,0,"Alice","🐵");
        a.synced(1);
        b.join(a);
        b.sit(1);
        a.synced(2);
        a.room.act(a.v.game.stamp(),new Game.Action("start",0));
        a.synced(3);
        b.synced(3);
        String id = a.v.game.id;
        a.room.close();
        b.await(v -> v.lost);
        b.room.close();

        // A roll was only on the original host when the network went down.
        Game original = a.store.load(id);
        original.roll(6);
        original.checkpoint(original.writer);
        a.store.save(original);
        Game other = b.store.load(id);
        other.roll(3);
        other.checkpoint("other");
        b.store.save(other);
        Phone next = new Phone(b.files);
        next.room.restore(id);
        next.synced(4);
        Phone returning = new Phone(a.files);
        String endpoint = "127.0.0.1:" + next.v.port;
        returning.room.join(endpoint,id);
        returning.await(v -> v.lost);
        GameStore.Conflict conflict = returning.v.conflict;
        assertNotNull(conflict);
        assertEquals(6,conflict.local.dice);
        assertEquals(3,conflict.offered.dice);
        returning.room.close();

        Phone accepted = new Phone(a.files);
        accepted.room.join(endpoint,id,conflict);
        accepted.synced(4);
        assertTrue(accepted.v.mine());
        assertTrue(accepted.v.paused);
        assertEquals(3,accepted.store.load(id).dice);
        List<Game> saves = accepted.store.list(accepted.v.me);
        assertEquals(2,saves.size());
        for (Game g : saves) if (!g.id.equals(id)) {
            Phone archived = new Phone(a.files);
            archived.room.restore(g.id);
            archived.synced(4);
            assertTrue(archived.v.paused && archived.v.mine());
            assertEquals(6,archived.v.game.dice);
            assertEquals(original.stamp(),archived.v.game.stamp());
        }
    }

    @Test public void failedGuestSavePausesRoomAndRejoinCatchesUp() throws Exception {
        Phone a = new Phone(tmp.newFolder()), b = new Phone(tmp.newFolder());
        a.room.create(false,0,"Alice","🐵");
        a.synced(1);
        b.join(a);
        b.sit(1);
        a.synced(2);
        a.room.act(a.v.game.stamp(),new Game.Action("start",0));
        a.synced(3);
        b.synced(3);
        String id = a.v.game.id;
        // Block the next temporary file, the same write path used on a full disk.
        File obstacle = new File(b.files, id + ".0.tmp");
        assertTrue(obstacle.mkdir());
        a.room.act(a.v.game.stamp(),new Game.Action("roll",0));
        b.await(v -> v.lost);
        a.await(v -> v.paused && !v.saving);
        assertEquals(3,b.store.load(id).revision);
        assertEquals(4,a.store.load(id).revision);
        assertTrue(a.v.game.rolled);
        b.room.close();
        assertTrue(obstacle.delete());
        Phone back = new Phone(b.files);
        back.join(a);
        assertTrue(back.v.paused);
        assertEquals(a.v.game.stamp(),back.store.load(id).stamp());
        assertEquals(a.v.game.dice,back.v.game.dice);
    }

    @Test public void failedHostSaveKeepsTurnAndDoesNotPublishRoll() throws Exception {
        Phone a = new Phone(tmp.newFolder()), b = new Phone(tmp.newFolder());
        a.room.create(false,2,"Alice","🐵");
        a.synced(1);
        b.join(a);
        b.sit(1);
        a.synced(2);
        a.room.act(a.v.game.stamp(),new Game.Action("start",0));
        a.synced(3);
        b.synced(3);
        String id = a.v.game.id;
        File obstacle = new File(a.files,id + ".1.tmp");
        assertTrue(obstacle.mkdir());
        assertTrue(b.v.mine());
        String turn = b.v.game.stamp();
        b.room.act(turn,new Game.Action("roll",0));
        a.await(v -> v.paused);
        b.await(v -> v.paused);
        assertEquals(3,a.v.game.revision);
        assertEquals(3,b.store.load(id).revision);
        assertFalse(b.v.game.rolled);
        assertTrue(obstacle.delete());
        a.room.pause(false);
        b.await(v -> !v.paused);
        assertEquals(turn,b.v.game.stamp());
        b.room.act(turn,new Game.Action("roll",0));
        b.synced(4);
        a.synced(4);
        assertTrue(b.v.game.rolled);
        assertEquals(a.store.load(id).dice,b.store.load(id).dice);
    }
}
