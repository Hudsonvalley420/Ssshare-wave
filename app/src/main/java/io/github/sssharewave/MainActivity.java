package io.github.sssharewave;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A bare test screen for fsend on Android: send one file, or receive with a code, and see what fsend reports.
 * The transfer itself is fsend's work (https://github.com/polius/fsend, by Pol Alzina, MIT License).
 */
public class MainActivity extends Activity {

    private static final int PICK = 1;
    private static final String FOLDER = "Ssshare-wave";   // inside Downloads

    private int ink, soft, card, line, accent, onAccent, warn;

    private TextView about, status, codeView, hint, amount, log;
    private Button pick, receive, stop, copyCode;
    private EditText codeBox;
    private CheckBox sameNetwork;
    private ProgressBar bar;
    private View now;

    private Fsend.Run run;
    private boolean sending, working;
    private File outgoing, incoming;
    private JSONObject done;
    private String lastSaid = "";
    private final ArrayDeque<String> said = new ArrayDeque<>();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        ink = night ? 0xFFE6F2EE : 0xFF10201C;
        soft = night ? 0xFF9DB3AD : 0xFF55706A;
        card = night ? 0xFF13211E : 0xFFFFFFFF;
        line = night ? 0xFF24403A : 0xFFD5E0DC;
        accent = night ? 0xFF5FD6BE : 0xFF0E4D45;
        onAccent = night ? 0xFF06231E : 0xFFFFFFFF;
        warn = night ? 0xFFFFB4A8 : 0xFF9A2A1B;

        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) {
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            bars.setSystemBarsAppearance(night ? 0 : light, light);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = column();
        page.setPadding(dp(20), dp(20), dp(20), dp(28));
        scroll.addView(page, new ViewGroup.LayoutParams(-1, -2));
        // The page draws behind the system bars; keep its content clear of them and of the keyboard.
        scroll.setOnApplyWindowInsetsListener((v, in) -> {
            Insets b = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            v.setPadding(b.left, b.top, b.right, b.bottom);
            return WindowInsets.CONSUMED;
        });

        page.addView(text("Ssshare-wave", 28, ink, true));
        about = text("Test build", 14, soft, false);
        page.addView(about, gap(4));

        // Send
        LinearLayout send = box();
        send.addView(text("Send", 18, ink, true));
        send.addView(text("Pick a file. The app shows a code to type on the other device.", 15, soft, false), gap(4));
        pick = button("Choose a file to send", true);
        pick.setOnClickListener(v -> choose());
        send.addView(pick, gap(14));
        page.addView(send, gap(22));

        // Receive
        LinearLayout get = box();
        get.addView(text("Receive", 18, ink, true));
        get.addView(text("Type the code the sending device shows.", 15, soft, false), gap(4));
        codeBox = new EditText(this);
        codeBox.setHint("abc-defg-jkm");
        codeBox.setSingleLine(true);
        codeBox.setTextSize(20);
        codeBox.setTypeface(Typeface.MONOSPACE);
        codeBox.setTextColor(ink);
        codeBox.setHintTextColor(soft & 0x99FFFFFF);
        codeBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        codeBox.setImeOptions(EditorInfo.IME_ACTION_GO);
        codeBox.setBackground(shape(0, line, 12));
        codeBox.setPadding(dp(14), dp(14), dp(14), dp(14));
        codeBox.setOnEditorActionListener((v, action, e) -> {
            if (action == EditorInfo.IME_ACTION_GO) {
                receiveNow();
                return true;
            }
            return false;
        });
        get.addView(codeBox, gap(14));
        receive = button("Receive", true);
        receive.setOnClickListener(v -> receiveNow());
        get.addView(receive, gap(12));
        page.addView(get, gap(14));

        sameNetwork = new CheckBox(this);
        sameNetwork.setText("Same Wi-Fi only");
        sameNetwork.setTextSize(16);
        sameNetwork.setTextColor(ink);
        sameNetwork.setChecked(true);
        sameNetwork.setMinHeight(dp(48));
        page.addView(sameNetwork, gap(14));
        page.addView(text("On: both devices must be on the same network, and nothing goes to an outside server. "
                + "Off: fsend may use its public server to connect the two across the internet.", 14, soft, false));

        // What is happening now
        LinearLayout n = box();
        now = n;
        status = text("", 18, ink, true);
        n.addView(status);
        codeView = text("", 34, accent, true);
        codeView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        codeView.setTextIsSelectable(true);
        n.addView(codeView, gap(10));
        hint = text("", 15, soft, false);
        hint.setTextIsSelectable(true);
        n.addView(hint, gap(6));
        copyCode = button("Copy the code", false);
        copyCode.setOnClickListener(v -> copy("fsend code", codeView.getText().toString()));
        n.addView(copyCode, gap(12));
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        n.addView(bar, gap(14));
        amount = text("", 14, soft, false);
        n.addView(amount, gap(4));
        stop = button("Stop", false);
        stop.setOnClickListener(v -> {
            if (run != null) {
                run.stop();
                status.setText("Stopping…");
            }
        });
        n.addView(stop, gap(14));
        now.setVisibility(View.GONE);
        page.addView(now, gap(22));

        // What fsend said
        page.addView(text("What fsend said", 16, ink, true), gap(26));
        log = text("Nothing yet.", 13, soft, false);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        log.setBackground(shape(card, line, 12));
        log.setPadding(dp(12), dp(12), dp(12), dp(12));
        page.addView(log, gap(8));
        Button copyLog = button("Copy all of it", false);
        copyLog.setOnClickListener(v -> copy("fsend output", String.join("\n", said)));
        page.addView(copyLog, gap(10));

        TextView credits = text("Credits and licenses", 15, accent, false);
        credits.setPadding(0, dp(14), 0, dp(14));
        credits.setOnClickListener(v -> showCredits());
        page.addView(credits, gap(14));

        setContentView(scroll);
        sweep();
        askVersion();
    }

    // ---- sending -------------------------------------------------------------------------------------------------

    private void choose() {
        if (working) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, PICK);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK || result != RESULT_OK || data == null || data.getData() == null || working) return;
        Uri uri = data.getData();
        begin("Getting the file ready…");
        busy(true);
        new Thread(() -> {
            // fsend reads from a real file, and a picked document is not one, so make a private copy first.
            File copyTo = null;
            String problem = null;
            try {
                String name = "file";
                try (Cursor q = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                        null, null, null)) {
                    if (q != null && q.moveToFirst() && q.getString(0) != null) name = q.getString(0);
                }
                name = name.replaceAll("[/\\\\\\p{Cntrl}]", "_");
                if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "file";
                File dir = new File(getCacheDir(), "outgoing");
                wipe(dir);
                dir.mkdirs();
                copyTo = new File(dir, name);
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(copyTo)) {
                    if (in == null) throw new IOException("the file could not be opened");
                    pour(in, out);
                }
            } catch (Exception e) {
                problem = String.valueOf(e.getMessage());
            }
            File ready = copyTo;
            String why = problem;
            runOnUiThread(() -> {
                if (why != null || ready == null) {
                    fail("Could not read that file", why);
                    return;
                }
                outgoing = ready;
                sending = true;
                status.setText("Starting…");
                amount.setText(ready.getName() + ", " + size(ready.length()));
                launch(Fsend.toSend(ready, sameNetwork.isChecked()), null);
            });
        }, "copy-in").start();
    }

    // ---- receiving -----------------------------------------------------------------------------------------------

    private void receiveNow() {
        if (working) return;
        String code = codeBox.getText().toString().trim();
        if (code.isEmpty()) {
            codeBox.requestFocus();
            return;
        }
        InputMethodManager keys = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (keys != null) keys.hideSoftInputFromWindow(codeBox.getWindowToken(), 0);
        begin("Looking for the sender…");
        busy(true);
        incoming = new File(new File(getFilesDir(), "incoming"), String.valueOf(System.currentTimeMillis()));
        incoming.mkdirs();
        sending = false;
        launch(Fsend.toReceive(incoming, sameNetwork.isChecked()), code);
    }

    // ---- one run of fsend ----------------------------------------------------------------------------------------

    private void launch(List<String> args, String code) {
        done = null;
        lastSaid = "";
        try {
            run = Fsend.start(this, args, code, new Fsend.Watcher() {
                @Override
                public void event(JSONObject e) {
                    onEvent(e);
                }

                @Override
                public void said(String s) {
                    note(s);
                }

                @Override
                public void ended(int exit) {
                    onEnded(exit);
                }
            });
            stop.setVisibility(View.VISIBLE);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Exception e) {
            fail("fsend could not start", String.valueOf(e.getMessage()));
        }
    }

    private void onEvent(JSONObject e) {
        switch (e.optString("event")) {
            case "code": {
                String code = e.optString("code");
                status.setText("Waiting for the other device");
                codeView.setText(code);
                codeView.setVisibility(View.VISIBLE);
                copyCode.setVisibility(View.VISIBLE);
                hint.setText("On the other device, run:\nfsend " + (sameNetwork.isChecked() ? "--local " : "") + code);
                hint.setVisibility(View.VISIBLE);
                note("code: " + code);
                break;
            }
            case "peer": {
                String route = e.optString("route");
                String how = route.equals("local") ? "on the same network" : route.equals("direct")
                        ? "directly, across the internet" : route.equals("relay") ? "through the relay server" : "";
                status.setText("Connected to " + e.optString("name", "the other device"));
                hint.setText(how.isEmpty() ? "" : "Connected " + how + ".");
                hint.setVisibility(how.isEmpty() ? View.GONE : View.VISIBLE);
                codeView.setVisibility(View.GONE);
                copyCode.setVisibility(View.GONE);
                note("peer: " + e.optString("name") + (route.isEmpty() ? "" : " (" + route + ")"));
                break;
            }
            case "accepted":
                status.setText(sending ? "Sending…" : "Receiving…");
                break;
            case "retry":
                status.setText("Connection dropped. Trying again (" + e.optInt("attempt") + " of " + e.optInt("of") + ")");
                break;
            case "progress": {
                long bytes = e.optLong("bytes"), total = e.optLong("total", -1);
                if (run != null && !run.wasStopped()) status.setText(sending ? "Sending…" : "Receiving…");
                bar.setVisibility(View.VISIBLE);
                bar.setIndeterminate(total <= 0);
                if (total > 0) bar.setProgress((int) Math.min(1000, bytes * 1000 / total));
                amount.setText(total > 0 ? size(bytes) + " of " + size(total) : size(bytes));
                break;
            }
            case "done":
                done = e;
                note("done: " + e);
                break;
            default:
                note(e.toString());
        }
    }

    private void onEnded(int exit) {
        boolean stopped = run != null && run.wasStopped();
        run = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        stop.setVisibility(View.GONE);
        codeView.setVisibility(View.GONE);
        copyCode.setVisibility(View.GONE);
        bar.setIndeterminate(false);
        boolean ok = exit == 0 && done != null && done.optBoolean("ok");
        note("fsend ended, exit " + exit);

        if (!ok) {
            String code = done == null ? "" : done.optString("error");
            String title = stopped ? "Stopped" : "Did not finish" + (code.isEmpty() ? "" : " (" + code + ")");
            fail(title, stopped ? null : lastSaid);
            return;
        }
        String took = done.has("duration_ms") ? " in " + time(done.optLong("duration_ms")) : "";
        String route = done.optString("route");
        String way = route.equals("local") ? "Over the local network." : route.equals("direct")
                ? "Directly, across the internet." : route.equals("relay") ? "Through the relay server." : "";
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(1000);
        if (sending) {
            status.setText("Sent");
            amount.setText(size(done.optLong("bytes_total", outgoing == null ? 0 : outgoing.length())) + took);
            hint.setText(way);
            hint.setVisibility(way.isEmpty() ? View.GONE : View.VISIBLE);
            sweep();
            busy(false);
            return;
        }
        String note = done.optString("text", "");
        if (!note.isEmpty()) {
            status.setText("Note received");
            hint.setText(note);
            hint.setVisibility(View.VISIBLE);
            amount.setText(way);
            sweep();
            busy(false);
            return;
        }
        status.setText("Saving to Downloads…");
        File from = incoming;
        new Thread(() -> {
            List<String> names = new ArrayList<>();
            String problem = null;
            try {
                publish(from, from, names);
            } catch (Exception e) {
                problem = String.valueOf(e.getMessage());
            }
            String why = problem;
            runOnUiThread(() -> {
                if (why != null) {
                    // Leave the received files where they are, so nothing that arrived is lost.
                    fail("Received, but could not save to Downloads", why);
                    return;
                }
                status.setText(names.size() == 1 ? "Received 1 file" : "Received " + names.size() + " files");
                StringBuilder where = new StringBuilder("Saved in Downloads, folder " + FOLDER + ":");
                for (int i = 0; i < names.size() && i < 6; i++) where.append("\n").append(names.get(i));
                if (names.size() > 6) where.append("\nand ").append(names.size() - 6).append(" more");
                hint.setText(where);
                hint.setVisibility(View.VISIBLE);
                amount.setText(size(done.optLong("bytes_total")) + took + (way.isEmpty() ? "" : ". " + way));
                note("saved: Download/" + FOLDER + " (" + names.size() + ")");
                sweep();
                busy(false);
            });
        }, "copy-out").start();
    }

    /** Copies what arrived into the phone's Downloads, keeping folders, and never following a link out of the folder. */
    private void publish(File root, File dir, List<String> names) throws IOException {
        File[] all = dir.listFiles();
        if (all == null) return;
        ContentResolver cr = getContentResolver();
        for (File f : all) {
            if (Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) {
                publish(root, f, names);
                continue;
            }
            if (!f.isFile() || f.getName().startsWith(".fsend-")) continue;   // fsend's own working files
            String rel = root.toPath().relativize(dir.toPath()).toString();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/" + FOLDER + (rel.isEmpty() ? "" : "/" + rel));
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri to = cr.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (to == null) throw new IOException("Downloads refused " + f.getName());
            try (InputStream in = new FileInputStream(f); OutputStream out = cr.openOutputStream(to)) {
                if (out == null) throw new IOException("Downloads refused " + f.getName());
                pour(in, out);
            } catch (IOException e) {
                cr.delete(to, null, null);
                throw e;
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(to, v, null, null);
            names.add((rel.isEmpty() ? "" : rel + "/") + f.getName());
        }
    }

    // ---- small things --------------------------------------------------------------------------------------------

    private void askVersion() {
        if (!Fsend.program(this).canExecute()) {
            about.setText("Test build. fsend is missing from this install.");
            about.setTextColor(warn);
            return;
        }
        List<String> a = new ArrayList<>();
        a.add("--version");
        try {
            Fsend.start(this, a, null, new Fsend.Watcher() {
                @Override
                public void event(JSONObject e) {
                }

                @Override
                public void said(String s) {
                    if (s.startsWith("fsend ")) about.setText("Test build 0.1, running " + s);
                }

                @Override
                public void ended(int exit) {
                    if (exit != 0) {
                        about.setText("Test build 0.1. fsend did not start (exit " + exit + ").");
                        about.setTextColor(warn);
                    }
                }
            });
        } catch (Exception e) {
            about.setText("Test build 0.1. fsend did not start: " + e.getMessage());
            about.setTextColor(warn);
        }
    }

    private void begin(String what) {
        now.setVisibility(View.VISIBLE);
        status.setText(what);
        status.setTextColor(ink);
        for (View v : new View[]{codeView, hint, copyCode, bar, stop}) v.setVisibility(View.GONE);
        amount.setText("");
        bar.setProgress(0);
        said.clear();
        log.setText("Nothing yet.");
    }

    private void fail(String title, String why) {
        now.setVisibility(View.VISIBLE);
        status.setText(title);
        status.setTextColor(title.equals("Stopped") ? ink : warn);
        hint.setText(why == null ? "" : why);
        hint.setVisibility(why == null || why.isEmpty() ? View.GONE : View.VISIBLE);
        bar.setVisibility(View.GONE);
        stop.setVisibility(View.GONE);
        if (!title.startsWith("Received")) sweep();
        busy(false);
    }

    private void busy(boolean on) {
        working = on;
        pick.setEnabled(!on);
        receive.setEnabled(!on);
        codeBox.setEnabled(!on);
        sameNetwork.setEnabled(!on);
        pick.setAlpha(on ? 0.45f : 1f);
        receive.setAlpha(on ? 0.45f : 1f);
    }

    private void note(String s) {
        if (s == null || s.isEmpty()) return;
        lastSaid = s;
        said.add(s);
        while (said.size() > 400) said.removeFirst();
        log.setText(String.join("\n", said));
    }

    /** Removes the app's working copies: the file picked to send, and what was received and already saved. */
    private void sweep() {
        File out = new File(getCacheDir(), "outgoing"), in = new File(getFilesDir(), "incoming");
        new Thread(() -> {
            wipe(out);
            wipe(in);
        }, "sweep").start();
        outgoing = null;
        incoming = null;
    }

    private static void wipe(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) {
            File[] in = f.listFiles();
            if (in != null) for (File x : in) wipe(x);
        }
        f.delete();
    }

    private static void pour(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        out.flush();
    }

    private void copy(String label, String what) {
        ClipboardManager cb = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cb != null && what != null && !what.isEmpty()) cb.setPrimaryClip(ClipData.newPlainText(label, what));
    }

    private void showCredits() {
        StringBuilder b = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(getAssets().open("credits.txt"),
                StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) b.append(buf, 0, n);
        } catch (IOException e) {
            b.append("The file transfer in this app is fsend, by Pol Alzina, MIT License.\n"
                    + "https://github.com/polius/fsend\n\nThe full list of licenses is missing from this build.");
        }
        TextView t = text(b.toString(), 12, ink, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView s = new ScrollView(this);
        s.addView(t);
        new AlertDialog.Builder(this).setTitle("Credits and licenses").setView(s)
                .setPositiveButton("Close", null).show();
    }

    @Override
    protected void onDestroy() {
        if (run != null) run.stop();
        super.onDestroy();
    }

    private static String size(long bytes) {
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

    // ---- views ---------------------------------------------------------------------------------------------------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout box() {
        LinearLayout l = column();
        l.setBackground(shape(card, line, 18));
        l.setPadding(dp(18), dp(18), dp(18), dp(18));
        return l;
    }

    private GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String label, boolean main) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(54));
        b.setStateListAnimator(null);
        b.setTextColor(main ? onAccent : accent);
        b.setBackground(shape(main ? accent : 0, main ? 0 : accent, 14));
        return b;
    }

    private LinearLayout.LayoutParams gap(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }
}
