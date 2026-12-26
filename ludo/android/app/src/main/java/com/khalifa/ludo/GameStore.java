package com.khalifa.ludo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Lives in app-private, non-backed-up storage. No network addresses or timers in saves. */
final class GameStore {
    private final File dir;
    private KeyPair keys;
    private String owner;
    private static final String ID = "[a-f0-9-]{36}";
    static final int LIMIT = 128 * 1024;

    GameStore(File dir) { this.dir = dir; }

    private void write(File dest, String text) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot open the game folder.");
        File temp = new File(dir, dest.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    static String digest(byte[] data) {
        try {
            StringBuilder out = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
                out.append(Integer.toHexString((b & 255) + 256).substring(1));
            }
            return out.toString();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // A phone proves ownership of all of its seats after a host change without
    // copying its private key into the shared game or sending it to another phone.
    synchronized String owner() throws IOException, GeneralSecurityException {
        if (owner != null) return owner;
        File file = new File(dir, "identity");
        if (file.exists()) {
            String[] parts = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n");
            KeyFactory k = KeyFactory.getInstance("EC");
            keys = new KeyPair(k.generatePublic(new X509EncodedKeySpec(decode(parts[0]))),
                    k.generatePrivate(new PKCS8EncodedKeySpec(decode(parts[1]))));
        } else {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
            gen.initialize(new ECGenParameterSpec("secp256r1"));
            keys = gen.generateKeyPair();
            write(file, publicKey() + "\n" + encode(keys.getPrivate().getEncoded()));
        }
        owner = digest(keys.getPublic().getEncoded());
        return owner;
    }

    private static String encode(byte[] bytes) { return Base64.getEncoder().encodeToString(bytes); }
    private static byte[] decode(String encoded) { return Base64.getDecoder().decode(encoded); }
    String publicKey() { return encode(keys.getPublic().getEncoded()); }
    String sign(String challenge) throws GeneralSecurityException {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(keys.getPrivate());
        s.update(challenge.getBytes(StandardCharsets.UTF_8));
        return encode(s.sign());
    }
    static String verify(String key, String challenge, String signed) throws GeneralSecurityException {
        Game.require(key.length() < 256 && signed.length() < 256, "Invalid player.");
        byte[] pub = decode(key);
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initVerify(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(pub)));
        s.update(challenge.getBytes(StandardCharsets.UTF_8));
        Game.require(s.verify(decode(signed)), "Player verification failed.");
        return digest(pub);
    }

    private Game read(File f, String id) {
        if (!f.isFile() || f.length() > LIMIT) return null;
        try {
            String data = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            String json = data.substring(65);
            if (!digest(json.getBytes(StandardCharsets.UTF_8)).equals(data.substring(0,64))) return null;
            Game g = Game.JSON.fromJson(json, Game.class);
            g.validate();
            return id.equals(g.id) ? g : null;
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    synchronized Game load(String id) throws IOException {
        Game.require(id != null && id.matches(ID), "Invalid room ID.");
        File a = new File(dir, id + ".0"), b = new File(dir, id + ".1");
        Game x = read(a, id), y = read(b, id);
        if (x == null && y == null && (a.exists() || b.exists()))
            throw new IOException("This phone’s copies are unreadable. Keep them and try another player’s phone.");
        return x == null || (y != null && y.revision > x.revision) ? y : x;
    }

    void save(Game next) throws IOException { save(next, null); }

    /** A conflict can only be resolved on a new join after the user has seen both saves. */
    synchronized String save(Game next, Conflict approved) throws IOException {
        next.validate();
        String json = Game.JSON.toJson(next);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > LIMIT - 65) throw new IOException("Game save is too large.");
        Game old = load(next.id);
        File first = new File(dir, next.id + ".0"), second = new File(dir, next.id + ".1");
        Game a = read(first, next.id);
        boolean firstActive = old != null && a != null && a.revision == old.revision;
        String data = digest(bytes) + "\n" + json;
        if (old != null) {
            if (!next.includes(old) || next.offline != old.offline ||
                    (next.revision == old.revision && !json.equals(Game.JSON.toJson(old)))) {
                if (approved == null || old.offline || next.offline
                        || !old.stamp().equals(approved.local.stamp()) || !next.includes(approved.offered))
                    throw new Conflict(old, next);
                // Store an independently resumable room before replacing either slot.
                // Write the inactive slot first in case the phone stops between writes.
                Game kept = old.copy();
                kept.id = UUID.randomUUID().toString();
                save(kept);
                write(firstActive ? second : first, data);
                write(firstActive ? first : second, data);
                return kept.code();
            }
            if (next.revision == old.revision) return null;
        }
        // Always replace the other slot, including when a reconnect skipped several moves.
        write(firstActive ? second : first, data);
        return null;
    }

    static final class Conflict extends IOException {
        final Game local, offered;
        Conflict(Game local, Game offered) {
            super("This phone has a newer or separate save (#" + local.revision
                    + "). The host has #" + offered.revision + ". Both copies are intact.");
            this.local = local;
            this.offered = offered;
        }
    }

    synchronized List<Game> list(String me) throws IOException {
        List<Game> saves = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        String[] files = dir.list();
        if (files == null) return saves;
        IOException problem = null;
        for (String name : files) {
            if (!name.matches(ID + "\\.[01]")) continue;
            String id = name.substring(0,36);
            if (!ids.add(id)) continue;
            try {
                Game g = load(id);
                if (g != null && g.first(me) >= 0) saves.add(g);
            } catch (IOException e) {
                // A damaged game should not hide unrelated, usable rooms.
                problem = e;
            }
        }
        if (saves.isEmpty() && problem != null) throw problem;
        Collections.sort(saves, (a, b) -> Long.compare(b.savedAt, a.savedAt));
        return saves;
    }
}
