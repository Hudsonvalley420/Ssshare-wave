package io.github.sssharewave;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs fsend, the file transfer program by Pol Alzina (https://github.com/polius/fsend, MIT License).
 *
 * fsend is a command-line program. Android installs it next to the app as "libfsend.so" (the only place an app
 * may run a program from), and this class starts it the way a person would in a terminal, then listens to what
 * it reports. With --json fsend writes one small report per line (code, peer, progress, done); everything it
 * says for people arrives separately and is passed on unchanged.
 */
final class Fsend {

    interface Watcher {
        /** One report from fsend: its "event" is code, peer, accepted, retry, progress or done. */
        void event(JSONObject e);

        /** One line of what fsend prints for people. */
        void said(String line);

        /** fsend has stopped. Zero means it finished without an error. */
        void ended(int exit);
    }

    static File program(Context c) {
        return new File(c.getApplicationInfo().nativeLibraryDir, "libfsend.so");
    }

    /** The name the other device sees. A phone has no host name of its own, so fsend would say "localhost". */
    static String deviceName() {
        String m = (Build.MODEL == null ? "" : Build.MODEL).replaceAll("[^A-Za-z0-9 ._-]", "").trim();
        return m.isEmpty() ? "Android" : m;
    }

    static List<String> toSend(File what, boolean sameNetworkOnly) {
        List<File> one = new ArrayList<>();
        one.add(what);
        return toSend(one, sameNetworkOnly);
    }

    /** One file or several: fsend sends them together under one code. */
    static List<String> toSend(List<File> what, boolean sameNetworkOnly) {
        List<String> a = common(sameNetworkOnly);
        a.add("--send");
        for (File f : what) a.add(f.getPath());
        return a;
    }

    /** A short piece of text, which the other side shows instead of saving as a file. */
    static List<String> toSendText(String text, boolean sameNetworkOnly) {
        List<String> a = common(sameNetworkOnly);
        a.add("--text=" + text);
        return a;
    }

    /** The code is not part of this list: it goes to fsend out of sight of other apps (see start). */
    static List<String> toReceive(File into, boolean sameNetworkOnly) {
        List<String> a = common(sameNetworkOnly);
        a.add("--receive");
        a.add("--yes");      // typing the code and pressing Receive is the yes
        a.add("--rename");   // never write over a file that is already there: keep both
        a.add("--out");
        a.add(into.getPath());
        return a;
    }

    private static List<String> common(boolean sameNetworkOnly) {
        List<String> a = new ArrayList<>();
        a.add("--json");
        a.add("--device-name");
        a.add(deviceName());
        if (sameNetworkOnly) a.add("--local");   // no pairing server, no relay, no update check
        return a;
    }

    /** One run of fsend. */
    static final class Run {
        private final Process process;
        private volatile boolean stopped;

        private Run(Process p) {
            process = p;
        }

        /** Asks fsend to stop, the way Ctrl+C would, and makes sure of it two seconds later. */
        void stop() {
            stopped = true;
            process.destroy();
            new Thread(() -> {
                try {
                    if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException ignored) {
                    process.destroyForcibly();
                }
            }, "fsend-stop").start();
        }

        boolean wasStopped() {
            return stopped;
        }
    }

    /**
     * Starts fsend. Every call to the watcher happens on the main thread, in order, and ended() comes last.
     *
     * @param code the sender's code when receiving, or null. It is handed over in the environment, not on the
     *             command line, because other apps can read command lines.
     */
    static Run start(Context context, List<String> args, String code, Watcher watcher) throws IOException {
        return start(context, program(context), args, code, watcher);
    }

    /** The same, for a given copy of the program. Only the workflow's test uses this directly. */
    static Run start(Context context, File program, List<String> args, String code, Watcher watcher)
            throws IOException {
        Context c = context.getApplicationContext();
        File home = new File(c.getFilesDir(), "home");
        home.mkdirs();

        List<String> command = new ArrayList<>();
        command.add(program.getPath());
        command.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(home);
        // A pipe on standard input would look to fsend like data to send. /dev/null reads as "nothing there".
        pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));

        Map<String, String> env = pb.environment();
        env.put("HOME", home.getPath());
        env.put("XDG_CONFIG_HOME", new File(home, "config").getPath());
        env.put("XDG_DATA_HOME", new File(home, "data").getPath());
        env.put("XDG_STATE_HOME", new File(home, "state").getPath());
        env.put("XDG_CACHE_HOME", new File(c.getCacheDir(), "fsend").getPath());
        env.put("TMPDIR", c.getCacheDir().getPath());
        env.put("FSEND_PLAIN", "1");             // no colors or animation: nothing here is a terminal
        env.put("FSEND_NO_UPDATE_CHECK", "1");   // the app carries one fixed version of fsend
        env.put("FSEND_NO_CLIPBOARD", "1");
        env.put("FSEND_NO_NOTIFY", "1");
        if (code != null) env.put("FSEND_CODE", code);

        // Wi-Fi throws away "who is on this network?" packets unless an app asks to hear them. fsend finds the
        // other device with exactly those packets, so ask for the length of the run.
        WifiManager wifi = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock hear = wifi == null ? null : wifi.createMulticastLock("ssshare-wave");
        if (hear != null) {
            hear.setReferenceCounted(false);
            hear.acquire();
        }

        Process p;
        try {
            p = pb.start();
        } catch (IOException | RuntimeException e) {
            if (hear != null && hear.isHeld()) hear.release();
            throw e;
        }

        Handler main = new Handler(Looper.getMainLooper());
        Thread reports = lines(p.getInputStream(), line -> {
            if (line.isEmpty()) return;
            try {
                JSONObject e = new JSONObject(line);
                main.post(() -> watcher.event(e));
            } catch (Exception notAReport) {
                main.post(() -> watcher.said(line));
            }
        });
        Thread words = lines(p.getErrorStream(), line -> main.post(() -> watcher.said(line)));
        new Thread(() -> {
            int exit = -1;
            try {
                reports.join();
                words.join();
                exit = p.waitFor();
            } catch (InterruptedException ignored) {
                p.destroyForcibly();
            }
            if (hear != null && hear.isHeld()) hear.release();
            int result = exit;
            main.post(() -> watcher.ended(result));
        }, "fsend-wait").start();
        return new Run(p);
    }

    private interface Line {
        void got(String line);
    }

    /** Reads a stream line by line. A bare carriage return (a line being redrawn) also ends a line. */
    private static Thread lines(InputStream in, Line each) {
        Thread t = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder b = new StringBuilder();
                int ch;
                while ((ch = r.read()) != -1) {
                    if (ch == '\n' || ch == '\r') {
                        if (b.length() > 0) each.got(clean(b.toString()));
                        b.setLength(0);
                    } else if (b.length() < 4000) {
                        b.append((char) ch);
                    }
                }
                if (b.length() > 0) each.got(clean(b.toString()));
            } catch (IOException ignored) {
                // the program ended; ended() reports how
            }
        }, "fsend-read");
        t.start();
        return t;
    }

    /** Takes out terminal color codes and control characters, should any slip through. */
    private static String clean(String s) {
        return s.replaceAll("\u001B\\[[0-9;?]*[A-Za-z]", "").replaceAll("[\\p{Cntrl}&&[^\t]]", "").replaceAll("\\s+$", "");
    }

    private Fsend() {
    }
}
