package io.github.sssharewave;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Keeps a transfer alive when the app is left or the screen goes dark.
 *
 * Android stops apps it cannot see, and lets the phone doze, unless the app shows a notification saying what it is
 * doing. This service is that notification: it runs for exactly as long as {@link Transfer} is working, shows the
 * progress and a Stop button, and holds the phone awake meanwhile. The transfer itself lives in Transfer.
 */
public class TransferService extends Service implements Transfer.Watcher {

    private static final String STOP = "io.github.sssharewave.STOP";
    private static final String RUNNING = "running", RESULTS = "results";   // notification channels
    private static final int ONGOING = 1, RESULT = 2;

    private PowerManager.WakeLock awake;
    private WifiManager.WifiLock wifi;
    private final Handler main = new Handler(Looper.getMainLooper());
    private long lastShown;
    private boolean ended, waiting;

    static void start(Context c) {
        c.startForegroundService(new Intent(c, TransferService.class));
    }

    @Override
    @SuppressWarnings("deprecation")   // the Wi-Fi setting below still helps on Android 12 and 13; later versions manage it themselves
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel running = new NotificationChannel(RUNNING, "Transfer in progress", NotificationManager.IMPORTANCE_LOW);
        running.setShowBadge(false);
        nm.createNotificationChannel(running);
        nm.createNotificationChannel(new NotificationChannel(RESULTS, "Transfer finished", NotificationManager.IMPORTANCE_DEFAULT));

        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sssharewave:transfer");
        awake.setReferenceCounted(false);
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sssharewave:transfer");
            wifi.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Transfer t = Transfer.get();
        if (intent != null && STOP.equals(intent.getAction())) {
            t.stop();
            if (!t.working()) stopSelf();
            return START_NOT_STICKY;
        }
        // Android requires the notification to be up within seconds of being asked to start, whatever happens next.
        startForeground(ONGOING, ongoing(t), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        getSystemService(NotificationManager.class).cancel(RESULT);
        ended = false;
        // fsend gives up on a code after an hour; a little longer than that covers the transfer that follows.
        awake.acquire(3 * 60 * 60 * 1000L);
        if (wifi != null) wifi.acquire();
        t.watch(this);
        changed();
        return START_NOT_STICKY;
    }

    /** Called on every change to the transfer. */
    @Override
    public void changed() {
        Transfer t = Transfer.get();
        if (t.working()) {
            // Android drops notification updates that come too fast, so space them out, and make sure the last
            // change before a quiet spell still gets shown.
            long now = System.currentTimeMillis();
            if (now - lastShown < 700) {
                if (!waiting) {
                    waiting = true;
                    main.postDelayed(() -> {
                        waiting = false;
                        changed();
                    }, 700 - (now - lastShown));
                }
                return;
            }
            lastShown = now;
            getSystemService(NotificationManager.class).notify(ONGOING, ongoing(t));
            return;
        }
        if (ended) return;
        ended = true;
        t.unwatch(this);
        stopForeground(STOP_FOREGROUND_REMOVE);
        // If the person is looking at the app, the screen already says how it went.
        if (!MainActivity.visible && t.phase != Transfer.Phase.IDLE && !t.title.equals("Stopped")) {
            Notification.Builder b = new Notification.Builder(this, RESULTS)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(t.title)
                    .setContentText(t.note ? "Open the app to read it." : firstLine(t.detail))
                    .setAutoCancel(true)
                    .setContentIntent(open());
            getSystemService(NotificationManager.class).notify(RESULT, b.build());
        }
        stopSelf();
    }

    private Notification ongoing(Transfer t) {
        Notification.Builder b = new Notification.Builder(this, RUNNING)
                .setSmallIcon(R.drawable.ic_stat)
                // The code stays out of the notification: notifications can show on a locked screen.
                .setContentTitle(t.title.isEmpty() ? "Working…" : t.title)
                .setContentText(t.amount)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(open());
        if (t.bar) b.setProgress(1000, t.total > 0 ? (int) Math.min(1000, t.bytes * 1000 / t.total) : 0, t.total <= 0);
        if (t.stoppable) {
            PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, TransferService.class).setAction(STOP),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        }
        return b.build();
    }

    private PendingIntent open() {
        Intent i = new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static String firstLine(String s) {
        int n = s.indexOf('\n');
        return n < 0 ? s : s.substring(0, n);
    }

    /**
     * Android allows this kind of background work a set number of hours a day, and says so here when they are used
     * up. The service then has to step back at once; the transfer goes on for as long as Android leaves the app alone.
     */
    @Override
    public void onTimeout(int startId, int type) {
        Transfer.get().unwatch(this);
        ended = true;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        Transfer.get().unwatch(this);
        main.removeCallbacksAndMessages(null);
        if (awake.isHeld()) awake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
