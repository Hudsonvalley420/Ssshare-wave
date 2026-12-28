package io.github.sssharewave;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The one transfer the app can have going, and everything there is to show about it.
 *
 * It belongs to the app, not to the screen: the screen can be closed and opened again while a transfer runs, and
 * finds the same state here. {@link TransferService} keeps Android from stopping the app while phase is WORKING.
 * Everything here is read and changed on the main thread only.
 */
final class Transfer implements Pairs.Watcher {

    enum Phase {IDLE, WORKING, DONE, FAILED}

    interface Watcher {
        void changed();
    }

    private static final Transfer IT = new Transfer();

    static Transfer get() {
        return IT;
    }

    // ---- what the screen and the notification show ---------------------------------------------------------------

    Phase phase = Phase.IDLE;
    boolean sending;
    /** The headline: "Waiting for the other device", "Sending…", "Received 2 files". */
    String title = "";
    /** The code to type on the other device, while this side waits for it. Empty otherwise. */
    String code = "";
    /** A line or two under the headline. When {@link #note} is set, it is a note that was received. */
    String detail = "";
    boolean note;
    /** Sizes, speeds and the like. */
    String amount = "";
    boolean bar;
    long bytes, total;
    boolean stoppable;
    /** What fsend printed for people, newest last. */
    final ArrayDeque<String> said = new ArrayDeque<>();
    /** A yes-or-no question under the headline, such as whether to agree to a pairing. Null when there is none. */
    Ask ask;
    /** A paired phone is sending something right now and offers it to this one. All empty when none is. */
    String offerFrom = "", offerWhat = "", offerCode = "";

    static final class Ask {
        final String yes, no;
        final Runnable onYes, onNo;

        Ask(String yes, String no, Runnable onYes, Runnable onNo) {
            this.yes = yes;
            this.no = no;
            this.onYes = onYes;
            this.onNo = onNo;
        }
    }

    // ---- inner workings ------------------------------------------------------------------------------------------

    private final Handler main = new Handler(Looper.getMainLooper());
    /** Copying in, copying out and clearing up, one after the other, so a clear-up can never eat a new transfer's files. */
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final List<Watcher> watchers = new ArrayList<>();
    private Context app;
    private Fsend.Run run;
    private boolean local;
    private long outgoingBytes;
    private File incoming;
    private JSONObject done;
    private String lastSaid = "";

    // pairing
    private Pairs pairs;
    /** The offer this phone is sending out, from the moment Pair is pressed until the other phone has agreed. */
    private Pair offering;
    /** True once the offer has reached the other phone and this one waits for it to agree. */
    private boolean awaiting;
    /** The offer the person on this phone just agreed to, until the offering phone has answered. */
    private Pair agreed;
    /** The code being passed to paired phones while this phone waits for a receiver. Null when none is. */
    private String announcing;
    /** An offered send the person here said "not now" to. It is not shown again. */
    private String refused = "";
    private long offerSeen;
    private final Runnable timeUp = () -> {
        if (!awaiting) return;
        endAwait();
        fail("Not paired", "The other phone did not agree in time. Both phones need to be on the same Wi-Fi.");
    };

    private Transfer() {
    }

    /** Connects the transfer to the paired phones. Safe to call any number of times. */
    void attach(Context c) {
        app = c.getApplicationContext();
        if (pairs == null) {
            pairs = Pairs.get(app);
            pairs.watch(this);
        }
    }

    void watch(Watcher w) {
        if (!watchers.contains(w)) watchers.add(w);
    }

    void unwatch(Watcher w) {
        watchers.remove(w);
    }

    private void changed() {
        for (Watcher w : new ArrayList<>(watchers)) w.changed();
    }

    boolean working() {
        return phase == Phase.WORKING;
    }

    // ---- sending -------------------------------------------------------------------------------------------------

