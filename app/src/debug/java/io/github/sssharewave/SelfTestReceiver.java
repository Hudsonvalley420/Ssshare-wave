package io.github.sssharewave;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;

/**
 * For the workflow's test, in the test build only: plays "the other device" for whatever the app is sending right
 * now. It reads the code the app is showing, receives with a second fsend, and logs what arrived.
 *
 * It is started by a broadcast, not by opening a screen, so it can run while the app is in the background and the
 * emulated phone is dozing. That is how the test checks that a transfer survives being left alone.
 */
public class SelfTestReceiver extends BroadcastReceiver {

    private static final String TAG = "SWAVE_TEST";

    @Override
    public void onReceive(Context context, Intent intent) {
        Context c = context.getApplicationContext();
        String action = intent.getAction() == null ? "" : intent.getAction();
        if (action.endsWith(".OTHER_OFFER")) {
            OtherPhone.offer(c);
            return;
        }
        if (action.endsWith(".OTHER_SEND")) {
            OtherPhone.send(c);
            return;
        }
        if (action.endsWith(".OTHER_TAKE_OFFER")) {
            OtherPhone.takeOffer(c);
            return;
        }
        Transfer t = Transfer.get();
        Log.i(TAG, "CATCH STATE phase=" + t.phase + " visible=" + MainActivity.visible + " title=" + t.title);
        String code = t.code;
        if (code.isEmpty()) {
            Log.i(TAG, "CATCH NO CODE");
            return;
        }
        File into = new File(c.getCacheDir(), "selftest-catch");
        SelfTest.wipe(into);
        into.mkdirs();
        try {
            Fsend.start(c, Fsend.toReceive(into, true), code, new Fsend.Watcher() {
                JSONObject done;

                @Override
                public void event(JSONObject e) {
                    if (e.optString("event").equals("done")) done = e;
                }

                @Override
                public void said(String s) {
                    Log.i(TAG, "catch| " + s);
                }

                @Override
                public void ended(int exit) {
                    try {
                        File[] got = into.listFiles();
                        if (got != null) for (File f : got) if (f.isFile()) Log.i(TAG, "CATCH FILE " + f.getName() + " " + SelfTest.sha(f));
                        if (done != null && !done.optString("text").isEmpty()) Log.i(TAG, "CATCH TEXT " + done.optString("text"));
                    } catch (Exception e) {
                        Log.i(TAG, "CATCH PROBLEM " + e);
                    }
                    Log.i(TAG, "CATCH DONE " + (exit == 0 && done != null && done.optBoolean("ok"))
                            + " visible=" + MainActivity.visible);
                }
            });
        } catch (Exception e) {
            Log.i(TAG, "CATCH PROBLEM " + e);
        }
    }
}
