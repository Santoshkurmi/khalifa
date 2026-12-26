package com.khalifa.ludo;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.Random;
import java.util.UUID;

import static org.junit.Assert.*;

public class GameTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final Random rng = new Random(47);

    private Game start(int players) {
        Game g = new Game();
        for (int i = 0; i < players; i++) {
            g.apply(new Game.Action("sit", i).profile("Seat " + i, Game.AVATARS[i]), "p" + i, false, rng);
        }
        g.apply(new Game.Action("start",0), "p0", true, rng);
        return g;
    }

    @Test public void rollAndAuthorization() {
        Game g = start(2);
        assertThrows(IllegalArgumentException.class, () -> g.apply(new Game.Action("roll",0),"p1",false,rng));
        assertThrows(IllegalArgumentException.class, () -> g.apply(new Game.Action("reset",0),"p1",false,rng));
        g.roll(2);
        assertTrue(g.movable.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> g.roll(6));
        g.pass();
        g.roll(6);
        g.move(3);
        assertEquals(0, g.tokens[1][3]);
        g.roll(6);
        g.move(3);
        g.roll(6);
        assertTrue(g.event.voided && g.movable.isEmpty());
        g.pass();
        assertEquals(0, g.turn);
        assertEquals(6, g.tokens[1][3]);
    }

    @Test public void captureStarsAndHome() {
        Game g = start(2);
        g.tokens[0][0] = 1;
        g.tokens[1][1] = g.tokens[1][2] = 42; // absolute cell 3
        g.roll(2);
        g.move(0);
        assertEquals(2, g.event.captures.size());
        assertEquals(-1, g.tokens[1][2]);
        assertEquals(0, g.turn);
        g.tokens[1][1] = 47; // absolute cell 8, a safe star
        g.roll(5);
        g.move(0);
        assertTrue(g.event.captures.isEmpty());
        assertEquals(47, g.tokens[1][1]);
        g.tokens[1] = new int[]{56,56,56,55};
        g.roll(2);
        assertTrue(g.movable.isEmpty());
        g.pass();
        g.roll(4);
        g.move(0);
        g.roll(1);
        g.move(3);
        assertEquals("finished", g.phase);
        assertEquals(Integer.valueOf(1), g.ranking.get(0));
        g.apply(new Game.Action("again",0), "p0",true,rng);
        assertTrue(g.lobby());
        assertEquals(-1, g.tokens[1][3]);
        assertEquals(2, g.count());
    }

    @Test public void botsFinishAndRankingIsComplete() {
        for (int count = 2; count <= 4; count++) {
            Game g = start(count);
            for (int n = 0; n < 5000 && g.playing(); n++) {
                if (!g.rolled) g.roll(1 + rng.nextInt(6));
                else if (g.movable.isEmpty()) g.pass();
                else g.move(g.choose(rng));
            }
            assertEquals("finished", g.phase);
            assertEquals(count, g.ranking.size());
            for (int i = 0; i < count - 1; i++) assertTrue(g.finished(g.ranking.get(i)));
        }
    }

    @Test public void atomicSavesAndConflictProtection() throws Exception {
        File dir = tmp.newFolder();
        GameStore store = new GameStore(dir);
        String me = store.owner();
        Game g = new Game();
        g.apply(new Game.Action("sit", 0).profile("Alice", "🐵"), me, true, rng);
        g.apply(new Game.Action("sit", 1).profile("Bob", "🐯"), me, true, rng);
        g.apply(new Game.Action("start", 0), me, true, rng);
        g.checkpoint(UUID.randomUUID().toString());
        store.save(g);
        Game next = g.copy();
        next.roll(6);
        next.checkpoint(UUID.randomUUID().toString());
        store.save(next);
        Files.write(new File(dir, g.id + ".0.tmp").toPath(), new byte[]{3,1});
        GameStore reopened = new GameStore(dir);
        assertEquals(me, reopened.owner());
        assertEquals(4, reopened.load(g.id).movable.size());
        assertThrows(GameStore.Conflict.class, () -> reopened.save(g));
        Game fork = g.copy();
        fork.roll(1);
        fork.checkpoint(UUID.randomUUID().toString());
        assertThrows(GameStore.Conflict.class, () -> reopened.save(fork));
        fork.pass();
        fork.checkpoint(fork.writer);
        assertThrows(GameStore.Conflict.class, () -> reopened.save(fork));
        assertEquals(6, reopened.load(g.id).dice);
        Files.write(new File(dir, g.id + ".1").toPath(), new byte[]{1,2});
        assertEquals(g.stamp(), reopened.load(g.id).stamp());
    }
}