    /** Sends the documents behind these addresses, all under one code. */
    boolean sendFiles(Context c, List<Uri> what, boolean sameNetworkOnly) {
        if (working() || what.isEmpty()) return false;
        begin(c, true, sameNetworkOnly, what.size() == 1 ? "Getting the file ready…" : "Getting " + what.size() + " files ready…");
        files.execute(() -> {
            // fsend reads real files, and a picked or shared document is not one, so make private copies first.
            List<File> ready = new ArrayList<>();
            String problem = null;
            long size = 0;
            try {
                File dir = new File(app.getCacheDir(), "outgoing");
                wipe(dir);
                dir.mkdirs();
                for (Uri uri : what) {
                    File to = free(dir, nameOf(uri));
                    try (InputStream in = app.getContentResolver().openInputStream(uri);
                         OutputStream out = new FileOutputStream(to)) {
                        if (in == null) throw new IOException("the file could not be opened");
                        Saver.pour(in, out);
                    }
                    size += to.length();
                    ready.add(to);
                }
            } catch (Exception e) {
                problem = String.valueOf(e.getMessage());
            }
            String why = problem;
            long bytesReady = size;
            main.post(() -> {
                if (why != null) {
                    fail(what.size() == 1 ? "Could not read that file" : "Could not read those files", why);
                    return;
                }
                outgoingBytes = bytesReady;
                amount = ready.size() == 1 ? ready.get(0).getName() + ", " + size(bytesReady)
                        : ready.size() + " files, " + size(bytesReady);
                title = "Starting…";
                changed();
                launch(Fsend.toSend(ready, local), null);
            });
        });
        return true;
    }

    /** Sends a piece of text, such as a link shared from a browser. The other side shows it instead of saving a file. */
    boolean sendText(Context c, String text, boolean sameNetworkOnly) {
        if (working() || text == null || text.trim().isEmpty()) return false;
        begin(c, true, sameNetworkOnly, "Starting…");
        // A command line only holds so much. Longer text travels as a small file instead.
        if (text.length() > 30_000) {
            try {
                File dir = new File(app.getCacheDir(), "outgoing");
                wipe(dir);
                dir.mkdirs();
                File f = new File(dir, "note.txt");
                Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
                outgoingBytes = f.length();
                amount = "note.txt, " + size(f.length());
                launch(Fsend.toSend(f, local), null);
            } catch (IOException e) {
                fail("Could not prepare that text", String.valueOf(e.getMessage()));
            }
            return true;
        }
        amount = "A note, " + text.length() + (text.length() == 1 ? " character" : " characters");
        launch(Fsend.toSendText(text, local), null);
        return true;
    }

    // ---- pairing --------------------------------------------------------------------------------------------------

    /**
     * Offers to pair with another phone. The offer is a small file holding a fresh long key; it goes through fsend
     * like any file, with a code typed once on the other phone. The other phone's owner is then asked to agree.
     */
    boolean pair(Context c, int hours, boolean sameNetworkOnly) {
        if (working() || !Pair.allowed(hours)) return false;
        begin(c, true, sameNetworkOnly, "Starting…");
        Pair mine = pairs.offer(hours);
        offering = mine;
        amount = "Pairing for " + Pair.span(hours);
        files.execute(() -> {
            File f = null;
            try {
                File dir = new File(app.getCacheDir(), "outgoing");
                wipe(dir);
                dir.mkdirs();
                f = new File(dir, Pair.FILE);
                Files.write(f.toPath(), mine.offer(Fsend.deviceName()).getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                f = null;
            }
            File ready = f;
            main.post(() -> {
                if (offering != mine) return;   // stopped meanwhile
                if (ready == null) {
                    pairs.withdraw(mine);
                    offering = null;
                    fail("Could not start pairing", "The phone's storage could not be written.");
                    return;
                }
                launch(Fsend.toSend(ready, local), null);
            });
        });
        return true;
    }

    /** The offer has reached the other phone. Wait, for a while, for its owner to agree. */
    private void await() {
        awaiting = true;
        bar = false;
        amount = "";
        title = "Waiting for the other phone to agree…";
        detail = "It is asking its owner now.";
        stoppable = true;
        pairs.listen(this, true);
        main.postDelayed(timeUp, 90_000);
        sweep();
        changed();
    }

    private void endAwait() {
        awaiting = false;
        main.removeCallbacks(timeUp);
        pairs.listen(this, false);
        if (offering != null) pairs.withdraw(offering);
        offering = null;
    }

    /** If all that arrived is one pairing offer, this is it. Anything else is an ordinary transfer. */
    private static Pair offerIn(File dir) {
        File[] all = dir == null ? null : dir.listFiles();
        if (all == null || all.length != 1) return null;
        File f = all[0];
        if (!f.isFile() || Files.isSymbolicLink(f.toPath()) || !f.getName().equals(Pair.FILE) || f.length() > 2000) return null;
        try {
            return Pair.accept(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), System.currentTimeMillis());
        } catch (IOException e) {
            return null;
        }
    }

