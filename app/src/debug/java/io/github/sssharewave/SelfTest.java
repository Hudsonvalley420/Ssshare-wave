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
 * The workflow's check, run on an emulated phone: inside the installed app, one fsend sends a file and a second
 * fsend receives it, finding each other the same way two devices on one Wi-Fi would. It passes only if the file
 * that arrives is byte for byte the file that was sent. Results go to the system log under the tag SWAVE_TEST.
 */
public class SelfTest extends Activity {

    private static final String TAG = "SWAVE_TEST";
    private static final int SIZE = 3 * 1024 * 1024 + 123;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Fsend.Run sender, receiver;
    private File sent, into;
    private JSONObject sendDone, recvDone;
    private Integer sendExit, recvExit;
    private String route = "";
    private boolean finished;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        try {
            File work = new File(getCacheDir(), "selftest");
            wipe(work);
            sent = new File(new File(work, "out"), "payload.bin");
            into = new File(work, "in");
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
            Log.i(TAG, "program " + Fsend.program(this) + " runnable=" + Fsend.program(this).canExecute());
            main.postDelayed(() -> finish("timed out after 150 seconds"), 150_000);
            version();
        } catch (Exception e) {
            finish("setup: " + e);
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
                    finish("--version exit " + exit);
                    return;
                }
                try {
                    send();
                } catch (Exception e) {
                    finish("sender did not start: " + e);
                }
            }
        });
    }

    private void send() throws Exception {
        List<String> a = Fsend.toSend(sent, true);
        a.add(0, "--debug");
        sender = Fsend.start(this, a, null, new Fsend.Watcher() {
            @Override
            public void event(JSONObject e) {
                Log.i(TAG, "send event| " + e);
                if (e.optString("event").equals("code") && receiver == null) {
                    try {
                        receive(e.optString("code"));
                    } catch (Exception x) {
                        finish("receiver did not start: " + x);
                    }
                }
                if (e.optString("event").equals("done")) sendDone = e;
            }

            @Override
            public void said(String s) {
                Log.i(TAG, "send| " + s);
            }

            @Override
            public void ended(int exit) {
                sendExit = exit;
                judge();
            }
        });
    }

    private void receive(String code) throws Exception {
        List<String> a = Fsend.toReceive(into, true);
        a.add(0, "--debug");
        receiver = Fsend.start(this, a, code, new Fsend.Watcher() {
            @Override
            public void event(JSONObject e) {
                Log.i(TAG, "recv event| " + e);
                if (e.optString("event").equals("peer")) route = e.optString("route");
                if (e.optString("event").equals("done")) recvDone = e;
            }

            @Override
            public void said(String s) {
                Log.i(TAG, "recv| " + s);
            }

            @Override
            public void ended(int exit) {
                recvExit = exit;
                judge();
            }
        });
    }

    private void judge() {
        if (sendExit == null || recvExit == null || finished) {
            // A receiver that gives up leaves the sender waiting for good: end the test as soon as one side has failed.
            if (!finished && recvExit != null && recvExit != 0) finish("receiver exit " + recvExit);
            if (!finished && sendExit != null && sendExit != 0) finish("sender exit " + sendExit);
            return;
        }
        try {
            if (sendExit != 0 || recvExit != 0) throw new Exception("exit codes: sender " + sendExit + ", receiver " + recvExit);
            if (sendDone == null || !sendDone.optBoolean("ok")) throw new Exception("sender did not report done ok");
            if (recvDone == null || !recvDone.optBoolean("ok")) throw new Exception("receiver did not report done ok");
            File got = new File(into, sent.getName());
            if (!got.isFile()) throw new Exception("no file arrived at " + got);
            if (got.length() != SIZE) throw new Exception("size " + got.length() + ", expected " + SIZE);
            String a = sha(sent), b = sha(got);
            if (!a.equals(b)) throw new Exception("contents differ");
            if (!"local".equals(route)) throw new Exception("route was '" + route + "', expected local");
            Log.i(TAG, "sha256 " + a + " both sides, " + SIZE + " bytes, route " + route);
            finish(null);
        } catch (Exception e) {
            finish(e.getMessage());
        }
    }

    private void finish(String problem) {
        if (finished) return;
        finished = true;
        if (sender != null) sender.stop();
        if (receiver != null) receiver.stop();
        Log.i(TAG, problem == null ? "RESULT PASS" : "RESULT FAIL: " + problem);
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
