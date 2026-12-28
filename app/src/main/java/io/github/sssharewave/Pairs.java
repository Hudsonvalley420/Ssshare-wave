package io.github.sssharewave;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The phones this one is paired with, and the talking between them.
 *
 * Paired phones talk in short sealed messages ({@link Seal}) sent to everyone on the local network at once
 * (a "broadcast", on port 47893). Everyone can receive them; only the paired phone can open them. Four things are
 * ever said: "I agreed", "I heard you agreed", "I am sending, here is the code", and "I ended the pairing".
 *
 * The files themselves never travel this way. They go through fsend, exactly as with a typed code.
 * Everything here is read and changed on the main thread only; the network work is done on threads of its own.
 */
final class Pairs {

    interface Watcher {
        /** The list of paired phones changed. */
        void pairsChanged();

        /** The other phone is now known to hold this pairing too. */
        void paired(Pair p);

        /** The other phone was asked to confirm and never answered. The pairing was not kept. */
        void unanswered(Pair p);

        /** A paired phone is sending something and offers it to this one. Repeats about once a second while it waits. */
        void incoming(Pair from, String code, String what);
    }

    static final int PORT = 47893;
    private static final long FRESH = 60 * 60 * 1000L;   // a message written more than an hour off this clock is ignored
    private static final long ANSWER = 60 * 1000L;       // how long the agreeing phone waits to hear back

    private static Pairs main;

    static synchronized Pairs get(Context c) {
        if (main == null) main = new Pairs(c, "pairs", Fsend.deviceName());
        return main;
    }

    private final Context app;
    private final SharedPreferences store;
    private final String myName;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final List<Watcher> watchers = new ArrayList<>();
    /** Pairings held: confirmed ones, and on the agreeing side one that waits to hear back. */
    private final List<Pair> kept = new ArrayList<>();
    /** Offers this phone made that no phone has agreed to yet. Never stored. */
    private final List<Pair> offered = new ArrayList<>();
    private final Map<Pair, Runnable> asking = new HashMap<>();
    private final Set<Object> listeners = new HashSet<>();

    private volatile DatagramSocket in;
    private volatile int session;
    private DatagramSocket out;   // used on the sender thread only
    private WifiManager.MulticastLock hear;

    /** Only the test build makes a second one, to play the other phone. */
    Pairs(Context c, String storeName, String myName) {
        app = c.getApplicationContext();
        store = app.getSharedPreferences(storeName, Context.MODE_PRIVATE);
        this.myName = myName;
        long now = System.currentTimeMillis();
        for (String line : store.getStringSet("pairs", new HashSet<>())) {
            Pair p = Pair.load(line);
            if (p != null && p.confirmed && !p.over(now)) kept.add(p);
        }
        save();
    }

    void watch(Watcher w) {
        if (!watchers.contains(w)) watchers.add(w);
    }

    void unwatch(Watcher w) {
        watchers.remove(w);
    }

    /** The phones this one can send to, and take from, without a code right now. */
    List<Pair> paired() {
        forget();
        List<Pair> ok = new ArrayList<>();
        for (Pair p : kept) if (p.confirmed) ok.add(p);
        return ok;
    }

    // ---- making and ending a pairing -----------------------------------------------------------------------------

    /** A new pairing to offer. It counts for nothing until another phone has agreed to it. */
    Pair offer(int hours) {
        Pair p = Pair.create(hours, System.currentTimeMillis());
        offered.add(p);
        return p;
    }

    /** Takes back an offer nobody agreed to. */
    void withdraw(Pair p) {
        offered.remove(p);
    }

    /** The person on this phone agreed to an offer. Tell the offering phone, and keep the pairing once it answers. */
    void agree(Pair p) {
        if (p.mine != 1 || kept.contains(p) || p.over(System.currentTimeMillis())) return;
        kept.add(p);
        listen(p, true);
        long until = System.currentTimeMillis() + ANSWER;
        Runnable again = new Runnable() {
            @Override
            public void run() {
                if (p.confirmed || !kept.contains(p)) return;
                if (System.currentTimeMillis() > until) {
                    kept.remove(p);
                    asking.remove(p);
                    listen(p, false);
                    for (Watcher w : new ArrayList<>(watchers)) w.unanswered(p);
                    return;
                }
                say(p, Seal.ACCEPT, "", "");
                ui.postDelayed(this, 1000);
            }
        };
        asking.put(p, again);
        again.run();
    }

    /** Ends a pairing on this phone now, and tells the other phone so it can drop it too. */
    void unpair(Pair p) {
        if (!kept.remove(p)) return;
        stopAsking(p);
        save();
        for (int i = 0; i < 3; i++) ui.postDelayed(() -> say(p, Seal.GONE, "", ""), i * 400L);
        changed();
    }

    // ---- sending -------------------------------------------------------------------------------------------------

    /** Offers what this phone is sending to every paired phone, by passing them its one-time code. */
    void announce(String code, String what) {
        for (Pair p : paired()) say(p, Seal.CODE, code, what);
    }

    private void say(Pair p, byte type, String code, String what) {
        Seal.Msg m = new Seal.Msg();
        m.type = type;
        m.side = (byte) p.mine;
        m.time = System.currentTimeMillis();
        m.code = code;
        m.name = myName;
        m.what = what;
        byte[] packet = Seal.seal(p.lanKey(), p.tag(), m);
        sender.execute(() -> {
            try {
                if (out == null) {
                    out = new DatagramSocket();
                    out.setBroadcast(true);
                }
                for (InetAddress to : everyone()) {
                    try {
                        out.send(new DatagramPacket(packet, packet.length, to, PORT));
                    } catch (IOException ignored) {
                        // one network that cannot be reached must not stop the others
                    }
                }
            } catch (IOException ignored) {
                // no network at all right now; the next message tries again
            }
        });
    }