    private static String until(Pair p) {
        return "Until " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(p.expires))
                + ". Either phone can now send to the other without a code, while both are on the same Wi-Fi.";
    }

    @Override
    public void paired(Pair p) {
        if (awaiting && p == offering) {
            offering = null;   // it is a pairing now, not an offer to take back
            endAwait();
            finish(Phase.DONE, "Paired with " + p.name, until(p), false);
        } else if (p == agreed) {
            agreed = null;
            finish(Phase.DONE, "Paired with " + p.name, until(p), false);
        } else {
            changed();
        }
    }

    @Override
    public void unanswered(Pair p) {
        if (p != agreed) return;
        agreed = null;
        finish(Phase.FAILED, "Not paired", "The other phone could not be reached. Both phones need to be on the same Wi-Fi.", false);
    }

    @Override
    public void pairsChanged() {
        changed();
    }

    /** A paired phone is sending and offers it here. It says so about once a second for as long as it waits. */
    @Override
    public void incoming(Pair from, String theirCode, String what) {
        if (working() || theirCode.equals(refused)) return;
        offerSeen = System.currentTimeMillis();
        boolean fresh = !theirCode.equals(offerCode);
        offerFrom = from.name;
        offerWhat = what;
        offerCode = theirCode;
        if (!fresh) return;
        changed();
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!theirCode.equals(offerCode)) return;
                // It went quiet: the sender stopped, or someone else took it.
                if (System.currentTimeMillis() - offerSeen > 4000) {
                    offerFrom = offerWhat = offerCode = "";
                    changed();
                    return;
                }
                main.postDelayed(this, 1000);
            }
        }, 1000);
    }

    /** The person here wants what the paired phone is offering. */
    boolean takeOffered(Context c, boolean sameNetworkOnly) {
        String theirs = offerCode;
        if (theirs.isEmpty() || working()) return false;
        return receive(c, theirs, sameNetworkOnly);
    }

    void refuseOffered() {
        refused = offerCode;
        offerFrom = offerWhat = offerCode = "";
        changed();
    }

    private String pairedNames() {
        StringBuilder b = new StringBuilder();
        for (Pair p : pairs.paired()) b.append(b.length() == 0 ? "" : ", ").append(p.name);
        return b.toString();
    }

    private void announce(String theCode) {
        announcing = theCode;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!theCode.equals(announcing)) return;
                pairs.announce(theCode, amount);
                main.postDelayed(this, 800);
            }
        });
    }

    // ---- receiving -----------------------------------------------------------------------------------------------

    boolean receive(Context c, String theCode, boolean sameNetworkOnly) {
        if (working() || theCode == null || theCode.trim().isEmpty()) return false;
        begin(c, false, sameNetworkOnly, "Looking for the sender…");
        incoming = new File(new File(app.getFilesDir(), "incoming"), String.valueOf(System.currentTimeMillis()));
        incoming.mkdirs();
        launch(Fsend.toReceive(incoming, local), theCode.trim());
        return true;
    }

    void stop() {
        if (awaiting) {
            endAwait();
            finish(Phase.DONE, "Stopped", "", true);
            return;
        }
        if (run == null || !working()) return;
        announcing = null;
        run.stop();
        title = "Stopping…";
        stoppable = false;
        changed();
    }

    // ---- one run of fsend ----------------------------------------------------------------------------------------

    private void begin(Context c, boolean send, boolean sameNetworkOnly, String headline) {
        attach(c);
        phase = Phase.WORKING;
        ask = null;
        offering = agreed = null;
        awaiting = false;
        announcing = null;
        offerFrom = offerWhat = offerCode = "";
        sending = send;
        local = sameNetworkOnly;
        title = headline;
        code = detail = amount = lastSaid = "";
        note = bar = stoppable = false;
        bytes = total = outgoingBytes = 0;
        done = null;
        incoming = null;
        said.clear();
        TransferService.start(app);   // from here on Android must not put the app to sleep
        changed();
    }

    private void launch(List<String> args, String theCode) {
        try {
            run = Fsend.start(app, args, theCode, new Fsend.Watcher() {
                @Override
                public void event(JSONObject e) {
                    onEvent(e);
                }

                @Override
                public void said(String s) {
                    say(s);
                    changed();
                }

                @Override
                public void ended(int exit) {
                    onEnded(exit);
                }
            });
            stoppable = true;
            changed();
        } catch (Exception e) {
            fail("fsend could not start", String.valueOf(e.getMessage()));
        }
    }

    private void onEvent(JSONObject e) {
        boolean live = run != null && !run.wasStopped();
        switch (e.optString("event")) {
            case "code":
                code = e.optString("code");
                say("code: " + code);
                if (offering != null) {
                    title = "Type this code on the other phone";
                    detail = "It pairs the two phones for " + Pair.span(offering.hours) + ". The other phone asks its owner to agree.";
                    break;
                }
                title = "Waiting for the other device";
                detail = "On the other device, type this code into Ssshare-wave, or run:\nfsend " + (local ? "--local " : "") + code;
                String friends = pairedNames();
                if (!friends.isEmpty()) {
                    detail += "\n\nPaired phones need no code. On " + friends + ", open Ssshare-wave and tap Receive it.";
                    announce(code);   // pass the code to them, sealed
                }
                break;
            case "peer": {
                String route = e.optString("route");
                title = "Connected to " + e.optString("name", "the other device");
                code = "";
                announcing = null;
                detail = way(route);
                say("peer: " + e.optString("name") + (route.isEmpty() ? "" : " (" + route + ")"));
                break;
            }
            case "accepted":
                if (live) title = sending ? "Sending…" : "Receiving…";
                break;
            case "retry":
                if (live) title = "Connection dropped. Trying again (" + e.optInt("attempt") + " of " + e.optInt("of") + ")";
                break;
            case "progress":
                if (offering != null) break;   // the offer is a few bytes; its size means nothing to the person
                bytes = e.optLong("bytes");
                total = e.optLong("total", -1);
                bar = true;
                if (live) title = sending ? "Sending…" : "Receiving…";
                amount = total > 0 ? size(bytes) + " of " + size(total) : size(bytes);
                break;
            case "done":
                done = e;
                say("done: " + e);
                break;
            default:
                say(e.toString());
        }
        changed();
    }

    private void onEnded(int exit) {
        boolean stopped = run != null && run.wasStopped();
        run = null;
        stoppable = false;
        code = "";
        announcing = null;
        boolean ok = exit == 0 && done != null && done.optBoolean("ok");
        say("fsend ended, exit " + exit);

        if (!ok && offering != null) {
            pairs.withdraw(offering);
            offering = null;
        }
        if (!ok) {
            if (stopped) {
                finish(Phase.DONE, "Stopped", "", true);
            } else {
                String error = done == null ? "" : done.optString("error");
                fail("Did not finish" + (error.isEmpty() ? "" : " (" + error + ")"), lastSaid);
            }
            return;
        }
        String took = done.has("duration_ms") ? " in " + time(done.optLong("duration_ms")) : "";
        String way = way(done.optString("route"));
        if (sending && offering != null) {
            if (offering.confirmed) {
                // The other phone agreed before fsend had finished tidying up here.
                Pair p = offering;
                offering = null;
                bar = false;
                amount = "";
                finish(Phase.DONE, "Paired with " + p.name, until(p), true);
            } else {
                await();
            }
            return;
        }
        bar = true;
        bytes = total = 1;
        if (sending) {
            amount = size(done.optLong("bytes_total", outgoingBytes)) + took;
            finish(Phase.DONE, "Sent", way, true);
            return;
        }
        String text = done.optString("text", "");
        if (!text.isEmpty()) {
            note = true;
            amount = way;
            finish(Phase.DONE, "Note received", text, true);
            return;
        }
        Pair offer = offerIn(incoming);
        if (offer != null) {
            bar = false;
            amount = "";
            ask = new Ask("Pair", "No thanks", () -> {
                ask = null;
                agreed = offer;
                title = "Pairing…";
                detail = "Telling " + offer.name + ".";
                pairs.agree(offer);
                changed();
            }, () -> {
                ask = null;
                title = "Not paired";
                detail = "The offer was turned down. Nothing was kept.";
                changed();
            });
            finish(Phase.DONE, "Pairing offer", offer.name + " offers to stay paired for " + Pair.span(offer.hours)
                    + ". Until then, either phone could send to the other without a code, while both are on the same Wi-Fi.", true);
            return;
        }
        title = "Saving to Downloads…";
        changed();
        File from = incoming;
        files.execute(() -> {
            List<String> names = new ArrayList<>();
            String problem = null;
            try {
                Saver.publish(app, from, from, names);
            } catch (Exception e) {
                problem = String.valueOf(e.getMessage());
            }
            String why = problem;
            main.post(() -> {
                if (why != null) {
                    // The received files stay where they are, so nothing that arrived is lost.
                    bar = false;
                    finish(Phase.FAILED, "Received, but could not save to Downloads", why, false);
                    return;
                }
                StringBuilder where = new StringBuilder("Saved in Downloads, folder " + Saver.FOLDER + ":");
                for (int i = 0; i < names.size() && i < 6; i++) where.append("\n").append(names.get(i));
                if (names.size() > 6) where.append("\nand ").append(names.size() - 6).append(" more");
                amount = size(done.optLong("bytes_total")) + took + (way.isEmpty() ? "" : ". " + way);
                say("saved: Download/" + Saver.FOLDER + " (" + names.size() + ")");
                finish(Phase.DONE, names.size() == 1 ? "Received 1 file" : "Received " + names.size() + " files",
                        where.toString(), true);
            });
        });
    }

    private void fail(String headline, String why) {
        bar = false;
        finish(Phase.FAILED, headline, why == null ? "" : why, true);
    }

    private void finish(Phase how, String headline, String under, boolean tidy) {
        phase = how;
        title = headline;
        detail = under;
        stoppable = false;
        if (tidy) sweep();
        changed();
    }

    private void say(String s) {
        if (s == null || s.isEmpty()) return;
        lastSaid = s;
        said.add(s);
        while (said.size() > 400) said.removeFirst();
    }

    /** Removes the app's working copies: what was picked to send, and what was received and already saved. */
    private void sweep() {
        File out = new File(app.getCacheDir(), "outgoing"), in = new File(app.getFilesDir(), "incoming");
        files.execute(() -> {
            wipe(out);
            wipe(in);
        });
        incoming = null;
    }

    /** At start-up: clears working copies a transfer left behind when the app was closed on it. */
    void sweepLeftovers(Context c) {
        if (working()) return;
        app = c.getApplicationContext();
        sweep();
    }

    // ---- small things --------------------------------------------------------------------------------------------

    private String nameOf(Uri uri) {
        String name = null;
        try (Cursor q = app.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst()) name = q.getString(0);
        } catch (Exception ignored) {
            // some apps share a document without saying its name
        }
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "file";
        name = name.replaceAll("[/\\\\\\p{Cntrl}]", "_");
        if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "file";
        return name;
    }

    /** A file in dir by that name, or by "name (2).ext" and so on when two shared files have the same name. */
    private static File free(File dir, String name) {
        File f = new File(dir, name);
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int n = 2; f.exists(); n++) f = new File(dir, stem + " (" + n + ")" + ext);
        return f;
    }

    private static String way(String route) {
        return route.equals("local") ? "Over the local network." : route.equals("direct")
                ? "Directly, across the internet." : route.equals("relay") ? "Through the relay server." : "";
    }

    static void wipe(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) {
            File[] in = f.listFiles();
            if (in != null) for (File x : in) wipe(x);
        }
        f.delete();
    }

    static String size(long bytes) {
        if (bytes < 1000) return bytes + " bytes";
        if (bytes < 1_000_000) return String.format(Locale.US, "%.0f KB", bytes / 1e3);
        if (bytes < 1_000_000_000) return String.format(Locale.US, "%.1f MB", bytes / 1e6);
        return String.format(Locale.US, "%.2f GB", bytes / 1e9);
    }

    private static String time(long ms) {
        if (ms < 1000) return "under a second";
        long s = Math.round(ms / 1000.0);
        return s < 90 ? s + " seconds" : String.format(Locale.US, "%.1f minutes", s / 60.0);
    }
}
