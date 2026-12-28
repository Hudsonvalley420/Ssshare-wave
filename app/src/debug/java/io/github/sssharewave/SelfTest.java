package io.github.sssharewave;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * The workflow's check, run on an emulated phone. Inside the installed app, one fsend sends a file and a second
 * fsend receives it, finding each other the same way two devices on one Wi-Fi would.
 *
 * It does this twice:
 *   1. with fsend exactly as released, to see whether Android really stops it (recorded, not required);
 *   2. with the fsend the app carries, which must deliver the file byte for byte, and whose file must then
 *      reach the phone's Downloads the way the app saves it.
 *
 * Results go to the system log under the tag SWAVE_TEST.
 */
public class SelfTest extends Activity {

    private static final String TAG = "SWAVE_TEST";
    private static final int SIZE = 3 * 1024 * 1024 + 123;
    private static boolean started, serving;   // Android may build this screen twice; each test must run once

    private final Handler main = new Handler(Looper.getMainLooper());
    private File work;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // Asked for by its own action: a second start with the very same request would only bring the first screen back.
        if ("io.github.sssharewave.SERVE".equals(getIntent().getAction())) {
            serve();
            return;
        }
        if (started) return;
        started = true;
        work = new File(getCacheDir(), "selftest");
        wipe(work);
        Log.i(TAG, "program " + Fsend.program(this) + " runnable=" + Fsend.program(this).canExecute());
        try {
            version();
        } catch (Exception e) {
            result("setup: " + e);
        }
    }

    /**
     * For the screen test: plays "the other device". Sends one file and logs its code, so the workflow can type
     * that code into the app's real screen, press Enter, and see the file arrive in Downloads.
     */
    private void serve() {
        if (serving) return;
        serving = true;
        try {
            File f = new File(new File(getCacheDir(), "selftest-serve"), "from-the-other-device.bin");
            wipe(f.getParentFile());
            f.getParentFile().mkdirs();
            byte[] body = new byte[700_001];
            new SecureRandom().nextBytes(body);
            try (OutputStream o = new FileOutputStream(f)) {
                o.write(body);
            }
            Log.i(TAG, "SERVE sha256 " + sha(f));
            Fsend.start(this, Fsend.toSend(f, true), null, new Fsend.Watcher() {
                @Override
                public void event(JSONObject e) {
                    if (e.optString("event").equals("code")) Log.i(TAG, "SERVE CODE " + e.optString("code"));
                    if (e.optString("event").equals("done")) Log.i(TAG, "SERVE DONE " + e.optBoolean("ok"));
                }

                @Override
                public void said(String s) {
                    Log.i(TAG, "serve| " + s);
                }

                @Override
                public void ended(int exit) {
                    Log.i(TAG, "SERVE ENDED " + exit);
                }
            });
        } catch (Exception e) {
            Log.i(TAG, "SERVE FAILED " + e);
        }
    }

    private void version() throws Exception {
        List<String> a = new ArrayList<>();
        a.add("--version");
        Fsend.start(this, a, null, new Fsend.Watcher() {
            @Override
            public void event(JSONObject e) {
            }

            @Override
            public void said(String s) {
                Log.i(TAG, "version| " + s);
            }

            @Override
            public void ended(int exit) {
                if (exit != 0) {
                    result("--version exit " + exit);
                    return;
                }
                asReleased();
            }
        });
    }

    /** fsend with nothing changed. Whatever happens is written down; the test goes on either way. */
    private void asReleased() {
        File plain = new File(getApplicationInfo().nativeLibraryDir, "libfsendplain.so");
        if (!plain.canExecute()) {
            Log.i(TAG, "UNCHANGED FSEND: not in this build, skipped");
            carried();
            return;
        }
        new Pair("unchanged", plain, 45_000, problem -> {
            Log.i(TAG, problem == null ? "UNCHANGED FSEND: WORKED" : "UNCHANGED FSEND: FAILED: " + problem);
            carried();
        }).go();
    }

    /** The fsend the app carries. This one decides the result. */
    private void carried() {
        Pair p = new Pair("app", Fsend.program(this), 120_000, null);
        p.then = problem -> {
            if (problem != null) {
                result(problem);
                return;
            }
            new Thread(() -> {
                List<String> names = new ArrayList<>();
                String trouble = null;
                try {
                    Saver.publish(this, p.into, p.into, names);
                    if (names.size() != 1) trouble = "saved " + names.size() + " files to Downloads, expected 1";
                } catch (Exception e) {
                    trouble = "saving to Downloads: " + e;
                }
                Log.i(TAG, "saved to Downloads/" + Saver.FOLDER + ": " + names);
                String t = trouble;
                main.post(() -> result(t));
            }, "save").start();
        };
        p.go();
    }

    private void result(String problem) {
        Log.i(TAG, problem == null ? "RESULT PASS" : "RESULT FAIL: " + problem);
    }

    private interface Then {
        void done(String problem);   // null: the file arrived intact
    }

    /** One sender and one receiver, both run by the app, both told to stay on the local network. */
    private final class Pair {
        final String label;
        final File program, sent, into;
        final long limit;
        Then then;
        Fsend.Run sender, receiver;
        JSONObject sendDone, recvDone;
        Integer sendExit, recvExit;
        String route = "", lastSend = "", lastRecv = "";
        boolean over;

        Pair(String label, File program, long limit, Then then) {
            this.label = label;
            this.program = program;
            this.limit = limit;
            this.then = then;
            sent = new File(new File(work, label + "/out"), "payload.bin");
            into = new File(work, label + "/in");
        }

        void go() {
            try {
                sent.getParentFile().mkdirs();
                into.mkdirs();
                byte[] block = new byte[1 << 16];
                SecureRandom random = new SecureRandom();
                try (OutputStream o = new FileOutputStream(sent)) {
                    for (int left = SIZE; left > 0; left -= block.length) {
                        random.nextBytes(block);
                        o.write(block, 0, Math.min(left, block.length));
                    }
                }
                main.postDelayed(() -> end("no result after " + limit / 1000 + " seconds. Sender last said: "
                        + lastSend + " | Receiver last said: " + lastRecv), limit);
                List<String> a = Fsend.toSend(sent, true);
                a.add(0, "--debug");
                sender = Fsend.start(SelfTest.this, program, a, null, new Fsend.Watcher() {
                    @Override
                    public void event(JSONObject e) {
                        Log.i(TAG, label + " send event| " + e);
                        if (e.optString("event").equals("code") && receiver == null && !over) {
                            try {
                                receive(e.optString("code"));
                            } catch (Exception x) {
                                end("receiver did not start: " + x);
                            }
                        }
                        if (e.optString("event").equals("done")) sendDone = e;
                    }

                    @Override
                    public void said(String s) {
                        if (!s.isEmpty()) lastSend = s;
                        Log.i(TAG, label + " send| " + s);
                    }

                    @Override
                    public void ended(int exit) {
                        sendExit = exit;
                        judge();
                    }
                });
            } catch (Exception e) {
                end("sender did not start: " + e);
            }
        }

        void receive(String code) throws Exception {
            List<String> a = Fsend.toReceive(into, true);
            a.add(0, "--debug");
            receiver = Fsend.start(SelfTest.this, program, a, code, new Fsend.Watcher() {
                @Override
                public void event(JSONObject e) {
                    Log.i(TAG, label + " recv event| " + e);
                    if (e.optString("event").equals("peer")) route = e.optString("route");
                    if (e.optString("event").equals("done")) recvDone = e;
                }

                @Override
                public void said(String s) {
                    if (!s.isEmpty()) lastRecv = s;
                    Log.i(TAG, label + " recv| " + s);
                }

                @Override
                public void ended(int exit) {
                    recvExit = exit;
                    judge();
                }
            });
        }

        void judge() {
            if (over) return;
            // A side that gives up leaves the other waiting for good: stop as soon as one has failed.
            if (recvExit != null && recvExit != 0) {
                end("receiver gave up (exit " + recvExit + "): " + lastRecv);
                return;
            }
            if (sendExit != null && sendExit != 0) {
                end("sender gave up (exit " + sendExit + "): " + lastSend);
                return;
            }
            if (sendExit == null || recvExit == null) return;
            try {
                if (sendDone == null || !sendDone.optBoolean("ok")) throw new Exception("sender did not report success");
                if (recvDone == null || !recvDone.optBoolean("ok")) throw new Exception("receiver did not report success");
                File got = new File(into, sent.getName());
                if (!got.isFile()) throw new Exception("no file arrived at " + got);
                if (got.length() != SIZE) throw new Exception("size " + got.length() + ", expected " + SIZE);
                String a = sha(sent), b = sha(got);
                if (!a.equals(b)) throw new Exception("contents differ");
                if (!"local".equals(route)) throw new Exception("route was '" + route + "', expected local");
                Log.i(TAG, label + " sha256 " + a + " both sides, " + SIZE + " bytes, route " + route);
                end(null);
            } catch (Exception e) {
                end(e.getMessage());
            }
        }

        void end(String problem) {
            if (over) return;
            over = true;
            if (sender != null) sender.stop();
            if (receiver != null) receiver.stop();
            then.done(problem);
        }
    }

    private static String sha(File f) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        byte[] b = new byte[1 << 16];
        try (InputStream in = new FileInputStream(f)) {
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte x : d.digest()) s.append(String.format("%02x", x));
        return s.toString();
    }

    private static void wipe(File f) {
        if (f == null || !f.exists()) return;
        File[] in = f.listFiles();
        if (in != null) for (File x : in) wipe(x);
        f.delete();
    }
}
