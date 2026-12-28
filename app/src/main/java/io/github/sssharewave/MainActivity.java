package io.github.sssharewave;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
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
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * A bare test screen for fsend on Android: send files or text, or receive with a code, and see what fsend reports.
 * The transfer itself is fsend's work (https://github.com/polius/fsend, by Pol Alzina, MIT License).
 *
 * The screen only shows what {@link Transfer} holds and passes on what the person asks for. A transfer goes on
 * when the screen is closed, and the screen picks it up again when it comes back.
 */
public class MainActivity extends Activity implements Transfer.Watcher {

    private static final int PICK = 1, NOTIFY = 2;

    /** Whether the person can see the app right now. The service uses it to decide if a "finished" notice is needed. */
    static volatile boolean visible;

    private final Transfer transfer = Transfer.get();
    private SharedPreferences settings;
    private int ink, soft, card, line, accent, onAccent, warn;

    private Pairs pairs;
    private TextView about, status, codeView, hint, amount, log, offerText;
    private Button pick, receive, stop, copyIt, yes, no, pairUp;
    private View offerCard;
    private LinearLayout pairList;
    private String pairsShown = null;
    private EditText codeBox;
    private CheckBox sameNetwork;
    private ProgressBar bar;
    private View now;
    private ScrollView scroll;
    private Transfer.Phase shown = Transfer.Phase.IDLE;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        settings = getSharedPreferences("settings", MODE_PRIVATE);
        transfer.attach(this);
        pairs = Pairs.get(this);
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        ink = night ? 0xFFE6F2EE : 0xFF10201C;
        soft = night ? 0xFF9DB3AD : 0xFF55706A;
        card = night ? 0xFF13211E : 0xFFFFFFFF;
        line = night ? 0xFF24403A : 0xFFD5E0DC;
        accent = night ? 0xFF5FD6BE : 0xFF0E4D45;
        onAccent = night ? 0xFF06231E : 0xFFFFFFFF;
        warn = night ? 0xFFFFB4A8 : 0xFF9A2A1B;

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setDefaultFocusHighlightEnabled(false);   // no grey veil over the page when a keyboard is in use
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

        // A paired phone is sending something right now
        LinearLayout o = box();
        o.setBackground(shape(card, accent, 18));
        offerCard = o;
        offerText = text("", 17, ink, false);
        o.addView(offerText);
        Button take = button("Receive it", true);
        take.setOnClickListener(v -> {
            if (transfer.takeOffered(this, sameNetwork.isChecked())) askToNotify();
        });
        o.addView(take, gap(14));
        Button later = button("Not now", false);
        later.setOnClickListener(v -> transfer.refuseOffered());
        o.addView(later, gap(10));
        page.addView(offerCard, gap(18));

