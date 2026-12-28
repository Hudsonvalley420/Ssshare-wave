package io.github.sssharewave;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;

/**
 * For the workflow's test, in the test build only: a second phone, played inside the same app.
 *
 * It keeps its own list of pairings, apart from the app's, and talks to the app the way a real second phone would:
 * through fsend for files, and through sealed messages on the network for everything about pairing. Nothing is
 * handed across inside the program. The one shortcut is reading the code off the app's screen, which a person
 * would do by eye and type.
 */
final class OtherPhone {

    private static final String TAG = "SWAVE_TEST";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Pairs pairs;
    private static String taking = "";

    private static Pairs pairs(Context c) {
        if (pairs != null) return pairs;
        pairs = new Pairs(c, "pairs-test", "Test phone");
        pairs.watch(new Pairs.Watcher() {
            @Override
            public void pairsChanged() {
                Log.i(TAG, "OTHER PAIRS " + pairs.paired().size());
            }

            @Override
            public void paired(Pair p) {
                Log.i(TAG, "OTHER PAIRED " + p.name + " side=" + p.mine);
            }

            @Override
            public void unanswered(Pair p) {
                Log.i(TAG, "OTHER UNANSWERED");
            }

            @Override
            public void incoming(Pair from, String code, String what) {
                if (code.equals(taking)) return;   // the app repeats its offer every second; take it once
                taking = code;
                Log.i(TAG, "OTHER INCOMING " + what);
                File into = new File(c.getCacheDir(), "selftest-other/in");
                SelfTest.wipe(into);
                into.mkdirs();
                receive(c, code, into, "OTHER GOT");
            }
        });
        pairs.listen(TAG, true);
        Log.i(TAG, "OTHER PAIRS " + pairs.paired().size());
        return pairs;
    }

    /** This phone offers to pair for 24 hours. The workflow types its code into the app and taps Pair there. */
    static void offer(Context c) {
        try {
            Pair p = pairs(c).offer(24);
            File f = new File(c.getCacheDir(), "selftest-other/out/" + Pair.FILE);
            SelfTest.wipe(f.getParentFile());
            f.getParentFile().mkdirs();
            Files.write(f.toPath(), p.offer("Test phone").getBytes(StandardCharsets.UTF_8));
            Fsend.start(c, Fsend.toSend(f, true), null, new Fsend.Watcher() {
                @Override
                public void event(JSONObject e) {
                    if (e.optString("event").equals("code")) Log.i(TAG, "OTHER OFFER CODE " + e.optString("code"));
                    if (e.optString("event").equals("done")) Log.i(TAG, "OTHER OFFER SENT " + e.optBoolean("ok"));
                }

                @Override
                public void said(String s) {
                    Log.i(TAG, "other offer| " + s);
                }

                @Override
                public void ended(int exit) {
                }
            });
        } catch (Exception e) {
            Log.i(TAG, "OTHER PROBLEM " + e);
        }
    }

    /** The app is offering to pair and shows a code. This phone receives the offer with that code and agrees. */
    static void takeOffer(Context c) {
        String code = Transfer.get().code;
        if (code.isEmpty()) {
            Log.i(TAG, "OTHER NO CODE");
            return;
        }
        Pairs mine = pairs(c);
        File into = new File(c.getCacheDir(), "selftest-other/offer-in");
        SelfTest.wipe(into);
        into.mkdirs();
        try {
            Fsend.start(c, Fsend.toReceive(into, true), code, new Fsend.Watcher() {
                @Override
                public void event(JSONObject e) {
                }

                @Override
                public void said(String s) {
                    Log.i(TAG, "other take| " + s);
                }

                @Override
                public void ended(int exit) {
                    try {
                        File f = new File(into, Pair.FILE);
                        Pair p = Pair.accept(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), System.currentTimeMillis());
                        if (p == null) {
                            Log.i(TAG, "OTHER PROBLEM what arrived is not a pairing offer");
                            return;
                        }
                        Log.i(TAG, "OTHER AGREED to " + p.name + " for " + p.hours + " hours");
                        mine.agree(p);
                    } catch (Exception e) {
                        Log.i(TAG, "OTHER PROBLEM " + e);
                    }
                }
            });
        } catch (Exception e) {
            Log.i(TAG, "OTHER PROBLEM " + e);
        }
    }

    /** This phone sends a file and offers it to its paired phones. The workflow taps "Receive it" in the app. */
    static void send(Context c) {
        try {
            Pairs mine = pairs(c);
            File f = new File(c.getCacheDir(), "selftest-other/send/from-the-paired-phone.bin");
            SelfTest.wipe(f.getParentFile());
            f.getParentFile().mkdirs();
            byte[] body = new byte[400_001];
            new SecureRandom().nextBytes(body);
            try (OutputStream o = new FileOutputStream(f)) {
                o.write(body);
            }
            Log.i(TAG, "OTHER SEND sha256 " + SelfTest.sha(f));
            boolean[] over = {false};
            Fsend.start(c, Fsend.toSend(f, true), null, new Fsend.Watcher() {
                @Override
                public void event(JSONObject e) {
                    if (e.optString("event").equals("code")) {
                        String code = e.optString("code");
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (over[0]) return;
                                mine.announce(code, "from-the-paired-phone.bin, 400 KB");
                                main.postDelayed(this, 800);
                            }
                        });
                    }
                    if (e.optString("event").equals("peer")) over[0] = true;
                    if (e.optString("event").equals("done")) Log.i(TAG, "OTHER SEND DONE " + e.optBoolean("ok"));
                }

                @Override
                public void said(String s) {
                    Log.i(TAG, "other send| " + s);
                }

                @Override
                public void ended(int exit) {
                    over[0] = true;
                }
            });
        } catch (Exception e) {
            Log.i(TAG, "OTHER PROBLEM " + e);
        }
    }

    private static void receive(Context c, String code, File into, String label) {
        try {
            Fsend.start(c, Fsend.toReceive(into, true), code, new Fsend.Watcher() {
                JSONObject done;

                @Override
                public void event(JSONObject e) {
                    if (e.optString("event").equals("done")) done = e;
                }

                @Override
                public void said(String s) {
                    Log.i(TAG, "other recv| " + s);
                }

                @Override
                public void ended(int exit) {
                    try {
                        File[] got = into.listFiles();
                        if (got != null) for (File f : got) if (f.isFile()) Log.i(TAG, label + " " + f.getName() + " " + SelfTest.sha(f));
                        if (done != null && !done.optString("text").isEmpty()) Log.i(TAG, label + " TEXT " + done.optString("text"));
                    } catch (Exception e) {
                        Log.i(TAG, "OTHER PROBLEM " + e);
                    }
                    Log.i(TAG, label + " DONE " + (exit == 0 && done != null && done.optBoolean("ok")));
                }
            });
        } catch (Exception e) {
            Log.i(TAG, "OTHER PROBLEM " + e);
        }
    }

    private OtherPhone() {
    }
}
