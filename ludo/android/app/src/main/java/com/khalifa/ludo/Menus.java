package com.khalifa.ludo;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class Menus {
    private final MainActivity a;
    private final LudoApp app;
    private final SharedPreferences prefs;
    private final List<Panel> dialogs = new ArrayList<>();
    private Panel block, movePicker;
    private String moveStamp;
    private String screen, key;

    Menus(MainActivity a) {
        this.a = a;
        app = a.app;
        prefs = a.getPreferences(Context.MODE_PRIVATE);
    }

    private Panel panel(String title) {
        return panel(title, null);
    }

    private Panel panel(String title, Runnable onClose) {
        Panel p = new Panel(a,title);
        dialogs.add(p);
        p.setOnDismissListener(dialog -> {
            if (onClose != null) onClose.run();
            if (!dialogs.remove(p)) return;
            if (p == movePicker) movePicker = null;
            // An invite or profile editor may have covered a lobby update.
            if (block != null && block.isShowing() && a.state != null && !a.state.saving)
                render(a.state);
        });
        return p;
    }

    void dismiss() {
        for (Panel p : new ArrayList<>(dialogs)) p.dismiss();
        dialogs.clear();
        block = movePicker = null;
        key = screen = null;
    }

    void render(Room.View view) {
        Game g = view.game;
        String mode = view.lost ? "lost" : g.lobby() ? "lobby" : !g.playing() ? "finished" :
                view.paused ? "paused" : "playing";
        String next = mode + (g == null ? "" : g.stamp()) + view.online + view.saving;
        if (next.equals(key)) return;
        if (!mode.equals(screen)) dismiss();
        else if (block != null) {
            // Keep the QR code or editor on top while other devices join.
            for (Panel p : dialogs) if (p != block && p.isShowing()) return;
            block.dismiss();
            dialogs.remove(block);
        }
        if (movePicker != null && (g == null || !g.stamp().equals(moveStamp))) movePicker.dismiss();
        screen = mode;
        key = next;
        if ("playing".equals(mode)) return;
        block = view.lost ? disconnected(view) : g.lobby() ? lobby(view)
                : g.playing() ? paused(view) : results(view);
        block.setCanceledOnTouchOutside(false);
        block.setOnCancelListener(dialog -> {
            if (a.state == null || block != dialog) return;
            key = null;
            render(a.state);
            if (a.state.lost) a.home();
            else confirmLeave();
        });
        block.show();
    }

    private String name() { return prefs.getString("name",""); }
    private String avatar() { return prefs.getString("avatar",Game.AVATARS[0]); }

    private void profile(String title, String name, String avatar, boolean remember, BiConsumer<String,String> done) {
        Panel p = panel(title);
        EditText input = p.input("Your name", name, 14);
        final int[] selected = {Math.max(0, Arrays.asList(Game.AVATARS).indexOf(avatar))};
        p.choices(Game.AVATARS,4,selected[0],i -> selected[0] = i);
        p.button("Continue",true,() -> {
            String value;
            try { value = Game.cleanName(input.getText().toString()); }
            catch (IllegalArgumentException invalid) { input.setError(invalid.getMessage()); return; }
            String icon = Game.AVATARS[selected[0]];
            if (remember) prefs.edit().putString("name",value).putString("avatar",icon).apply();
            p.dismiss();
            done.accept(value,icon);
        });
        p.show();
    }

    private void withProfile(Runnable next) {
        if (!name().isEmpty()) next.run();
        else profile("Who’s playing?", "",avatar(),true,(name, face) -> next.run());
    }

    void newGame(boolean offline) {
        withProfile(() -> {
            Panel p = panel("Choose your colour");
            p.note(avatar() + "  " + name() + (offline ? "   ·   On this phone" : "   ·   Wi-Fi host"));
            for (int i = 0; i < 4; i++) {
                int seat = i;
                p.seat(i, Game.BUDDIES[i], Game.COLORS[i],
                        new String[]{"Bunnies","Sprouts","Chicks","Cats"}[i], () -> {
                            a.connecting();
                            app.start(!offline,null).create(offline,seat,name(),avatar());
                        }, null);
            }
            p.button("Edit profile",false,() -> {
                p.dismiss();
                profile("Edit profile",name(),avatar(),true,(n,f) -> newGame(offline));
            });
            p.show();
        });
    }

    private void act(Game g, Game.Action action) {
        if (app.room != null) app.room.act(g.stamp(), action);
    }

    private Panel lobby(Room.View v) {
        Game g = v.game;
        Panel p = panel(g.offline ? "Play together" : "Room " + g.code());
        boolean mine = g.first(v.me) >= 0;
        p.note(!mine ? "Tap a colour to take a seat." : g.offline
                ? "Add a friend on this phone or play against bots."
                : "Friends can join on the same Wi-Fi or share this phone.");
        for (int i = 0; i < 4; i++) {
            int index = i;
            Game.Seat seat = g.seats[i];
            if (seat == null) {
                Runnable take = () -> {
                    if (!mine) act(g, new Game.Action("sit", index).profile(name(),avatar()));
                    else profile("Add a friend", "",Game.AVATARS[(index + 1) % 16],false,
                            (n,face) -> act(g,new Game.Action("sit",index).profile(n,face)));
                };
                p.seat(i,Game.BUDDIES[i],Game.COLORS[i],mine ? "+ Friend here" : "Sit here", take,
                        v.hosting() ? () -> act(g,new Game.Action("bot",index)) : null);
            } else {
                boolean own = g.owns(v.me,i);
                String tag = seat.bot ? "Bot" : v.missing(seat) ? "Disconnected" :
                        own ? (seat.extra ? "Here" : "You") : seat.owner.equals(v.host) ? "Host" : "Ready";
                p.seat(i, seat.avatar, seat.name, Game.COLORS[i] + "  ·  " + tag,
                        own || v.hosting() ? () -> seatOptions(v,index) : null, null);
            }
        }
        if (v.hosting()) {
            Button start = p.button(v.saving ? "Saving…" : "Start game",true,
                    () -> act(g,new Game.Action("start",0)));
            start.setEnabled(g.count() >= 2 && !v.saving);
            if (!start.isEnabled()) start.setAlpha(.56f);
            if (!g.offline) p.pair("Invite", () -> invite(v), "Leave", this::confirmLeave);
            else p.pair("How to play", this::rules, "Leave", this::confirmLeave);
        } else {
            if (mine) p.note("Ready! Waiting for the host.");
            p.pair("How to play",this::rules,"Leave",this::confirmLeave);
        }
        return p;
    }

    private void seatOptions(Room.View v, int seat) {
        Game g = v.game;
        Game.Seat s = g.seats[seat];
        Panel p = panel(s.avatar + "  " + s.name);
        if (g.owns(v.me,seat)) {
            p.button("Edit player", false, () -> {
                p.dismiss();
                profile("Edit player",s.name,s.avatar,!s.extra,
                        (n,f) -> act(g,new Game.Action("profile",seat).profile(n,f)));
            });
        }
        boolean another = false;
        for (int i = 0; i < 4; i++) if (i != seat && g.owns(v.me,i)) another = true;
        if (!v.hosting() || !g.owns(v.me,seat) || another) {
            p.button(s.bot ? "Remove bot" : g.owns(v.me,seat) ? "Leave seat" : "Remove from lobby",false,() -> {
                p.dismiss();
                act(g,new Game.Action("leave",seat));
            });
        }
        p.button("Close",false,p::dismiss);
        p.show();
    }

    private void connect(String address, String id) {
        withProfile(() -> {
            a.connecting();
            app.start(false,address).join(address,id);
        });
    }

    void join(String expected) {
        Lan scan = new Lan(a);
        Panel p = panel("Join Wi-Fi", scan::stop);
        p.note("Connect to the same Wi-Fi as the host. Choose a room or enter the address from Invite.");
        TextView status = p.text("Looking for games…",15,Panel.GOLD,true);
        LinearLayout rows = new LinearLayout(a);
        rows.setOrientation(LinearLayout.VERTICAL);
        p.add(rows,-1);
        EditText field = p.input("192.168.1.20:3001","",180);
        p.button("Join by address",true,() -> {
            String endpoint = field.getText().toString().trim();
            if (endpoint.startsWith("ludo3d://")) {
                invitation(Uri.parse(endpoint));
            } else if (endpoint.isEmpty()) field.setError("Enter the address on the host’s phone.");
            else connect(endpoint,expected);
        });
        p.button("Cancel",false,p::dismiss);
        p.show();
        scan.scan(rooms -> {
            rows.removeAllViews();
            for (Lan.Found room : rooms) {
                if (expected != null && !expected.equals(room.id)) continue;
                Button b = new Button(a);
                b.setAllCaps(false);
                b.setText(a.getString(R.string.room_address, room.name, room.address));
                b.setTextColor(Panel.LIGHT);
                b.setBackgroundResource(R.drawable.tool);
                b.setOnClickListener(v -> connect(room.address,room.id));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2);
                lp.topMargin = p.dp(6);
                rows.addView(b,lp);
            }
            status.setText(rows.getChildCount() == 0 ? "Looking for games…" : "Nearby rooms");
        });
    }

    void invitation(Uri link) {
        if (!link.isHierarchical()) return;
        String id = link.getQueryParameter("room");
        String addr = link.getQueryParameter("address");
        if (id == null || !id.matches("[a-f0-9-]{36}") || addr == null || !addr.matches("[0-9.]{7,15}:[0-9]{1,5}")) {
            a.message("Invalid Ludo invite.");
            return;
        }
        Panel p = panel("Join this game?");
        p.note("Room " + id.substring(0,6).toUpperCase(java.util.Locale.ROOT) + "  ·  " + addr);
        p.button("Join Wi-Fi",true,() -> connect(addr,id));
        p.button("Cancel",false,p::dismiss);
        p.show();
    }

    private void invite(Room.View v) {
        Panel p = panel("Invite friends");
        p.note("Open Join Wi-Fi on another phone and choose Ludo " + v.game.code() + ".");
        TextView address = p.text("Finding Wi-Fi address…",18,Panel.GOLD,true);
        ImageView image = new ImageView(a);
        image.setContentDescription("QR code to open Ludo 3D on another phone");
        p.add(image,200);
        p.button("Close",false,p::dismiss);
        p.show();
        app.disk.execute(() -> {
            String endpoint = Lan.address(a,v.port);
            Bitmap bitmap = null;
            if (endpoint != null) {
                String uri = new Uri.Builder().scheme("ludo3d").authority("join")
                        .appendQueryParameter("room",v.game.id).appendQueryParameter("address",endpoint).build().toString();
                try {
                    BitMatrix bits = new QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 440,440);
                    int[] pixels = new int[440 * 440];
                    for (int y = 0; y < 440; y++) for (int x = 0; x < 440; x++)
                        pixels[y*440+x] = bits.get(x,y) ? Color.BLACK : Color.WHITE;
                    bitmap = Bitmap.createBitmap(pixels,440,440,Bitmap.Config.ARGB_8888);
                } catch (Exception ignored) { }
            }
            Bitmap qr = bitmap;
            a.runOnUiThread(() -> {
                if (!p.isShowing()) return;
                address.setText(endpoint == null ? "Connect to Wi-Fi and reopen Invite." : endpoint + "  ·  Copy");
                if (endpoint != null) address.setOnClickListener(btn -> {
                    a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Ludo",endpoint));
                    a.message("Address copied.");
                });
                if (qr != null) image.setImageBitmap(qr);
                else image.setVisibility(View.GONE);
            });
        });
    }

    private void readSaves(Consumer<List<Game>> display) {
        app.disk.execute(() -> {
            try {
                List<Game> saves = app.store.list(app.store.owner());
                a.runOnUiThread(() -> {
                    if (!a.isDestroyed() && app.room == null) display.accept(saves);
                });
            } catch (Exception ex) {
                a.runOnUiThread(() -> a.message("Couldn’t open a saved game. Your files were kept."));
            }
        });
    }

    void checkSaves() {
        Button saved = a.findViewById(R.id.saved);
        readSaves(saves -> saved.setVisibility(saves.isEmpty() ? View.GONE : View.VISIBLE));
    }

    void saves() {
        readSaves(saves -> {
            Panel p = panel("Saved games");
            if (saves.isEmpty()) p.note("Take a seat to save a game on this phone.");
            DateFormat fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
            for (Game g : saves) {
                String type = g.offline ? "Offline" : "Wi-Fi";
                String when = fmt.format(new Date(g.savedAt));
                String title = type + "  " + g.code() + "   ·   #" + g.revision;
                p.seat(g.turn, g.offline ? "🎲" : "📡", title,
                        g.phase + "  ·  " + when, () -> restoreOptions(g), null);
            }
            p.button("Close",false,p::dismiss);
            p.show();
        });
    }

    private String progress(Game g) {
        String info = "Room " + g.code() + "   ·   Save #" + g.revision;
        if (g.playing()) {
            info += "\n" + g.seats[g.turn].name + (g.rolled ? " rolled " + g.dice + "." : " is next.");
        }
        return info;
    }

    private void restoreOptions(Game g) {
        Panel p = panel(g.offline ? "Continue offline" : "Resume this room");
        p.note(progress(g));
        List<String> names = new ArrayList<>();
        for (Game.Seat seat : g.seats) if (seat != null) names.add(seat.avatar + " " + seat.name);
        p.note(String.join("   ", names));
        if (!g.offline) p.note("Compare save numbers. Only the phone with the newest copy should host. Everyone else joins that room.");
        p.button(g.offline ? "Continue" : "Resume as host",true,() -> {
            a.connecting();
            app.start(!g.offline,null).restore(g.id);
        });
        if (!g.offline) p.button("Join the new host",false,() -> join(g.id));
        p.button("Cancel",false,p::dismiss);
        p.show();
    }

    private Panel disconnected(Room.View v) {
        Panel p = panel(v.conflict != null ? "Different saves" : v.game == null ? "Can’t connect" : "Connection lost");
        p.note(v.problem);
        boolean seated = v.game != null && v.game.first(v.me) >= 0;
        if (seated) {
            p.text(progress(v.game),16,Panel.GOLD,true);
            p.note("This copy is saved on your phone. Pick one player to host and have everyone else rejoin.");
            p.button("Resume as host",true,() -> restoreOptions(v.game));
        }
        if (app.endpoint != null) {
            String last = app.endpoint;
            String id = v.game == null ? null : v.game.id;
            if (v.conflict != null && seated) {
                p.button("Keep both & join",false,() -> {
                    Panel confirm = panel("Join their version?");
                    confirm.note(progress(v.conflict.offered));
                    confirm.note("Your save #" + v.game.revision + " will stay in Saved games under a new room code. "
                            + "You’ll continue on the host’s board. If your copy is newer, you can host it instead.");
                    confirm.button("Keep both & join",true,() -> {
                        a.connecting();
                        app.start(false,last).join(last,id,v.conflict);
                    });
                    confirm.button("Cancel",false,confirm::dismiss);
                    confirm.show();
                });
            } else p.button("Retry previous host",!seated,() -> connect(last,id));
        }
        p.button("Find a room",false,() -> join(seated ? v.game.id : null));
        p.button("Back to start",false,a::home);
        return p;
    }

    private Panel paused(Room.View v) {
        Game g = v.game;
        Panel p = panel("Game paused");
        p.text(progress(g),16,Panel.GOLD,true);
        List<String> missing = new ArrayList<>();
        for (Game.Seat s : g.seats) if (v.missing(s)) missing.add(s.name);
        if (missing.isEmpty()) p.note(g.offline ? "Saved on this phone." : "All players are connected.");
        else p.note("Waiting for " + String.join(", ",missing) + ". Their pieces and seats are saved.");
        if (v.hosting()) {
            if (!g.offline) p.button("Invite players",false,() -> invite(v));
            if (!missing.isEmpty()) p.note("If you continue now, bots cover missing players until they rejoin.");
            Button resume = p.button(v.saving ? "Saving…" : missing.isEmpty() ? "Continue game" : "Continue with bots",
                    true, () -> app.room.pause(false));
            resume.setEnabled(!v.saving);
        } else p.note("The host will continue when everyone is ready.");
        p.button("Save & exit",false,this::confirmLeave);
        return p;
    }

    private Panel results(Room.View v) {
        Game g = v.game;
        int winner = g.ranking.get(0);
        Panel p = panel(g.seats[winner].name + " wins!");
        String[] medals = {"🥇","🥈","🥉","4"};
        for (int i = 0; i < g.ranking.size(); i++) {
            int seat = g.ranking.get(i);
            Game.Seat s = g.seats[seat];
            p.seat(seat,medals[i],s.avatar + "  " + s.name,Game.COLORS[seat],null,null);
        }
        if (v.hosting()) p.button("Play again",true,() -> act(g,new Game.Action("again",0))).setEnabled(!v.saving);
        else p.note("The host can start a rematch.");
        p.button("Back to start",false,a::home);
        return p;
    }

    void moves(Game g) {
        Panel p = panel("Move " + g.dice);
        movePicker = p;
        moveStamp = g.stamp();
        for (int t : g.movable) {
            int from = g.tokens[g.turn][t];
            int to = from < 0 ? 0 : from + g.dice;
            String detail = from < 0 ? "Leave the yard" : to == Game.HOME ? "Reach home" :
                    (Game.HOME-from) + " → " + (Game.HOME-to) + " steps left";
            p.seat(g.turn,Game.BUDDIES[g.turn],"Piece " + (t+1),detail,() -> {
                p.dismiss();
                a.play(g.stamp(),"move",t);
            },null);
        }
        p.button("Cancel",false,p::dismiss);
        p.show();
    }

    private void confirmLeave() {
        Room.View v = a.state;
        if (v == null || v.lost) { a.home(); return; }
        Panel p = panel(v.game.playing() ? "Save & exit?" : "Leave room?");
        if (v.game.first(v.me) >= 0) p.note(progress(v.game));
        if (v.hosting() && !v.game.offline) p.note("Closing the room pauses play on every phone. A player can resume from Saved games.");
        else if (v.game.playing()) p.note("You can return to this game later.");
        if (v.saving) p.note("Some phones are still saving. Wait to make sure everyone has this turn.");
        p.button("Stay",true,p::dismiss);
        p.button("Exit to start",false,a::home);
        p.show();
    }

    void menu() {
        if (app.room == null) {
            Panel p = panel("Ludo 3D");
            p.button(name().isEmpty() ? "Set your name" : avatar() + "  " + name() + "   ·   Edit",false,
                    () -> profile("Your profile",name(),avatar(),true,(n,f) -> p.dismiss()));
            p.button("Saved games",false,this::saves);
            p.button("Explore board",false,a::explore);
            p.button("How to play",false,this::rules);
            p.button("Close",false,p::dismiss);
            p.show();
            return;
        }
        Room.View v = a.state;
        if (v == null || v.lost) { a.home(); return; }
        Game g = v.game;
        Panel p = panel(g.offline ? "On this phone" : "Room " + g.code());
        p.note(v.saving ? "Waiting for phone saves…" : "Save #" + g.revision + "   ·   " +
                (v.savedPhones() == 1 ? "Saved on 1 phone" : "Saved on " + v.savedPhones() + " phones"));
        if (g.playing()) {
            if (v.away.contains(v.me)) p.button("I’m back",true,() -> { app.room.here(); p.dismiss(); });
            if (!g.offline) p.choices(Game.EMOTES,4,-1,i -> {
                Room.Signal s = new Room.Signal();
                s.kind = "emote";
                s.emoji = Game.EMOTES[i];
                app.room.signal(s);
                p.dismiss();
            });
            if (v.hosting()) p.button("Pause game",true,() -> { app.room.pause(true); p.dismiss(); });
            p.pair("Recent turns", () -> history(g), "How to play", this::rules);
        }
        if (v.hosting() && !g.offline) p.button("Invite",false,() -> invite(v));
        p.button("Save & exit",false,this::confirmLeave);
        if (g.playing() && v.hosting()) p.button("End match",false,() -> {
            Panel confirm = panel("End this match?");
            confirm.note("This sends everyone back to the lobby and replaces the in-progress save. Choose Save & exit to keep the current board.");
            confirm.button("Keep playing",true,confirm::dismiss);
            confirm.button("End and reset",false,() -> {
                Room.View now = a.state;
                if (now != null && !now.lost && now.game.id.equals(g.id))
                    act(now.game,new Game.Action("reset",0));
                confirm.dismiss();
            });
            confirm.show();
        });
        p.button("Close",false,p::dismiss);
        p.show();
    }

    private void history(Game g) {
        Panel p = panel("Recent turns");
        for (String text : g.log) p.note(text);
        p.button("Close",false,p::dismiss);
        p.show();
    }

    private void rules() {
        Panel p = panel("How to play");
        p.note("Roll a six to leave the yard. Drag the die or tap Roll dice. Tap a glowing character, drag it to its target, or choose Move.");
        p.note("Land on an opponent to send them back. Stars and starting squares are safe.");
        p.note("A six, a capture or reaching home earns another roll. Three sixes in a row end your turn. You need an exact roll to finish.");
        p.note("Get all four pieces home first to win. Remaining players keep playing for the other places.");
        p.note("On Wi-Fi, autoplay takes over after 30 seconds. If all choices are equivalent, one piece moves after four seconds.");
        p.note("Tap a character to say hello. Drag the board to rotate and pinch to zoom.");
        p.button("Got it",true,p::dismiss);
        p.show();
    }
}
