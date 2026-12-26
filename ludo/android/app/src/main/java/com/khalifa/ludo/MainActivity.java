package com.khalifa.ludo;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class MainActivity extends Activity implements Room.Listener {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String PAGE = "https://" + HOST + "/index.html";

    LudoApp app;
    Room.View state;
    private Menus menus;
    private WebView board;
    private ImageButton light, sound, camera;
    private Button open, roll;
    private TextView hint;
    private boolean ready, exploring, top, night, muted, visible;
    private String rendered, submitted;
    private Game sent;
    private Uri invite;
    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            updateTurn();
            hint.postDelayed(this, 400);
        }
    };

    @Override protected void onCreate(Bundle previous) {
        super.onCreate(previous);
        setContentView(R.layout.activity_main);
        app = (LudoApp) getApplication();
        menus = new Menus(this);
        board = findViewById(R.id.board);
        hint = findViewById(R.id.hint);
        open = findViewById(R.id.open);
        roll = findViewById(R.id.roll);
        camera = findViewById(R.id.camera);
        light = findViewById(R.id.light);
        sound = findViewById(R.id.sound);
        if (previous != null) {
            exploring = app.room == null && previous.getBoolean("exploring");
            top = previous.getBoolean("top");
        } else invite = getIntent().getData();
        open.setOnClickListener(v -> {
            if (!ready) loadBoard();
            else menus.newGame(false);
        });
        findViewById(R.id.join).setOnClickListener(v -> menus.join(null));
        findViewById(R.id.local).setOnClickListener(v -> menus.newGame(true));
        findViewById(R.id.saved).setOnClickListener(v -> menus.saves());
        findViewById(R.id.back).setOnClickListener(v -> goBack());
        findViewById(R.id.menu).setOnClickListener(v -> menus.menu());
        roll.setOnClickListener(v -> {
            if (exploring) send("roll()");
            else if (canPlay()) {
                if (state.game.rolled) menus.moves(state.game);
                else play(state.game.stamp(), "roll", 0);
            }
        });
        findViewById(R.id.reset).setOnClickListener(v -> setCamera(false));
        camera.setOnClickListener(v -> setCamera(!top));
        light.setOnClickListener(v -> setNight(!night));
        sound.setOnClickListener(v -> setMuted(!muted));
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
        }
        configureBoard();
        loadBoard();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        invite = intent.getData();
        checkInvite();
    }

    private void checkInvite() {
        if (invite == null || !ready) return;
        Uri link = invite;
        invite = null;
        if (!"ludo3d".equals(link.getScheme()) || !"join".equals(link.getHost())) return;
        if (app.room != null) { message("Leave the current room before joining another."); return; }
        if (link.toString().length() < 180) menus.invitation(link);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureBoard() {
        WebSettings settings = board.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        // The WebView only has local assets. WebSockets run in the Java room.
        board.addJavascriptInterface(new Controls(), "Phone");
        board.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String path = uri.getPath();
                if ("https".equals(uri.getScheme()) && HOST.equals(uri.getAuthority())
                        && path != null && path.startsWith("/") && !path.contains("..")) {
                    String type = path.endsWith(".js") ? "application/javascript" : "text/html";
                    try { return new WebResourceResponse(type, "UTF-8", getAssets().open(path.substring(1))); }
                    catch (IOException ignored) { }
                }
                return new WebResourceResponse("text/plain", "UTF-8", null);
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (!PAGE.equals(url)) return;
                view.evaluateJavascript("Boolean(window.ludo)", value -> {
                    if (isDestroyed()) return;
                    ready = "true".equals(value);
                    light.setEnabled(ready);
                    sound.setEnabled(ready);
                    findViewById(R.id.menu).setEnabled(ready);
                    open.setText(ready ? R.string.host : R.string.retry);
                    findViewById(R.id.options).setVisibility(ready ? View.VISIBLE : View.GONE);
                    if (!ready) {
                        hint.setText(R.string.failed);
                        findViewById(R.id.home).setVisibility(View.VISIBLE);
                        return;
                    }
                    setNight(getPreferences(MODE_PRIVATE).getBoolean("night", false));
                    setMuted(getPreferences(MODE_PRIVATE).getBoolean("muted", false));
                    app.screen = MainActivity.this;
                    if (app.latest != null) changed(app.latest);
                    else if (app.room != null) connecting();
                    else if (exploring) {
                        boolean overhead = top;
                        explore();
                        if (overhead) setCamera(true);
                    } else home();
                    checkInvite();
                });
            }
        });
    }

    private final class Controls {
        @JavascriptInterface public void play(String stamp, String action, int token) {
            runOnUiThread(() -> MainActivity.this.play(stamp, action, token));
        }
        @JavascriptInterface public void rendered(String stamp) {
            runOnUiThread(() -> {
                if (state != null && state.game != null && state.game.stamp().equals(stamp)) {
                    rendered = stamp;
                    updateTurn();
                }
            });
        }
        @JavascriptInterface public void poke(String json) {
            if (json == null || json.length() > 350) return;
            runOnUiThread(() -> {
                if (app.room == null || isDestroyed() || state == null || state.lost) return;
                try {
                    Room.Signal s = Game.JSON.fromJson(json, Room.Signal.class);
                    if (s != null && "poke".equals(s.kind)) app.room.signal(s);
                } catch (RuntimeException ignored) { }
            });
        }
    }

    private void loadBoard() {
        ready = false;
        light.setEnabled(false);
        sound.setEnabled(false);
        findViewById(R.id.menu).setEnabled(false);
        findViewById(R.id.home).setVisibility(View.INVISIBLE);
        hint.setText(R.string.loading);
        board.loadUrl(PAGE);
    }

    private void send(String command) {
        if (ready && !isDestroyed()) board.evaluateJavascript("window.ludo." + command, null);
    }

    private void layout(boolean home, boolean controls) {
        findViewById(R.id.logo).setVisibility(home ? View.VISIBLE : View.GONE);
        findViewById(R.id.home).setVisibility(home ? View.VISIBLE : View.GONE);
        findViewById(R.id.back).setVisibility(home ? View.GONE : View.VISIBLE);
        findViewById(R.id.controls).setVisibility(controls ? View.VISIBLE : View.GONE);
        hint.setVisibility(home ? View.GONE : View.VISIBLE);
        if (controls || app.room != null) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void home() {
        menus.dismiss();
        app.leave();
        state = null;
        sent = null;
        rendered = submitted = null;
        exploring = false;
        layout(true, false);
        cameraIcon(false);
        send("showBoard(false)");
        menus.checkSaves();
    }

    void connecting() {
        menus.dismiss();
        state = null;
        sent = null;
        rendered = submitted = null;
        exploring = false;
        layout(false, false);
        hint.setText(R.string.connecting);
        cameraIcon(false);
        send("showBoard(false)");
    }

    void explore() {
        menus.dismiss();
        exploring = true;
        layout(false, true);
        hint.setText(R.string.hint);
        roll.setText(R.string.roll);
        roll.setEnabled(true);
        roll.setAlpha(1f);
        cameraIcon(false);
        send("showBoard(true)");
    }

    @Override public void changed(Room.View v) {
        if (isDestroyed() || app.room == null) return;
        state = v;
        Game g = v.game;
        if (g == null) {
            layout(false, false);
            hint.setText(R.string.disconnected);
            menus.render(v);
            return;
        }
        // Do not reveal a new roll or move until the connected players have
        // saved it. A lost connection still exposes its own last durable copy.
        if (v.saving && !v.lost) {
            send("freeze()");
            roll.setEnabled(false);
            hint.setText(R.string.saving);
            return;
        }
        boolean table = !g.lobby();
        layout(false, table);
        // If a save failed, the room can resume on the same turn and stamp.
        if (v.paused || v.lost || !g.stamp().equals(submitted)) submitted = null;
        if (table) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("game", g);
            data.put("me", v.me);
            data.put("online", v.online);
            data.put("away", v.away);
            data.put("top", top);
            data.put("enabled", !v.lost && !v.paused && !v.saving && g.playing());
            data.put("animate", sent != null && sent.id.equals(g.id) && sent.revision + 1 == g.revision && !v.lost);
            if (sent != null && g.revision != sent.revision && v.mine() && g.playing() && !g.rolled) {
                board.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            }
            sent = g;
            send("match(" + Game.JSON.toJson(data) + ")");
        } else {
            hint.setText("");
            if (sent != null) {
                sent = null;
                cameraIcon(false);
                send("showBoard(false)");
            }
        }
        updateTurn();
        menus.render(v);
    }

    private boolean canPlay() {
        return state != null && state.game != null && state.game.playing() && !state.lost
                && !state.saving && !state.paused && state.mine() && submitted == null
                && state.game.stamp().equals(rendered);
    }

    void play(String stamp, String action, int token) {
        if (isDestroyed() || !canPlay() || !state.game.stamp().equals(stamp)) return;
        if (!"roll".equals(action) && !"move".equals(action)) return;
        submitted = stamp;
        board.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        updateTurn();
        app.room.act(stamp, new Game.Action(action, token));
    }

    private void updateTurn() {
        if (state == null || state.game == null || !state.game.playing()) return;
        if (state.saving && !state.lost) {
            hint.setText(R.string.saving);
            roll.setEnabled(false);
            return;
        }
        Game g = state.game;
        Game.Seat s = g.seats[g.turn];
        boolean active = canPlay() && (!g.rolled || !g.movable.isEmpty());
        boolean auto = s.bot || state.missing(s) || state.away.contains(s.owner);
        String status;
        if (state.lost || state.paused) status = "Paused  ·  Save #" + g.revision;
        else if (!g.stamp().equals(rendered) || submitted != null) status = s.name + "  ·  " + Game.COLORS[g.turn];
        else if (g.rolled && g.movable.isEmpty()) status = g.sixes == 3 ? "Three sixes! Turn lost." : "No moves. Passing…";
        else if (state.mine()) status = s.name + (g.rolled ? "  ·  Tap a glowing piece" : "  ·  Your turn");
        else status = s.name + (auto ? "  ·  Autoplay" : g.rolled ? " is choosing…" : " is rolling…");
        if (state.deadline > 0 && !state.paused && !state.lost) {
            long seconds = Math.max(0, (state.deadline - System.currentTimeMillis() + 999) / 1000);
            status += "  ·  " + Math.min(seconds,30) + "s";
        }
        hint.setText(status);
        roll.setEnabled(active);
        roll.setAlpha(active ? 1f : .82f);
        roll.setText(g.rolled ? (active ? "Move " : "Roll  ") + g.dice : active ? "Roll dice" : "Waiting");
    }

    @Override public void message(String text) {
        if (isDestroyed()) return;
        submitted = null;
        send("retry()");
        Toast.makeText(this,text,Toast.LENGTH_LONG).show();
    }
    @Override public void signal(Room.Signal s) { send("signal(" + Game.JSON.toJson(s) + ")"); }

    private void cameraIcon(boolean overhead) {
        top = overhead;
        camera.setImageResource(top ? R.drawable.ic_cube : R.drawable.ic_grid);
        camera.setContentDescription(getString(top ? R.string.angle : R.string.top));
    }
    private void setCamera(boolean overhead) {
        cameraIcon(overhead);
        send("view(" + top + ")");
    }
    private void setNight(boolean on) {
        night = on;
        light.setImageResource(on ? R.drawable.ic_sun : R.drawable.ic_moon);
        light.setContentDescription(getString(on ? R.string.day : R.string.night));
        getPreferences(MODE_PRIVATE).edit().putBoolean("night", on).apply();
        send("night(" + on + ")");
    }
    private void setMuted(boolean on) {
        muted = on;
        sound.setImageResource(on ? R.drawable.ic_mute : R.drawable.ic_sound);
        sound.setContentDescription(getString(on ? R.string.unmute : R.string.mute));
        getPreferences(MODE_PRIVATE).edit().putBoolean("muted", on).apply();
        send("mute(" + on + ")");
    }

    private void goBack() {
        if (exploring) home();
        else if (app.room != null && state != null) menus.menu();
        else if (app.room != null) home();
        else finish();
    }

    @Override
    // API 26–32 only. Android 13+ uses the dispatcher registered in onCreate.
    @SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation")
    public void onBackPressed() { goBack(); }

    @Override protected void onSaveInstanceState(Bundle bundle) {
        super.onSaveInstanceState(bundle);
        bundle.putBoolean("exploring", exploring);
        bundle.putBoolean("top", top);
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        board.onResume();
        clock.run();
        if (app.room != null && state != null && state.away.contains(state.me)) app.room.here();
    }

    @Override protected void onPause() {
        visible = false;
        hint.removeCallbacks(clock);
        board.onPause();
        if (state != null && state.game != null && state.game.offline && state.game.playing()
                && app.room != null && !state.paused) app.room.pause(true);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (app.screen == this) app.screen = null;
        menus.dismiss();
        ((ViewGroup)board.getParent()).removeView(board);
        board.removeJavascriptInterface("Phone");
        board.destroy();
        super.onDestroy();
    }
}