        // What is happening now
        LinearLayout n = box();
        now = n;
        status = text("", 18, ink, true);
        n.addView(status);
        codeView = text("", 34, accent, true);
        codeView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        codeView.setTextIsSelectable(true);
        codeView.setDefaultFocusHighlightEnabled(false);
        n.addView(codeView, gap(10));
        hint = text("", 15, soft, false);
        hint.setTextIsSelectable(true);
        hint.setDefaultFocusHighlightEnabled(false);
        n.addView(hint, gap(6));
        copyIt = button("Copy the code", false);
        copyIt.setOnClickListener(v -> {
            if (!transfer.code.isEmpty()) copy("fsend code", transfer.code);
            else if (transfer.note) copy("note", transfer.detail);
        });
        n.addView(copyIt, gap(12));
        yes = button("Yes", true);
        yes.setOnClickListener(v -> {
            if (transfer.ask != null) transfer.ask.onYes.run();
        });
        n.addView(yes, gap(14));
        no = button("No", false);
        no.setOnClickListener(v -> {
            if (transfer.ask != null) transfer.ask.onNo.run();
        });
        n.addView(no, gap(10));
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        // Each maker gives these its own color (blue on a Samsung, green on a Pixel); use the app's on all of them.
        bar.setProgressTintList(ColorStateList.valueOf(accent));
        bar.setIndeterminateTintList(ColorStateList.valueOf(accent));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(line));
        n.addView(bar, gap(14));
        amount = text("", 14, soft, false);
        n.addView(amount, gap(4));
        stop = button("Stop", false);
        stop.setOnClickListener(v -> transfer.stop());
        n.addView(stop, gap(14));
        page.addView(now, gap(18));

        // Send
        LinearLayout send = box();
        send.addView(text("Send", 18, ink, true));
        send.addView(text("Pick one file or several. The app shows a code to type on the other device. "
                + "You can also share to Ssshare-wave from any other app.", 15, soft, false), gap(4));
        pick = button("Choose files to send", true);
        pick.setOnClickListener(v -> choose());
        send.addView(pick, gap(14));
        page.addView(send, gap(18));

        // Receive
        LinearLayout get = box();
        get.addView(text("Receive", 18, ink, true));
        get.addView(text("Type the code the sending device shows.", 15, soft, false), gap(4));
        codeBox = new EditText(this);
        codeBox.setHint("The sender's code");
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
            boolean enter = e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER && e.getAction() == KeyEvent.ACTION_DOWN;
            if (action == EditorInfo.IME_ACTION_GO || enter) {
                receiveNow();
                return true;
            }
            return e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER;
        });
        get.addView(codeBox, gap(14));
        receive = button("Receive", true);
        receive.setOnClickListener(v -> receiveNow());
        get.addView(receive, gap(12));
        page.addView(get, gap(14));

        // Paired phones
        LinearLayout two = box();
        two.addView(text("Paired phones", 18, ink, true));
        two.addView(text("Pair two phones once, with one code. Until the time you pick is up, either can send to the "
                + "other without a code, while both are on the same Wi-Fi.", 15, soft, false), gap(4));
        pairList = column();
        two.addView(pairList);
        pairUp = button("Pair with another phone", false);
        pairUp.setOnClickListener(v -> choosePairing());
        two.addView(pairUp, gap(14));
        page.addView(two, gap(14));

        sameNetwork = new CheckBox(this);
        sameNetwork.setText("Same Wi-Fi only");
        sameNetwork.setTextSize(16);
        sameNetwork.setTextColor(ink);
        sameNetwork.setChecked(settings.getBoolean("local", true));
        sameNetwork.setMinHeight(dp(48));
        sameNetwork.setButtonTintList(ColorStateList.valueOf(accent));
        sameNetwork.setOnCheckedChangeListener((v, on) -> settings.edit().putBoolean("local", on).apply());
        page.addView(sameNetwork, gap(14));
        page.addView(text("On: both devices must be on the same network, and nothing goes to an outside server. "
                + "Off: fsend may use its public server to connect the two across the internet.", 14, soft, false));

        // What fsend said
        page.addView(text("What fsend said", 16, ink, true), gap(26));
        log = text("Nothing yet.", 13, soft, false);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        log.setDefaultFocusHighlightEnabled(false);
        log.setBackground(shape(card, line, 12));
        log.setPadding(dp(12), dp(12), dp(12), dp(12));
        page.addView(log, gap(8));
        Button copyLog = button("Copy all of it", false);
        copyLog.setOnClickListener(v -> copy("fsend output", String.join("\n", transfer.said)));
        page.addView(copyLog, gap(10));

        TextView credits = text("Credits and licenses", 15, accent, false);
        credits.setPadding(0, dp(14), 0, dp(14));
        credits.setOnClickListener(v -> showCredits());
        page.addView(credits, gap(14));

        setContentView(scroll);
        // Dark icons in the system bars on a light page, light icons on a dark one. Only after the page is set:
        // before that the window has no bars controller to ask.
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) {
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            bars.setSystemBarsAppearance(night ? 0 : light, light);
        }

        transfer.sweepLeftovers(this);
        transfer.watch(this);
        changed();
        askVersion();
        take(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        take(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        pairs.listen(this, true);   // hear paired phones while the app is on screen
        changed();
    }

    @Override
    protected void onStop() {
        visible = false;
        pairs.listen(this, false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        transfer.unwatch(this);   // the transfer itself goes on
        super.onDestroy();
    }

    // ---- what the person asks for --------------------------------------------------------------------------------

    private void choose() {
        if (transfer.working()) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, PICK);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK || result != RESULT_OK || data == null) return;
        List<Uri> picked = new ArrayList<>();
        ClipData many = data.getClipData();
        if (many != null) {
            for (int i = 0; i < many.getItemCount(); i++) add(picked, many.getItemAt(i).getUri());
        } else {
            add(picked, data.getData());
        }
        if (!picked.isEmpty() && transfer.sendFiles(this, picked, sameNetwork.isChecked())) askToNotify();
    }

    /** Something shared to Ssshare-wave from another app: files become a send, text becomes a note. */
    @SuppressWarnings("deprecation")   // the newer way to read these only exists from Android 13
    private void take(Intent i) {
        if (i == null) return;
        boolean one = Intent.ACTION_SEND.equals(i.getAction()), several = Intent.ACTION_SEND_MULTIPLE.equals(i.getAction());
        if (!one && !several) return;
        // Android hands the same request over again when it rebuilds the screen from "recent apps". Take it once.
        if ((i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        setIntent(new Intent(Intent.ACTION_MAIN));
        if (transfer.working()) {
            Toast.makeText(this, "A transfer is already running. Share again when it has finished.", Toast.LENGTH_LONG).show();
            return;
        }
        List<Uri> shared = new ArrayList<>();
        try {
            if (several) {
                ArrayList<Uri> all = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (all != null) for (Uri u : all) add(shared, u);
            } else {
                add(shared, (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM));
            }
        } catch (RuntimeException ignored) {
            // a request that does not hold what it says it holds
        }
        boolean started;
        if (!shared.isEmpty()) {
            started = transfer.sendFiles(this, shared, sameNetwork.isChecked());
        } else {
            CharSequence words = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
            started = words != null && transfer.sendText(this, words.toString(), sameNetwork.isChecked());
        }
        if (started) askToNotify();
        else Toast.makeText(this, "Nothing in that share that can be sent.", Toast.LENGTH_LONG).show();
    }

    /** Only documents handed over by Android's own sharing are taken, never a bare file path. */
    private static void add(List<Uri> to, Uri u) {
        if (u != null && "content".equals(u.getScheme())) to.add(u);
    }

    private void choosePairing() {
        if (transfer.working()) return;
        int[] hours = {24, 48, 168};
        new AlertDialog.Builder(this)
                .setTitle("Stay paired for")
                .setItems(new String[]{"24 hours", "48 hours", "A week"}, (d, which) -> {
                    if (transfer.pair(this, hours[which], sameNetwork.isChecked())) askToNotify();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** One row for each paired phone: its name, when the pairing ends, and a way to end it now. */
    private void drawPairs() {
        List<Pair> all = pairs.paired();
        StringBuilder sig = new StringBuilder();
        for (Pair p : all) sig.append(p.name).append('|').append(p.expires).append('\n');
        if (sig.toString().equals(pairsShown)) return;
        pairsShown = sig.toString();
        pairList.removeAllViews();
        DateFormat when = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        for (Pair p : all) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout words = column();
            words.addView(text(p.name, 16, ink, true));
            words.addView(text("until " + when.format(new Date(p.expires)), 14, soft, false));
            row.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
            Button end = button("Unpair", false);
            end.setPadding(dp(18), 0, dp(18), 0);
            end.setOnClickListener(v -> pairs.unpair(p));
            row.addView(end, new LinearLayout.LayoutParams(-2, -2));
            pairList.addView(row, gap(14));
        }
    }

    private void receiveNow() {
        String code = codeBox.getText().toString().trim();
        if (transfer.working()) return;
        if (code.isEmpty()) {
            codeBox.requestFocus();
            return;
        }
        InputMethodManager keys = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (keys != null) keys.hideSoftInputFromWindow(codeBox.getWindowToken(), 0);
        if (transfer.receive(this, code, sameNetwork.isChecked())) askToNotify();
    }

    /**
     * A transfer shows a notification while it runs, so it can be watched and stopped from outside the app.
     * Android asks the person first. Asked once; the transfer runs either way.
     */
    private void askToNotify() {
        if (Build.VERSION.SDK_INT < 33 || settings.getBoolean("asked", false)) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        settings.edit().putBoolean("asked", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY);
    }

    // ---- showing the transfer ------------------------------------------------------------------------------------

    /** Called on every change to the transfer: draw the screen from it. */
    @Override
    public void changed() {
        Transfer t = transfer;
        boolean working = t.working(), idle = t.phase == Transfer.Phase.IDLE;
        now.setVisibility(idle ? View.GONE : View.VISIBLE);
        status.setText(t.title);
        status.setTextColor(t.phase == Transfer.Phase.FAILED ? warn : ink);
        codeView.setText(t.code);
        codeView.setVisibility(t.code.isEmpty() ? View.GONE : View.VISIBLE);
        hint.setText(t.detail);
        hint.setVisibility(t.detail.isEmpty() ? View.GONE : View.VISIBLE);
        hint.setTextColor(t.note ? ink : soft);
        copyIt.setText(t.note ? "Copy the note" : "Copy the code");
        copyIt.setVisibility(!t.code.isEmpty() || t.note ? View.VISIBLE : View.GONE);
        bar.setVisibility(t.bar ? View.VISIBLE : View.GONE);
        bar.setIndeterminate(working && t.total <= 0);
        bar.setProgress(t.total > 0 ? (int) Math.min(1000, t.bytes * 1000 / t.total) : 0);
        amount.setText(t.amount);
        amount.setVisibility(t.amount.isEmpty() ? View.GONE : View.VISIBLE);
        stop.setVisibility(working && t.stoppable ? View.VISIBLE : View.GONE);
        yes.setVisibility(t.ask != null ? View.VISIBLE : View.GONE);
        no.setVisibility(t.ask != null ? View.VISIBLE : View.GONE);
        if (t.ask != null) {
            yes.setText(t.ask.yes);
            no.setText(t.ask.no);
        }
        boolean offered = !t.offerCode.isEmpty() && !working;
        if (offered && offerCard.getVisibility() != View.VISIBLE) scroll.post(() -> scroll.smoothScrollTo(0, 0));
        offerCard.setVisibility(offered ? View.VISIBLE : View.GONE);
        if (offered) offerText.setText(t.offerFrom + " is sending:\n" + (t.offerWhat.isEmpty() ? "something" : t.offerWhat));
        pairUp.setEnabled(!working);
        pairUp.setAlpha(working ? 0.45f : 1f);
        drawPairs();
        log.setText(t.said.isEmpty() ? "Nothing yet." : String.join("\n", t.said));

        pick.setEnabled(!working);
        receive.setEnabled(!working);
        codeBox.setEnabled(!working);
        sameNetwork.setEnabled(!working);
        pick.setAlpha(working ? 0.45f : 1f);
        receive.setAlpha(working ? 0.45f : 1f);

        if (working) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (working && shown != Transfer.Phase.WORKING) scroll.post(() -> scroll.smoothScrollTo(0, 0));
        // A code works once. After a receive that went well, clear it; after one that did not, keep it to fix or retry.
        boolean arrived = t.phase == Transfer.Phase.DONE && !t.sending && !t.title.equals("Stopped");
        if (shown == Transfer.Phase.WORKING && arrived) codeBox.setText("");
        shown = t.phase;
    }

    private void askVersion() {
        String build = "Test build";
        try {
            build += " " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
            // cannot happen for the app's own name
        }
        String me = build;
        if (!Fsend.program(this).canExecute()) {
            about.setText(me + ". fsend is missing from this install.");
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
                    if (s.startsWith("fsend ")) about.setText(me + ", running " + s);
                }

                @Override
                public void ended(int exit) {
                    if (exit != 0) {
                        about.setText(me + ". fsend did not start (exit " + exit + ").");
                        about.setTextColor(warn);
                    }
                }
            });
        } catch (Exception e) {
            about.setText(me + ". fsend did not start: " + e.getMessage());
            about.setTextColor(warn);
        }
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