    /** The "everyone on this network" address of each network the phone is on. */
    private static List<InetAddress> everyone() {
        List<InetAddress> all = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses()) {
                    if (a.getBroadcast() != null && !all.contains(a.getBroadcast())) all.add(a.getBroadcast());
                }
            }
        } catch (Exception ignored) {
            // fall through to the general address below
        }
        try {
            all.add(InetAddress.getByAddress(new byte[]{-1, -1, -1, -1}));
        } catch (IOException ignored) {
            // cannot happen for a fixed address
        }
        return all;
    }

    // ---- listening -----------------------------------------------------------------------------------------------

    /**
     * Listening costs a little battery, so it only happens while someone asks for it: the screen while it is open,
     * and a pairing while it waits for its answer.
     */
    void listen(Object who, boolean on) {
        boolean was = !listeners.isEmpty();
        if (on) listeners.add(who);
        else listeners.remove(who);
        boolean is = !listeners.isEmpty();
        if (is && !was) open();
        if (!is && was) close();
    }

    private void open() {
        int mine = ++session;
        // Wi-Fi drops messages meant for "everyone" unless an app asks to hear them.
        WifiManager wifi = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
        if (wifi != null) {
            hear = wifi.createMulticastLock("ssshare-wave-pairs");
            hear.setReferenceCounted(false);
            hear.acquire();
        }
        new Thread(() -> {
            DatagramSocket s = null;
            try {
                s = new DatagramSocket(null);
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(PORT));
                in = s;
                byte[] room = new byte[1500];
                while (session == mine) {
                    DatagramPacket p = new DatagramPacket(room, room.length);
                    s.receive(p);
                    byte[] got = Arrays.copyOf(p.getData(), p.getLength());
                    ui.post(() -> heard(got));
                }
            } catch (IOException e) {
                // closed, or the port could not be opened: pairing then simply stays quiet
            } finally {
                if (s != null) s.close();
            }
        }, "pairs-listen").start();
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (session != mine) return;
                forget();
                ui.postDelayed(this, 60_000);
            }
        }, 60_000);
    }

    private void close() {
        session++;
        DatagramSocket s = in;
        in = null;
        if (s != null) s.close();
        if (hear != null && hear.isHeld()) hear.release();
        hear = null;
    }

    private void heard(byte[] packet) {
        byte[] tag = Seal.tagOf(packet, packet.length);
        if (tag == null) return;
        Pair p = null;
        for (Pair k : kept) if (k.hasTag(tag)) p = k;
        for (Pair o : offered) if (o.hasTag(tag)) p = o;
        if (p == null) return;
        Seal.Msg m = Seal.open(p.lanKey(), packet, packet.length);
        if (m == null || m.side == p.mine) return;   // not for this pairing, tampered with, or this phone's own voice
        long now = System.currentTimeMillis();
        if (Math.abs(now - m.time) > FRESH || p.over(now)) return;
        switch (m.type) {
            case Seal.ACCEPT:
                if (p.mine != 0) return;
                if (offered.remove(p)) kept.add(p);
                if (!p.confirmed) {
                    String from = Pair.clean(m.name);
                    p.name = from.isEmpty() ? "the other phone" : from;
                    p.confirmed = true;
                    save();
                    for (Watcher w : new ArrayList<>(watchers)) w.paired(p);
                    changed();
                }
                say(p, Seal.CONFIRM, "", "");
                break;
            case Seal.CONFIRM:
                if (p.mine == 1) confirm(p);
                break;
            case Seal.CODE:
                if (!kept.contains(p)) return;
                if (!p.confirmed) confirm(p);   // it could only say this if it holds the pairing
                if (!m.code.matches("[a-z]{3}-?[a-z]{4}-?[a-z]{3}")) return;
                for (Watcher w : new ArrayList<>(watchers)) w.incoming(p, m.code, Pair.clean(m.what));
                break;
            case Seal.GONE:
                offered.remove(p);
                if (kept.remove(p)) {
                    stopAsking(p);
                    save();
                    changed();
                }
                break;
            default:
                break;
        }
    }

    private void confirm(Pair p) {
        if (p.confirmed || !kept.contains(p)) return;
        p.confirmed = true;
        stopAsking(p);
        save();
        for (Watcher w : new ArrayList<>(watchers)) w.paired(p);
        changed();
    }

    private void stopAsking(Pair p) {
        Runnable r = asking.remove(p);
        if (r != null) {
            ui.removeCallbacks(r);
            listen(p, false);
        }
    }

    /** Drops every pairing whose time is up. */
    private void forget() {
        long now = System.currentTimeMillis();
        boolean any = false;
        for (Pair p : new ArrayList<>(kept)) {
            if (p.over(now)) {
                kept.remove(p);
                stopAsking(p);
                any = true;
            }
        }
        for (Pair p : new ArrayList<>(offered)) if (p.over(now)) offered.remove(p);
        if (any) {
            save();
            changed();
        }
    }

    private void save() {
        Set<String> lines = new HashSet<>();
        for (Pair p : kept) if (p.confirmed) lines.add(p.save());
        store.edit().putStringSet("pairs", lines).apply();
    }

    private void changed() {
        for (Watcher w : new ArrayList<>(watchers)) w.pairsChanged();
    }
}
