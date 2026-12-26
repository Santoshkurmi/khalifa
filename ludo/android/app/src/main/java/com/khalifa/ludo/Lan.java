package com.khalifa.ludo;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Android Wi-Fi room advertisement and discovery. Manual invites work without multicast. */
@SuppressWarnings("deprecation")
final class Lan {
    private static final String TYPE = "_ludo3d._tcp.";
    private final NsdManager nsd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WifiManager wifi;
    private WifiManager.MulticastLock multicast;
    private NsdManager.RegistrationListener registration;
    private NsdManager.DiscoveryListener discovery;
    private boolean resolving;
    private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
    private final Map<String, Found> found = new LinkedHashMap<>();

    static final class Found {
        final String name, id, address;
        Found(String name, String id, String address) {
            this.name = name;
            this.id = id;
            this.address = address;
        }
    }
    interface Scan { void update(List<Found> rooms); }

    Lan(Context context) {
        Context app = context.getApplicationContext();
        nsd = app.getSystemService(NsdManager.class);
        wifi = app.getSystemService(WifiManager.class);
    }

    static String address(Context context, int port) {
        try {
            ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities info = cm.getNetworkCapabilities(network);
                LinkProperties links = cm.getLinkProperties(network);
                if (links == null || info == null || !info.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                for (LinkAddress a : links.getLinkAddresses()) {
                    InetAddress ip = a.getAddress();
                    if (usable(ip)) return ip.getHostAddress() + ":" + port;
                }
            }
            // A phone hosting its own hotspot may have no upstream Wi-Fi network.
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress ip : Collections.list(n.getInetAddresses())) {
                    if (usable(ip)) return ip.getHostAddress() + ":" + port;
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static boolean usable(InetAddress ip) {
        return ip instanceof Inet4Address && Room.local(ip) && !ip.isLoopbackAddress();
    }

    private void listen() {
        if (wifi == null || multicast != null) return;
        try {
            multicast = wifi.createMulticastLock("ludo:rooms");
            multicast.setReferenceCounted(false);
            multicast.acquire();
        } catch (RuntimeException ignored) { multicast = null; }
    }

    void advertise(Game g, int port) {
        if (registration != null || nsd == null) return;
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("Ludo " + g.code());
        info.setServiceType(TYPE);
        info.setPort(port);
        info.setAttribute("room", g.id);
        registration = new NsdManager.RegistrationListener() {
            public void onServiceRegistered(NsdServiceInfo s) { }
            public void onServiceUnregistered(NsdServiceInfo s) { }
            public void onRegistrationFailed(NsdServiceInfo s, int err) { }
            public void onUnregistrationFailed(NsdServiceInfo s, int err) { }
        };
        try { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration); }
        catch (RuntimeException ignored) { registration = null; }
    }

    void scan(Scan callback) {
        if (nsd == null) return;
        listen();
        discovery = new NsdManager.DiscoveryListener() {
            public void onDiscoveryStarted(String type) { }
            public void onDiscoveryStopped(String type) { }
            public void onStartDiscoveryFailed(String type, int error) { }
            public void onStopDiscoveryFailed(String type, int error) { }
            public void onServiceFound(NsdServiceInfo service) {
                main.post(() -> {
                    if (discovery != this) return;
                    queue.add(service);
                    resolve(callback);
                });
            }
            public void onServiceLost(NsdServiceInfo service) {
                main.post(() -> {
                    if (discovery != this) return;
                    found.remove(service.getServiceName());
                    callback.update(new ArrayList<>(found.values()));
                });
            }
        };
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery); }
        catch (RuntimeException ignored) { stop(); }
    }

    // Older Android releases only allow one outstanding resolution at a time.
    private void resolve(Scan callback) {
        if (resolving || discovery == null || queue.isEmpty()) return;
        resolving = true;
        NsdManager.ResolveListener listener = new NsdManager.ResolveListener() {
            public void onResolveFailed(NsdServiceInfo s, int err) { done(null); }
            public void onServiceResolved(NsdServiceInfo s) { done(s); }
            private void done(NsdServiceInfo service) {
                main.post(() -> {
                    resolving = false;
                    if (discovery == null) return;
                    if (service != null) {
                        InetAddress ip = service.getHost();
                        if (Build.VERSION.SDK_INT >= 34) {
                            for (InetAddress addr : service.getHostAddresses()) if (usable(addr)) { ip = addr; break; }
                        }
                        byte[] room = service.getAttributes().get("room");
                        if (usable(ip) && room != null) {
                            String name = service.getServiceName();
                            found.put(name, new Found(name, new String(room, StandardCharsets.UTF_8),
                                    ip.getHostAddress() + ":" + service.getPort()));
                            callback.update(new ArrayList<>(found.values()));
                        }
                    }
                    resolve(callback);
                });
            }
        };
        try { nsd.resolveService(queue.remove(), listener); }
        catch (RuntimeException ignored) { listener.onResolveFailed(null, 0); }
    }

    void stop() {
        if (registration != null) {
            try { nsd.unregisterService(registration); } catch (RuntimeException ignored) { }
            registration = null;
        }
        if (discovery != null) {
            try { nsd.stopServiceDiscovery(discovery); } catch (RuntimeException ignored) { }
            discovery = null;
        }
        if (multicast != null && multicast.isHeld()) multicast.release();
        multicast = null;
        queue.clear();
        found.clear();
    }
}
