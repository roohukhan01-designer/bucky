package com.roohu.clouddrive;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Keeps the app alive while fast downloads run. */
public class FastDlService extends Service {
    private static final int NID = 4711;
    private Thread mon;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    private Notification build(String text, int pct) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("fastdl", "Downloads", NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
            b = new Notification.Builder(this, "fastdl");
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Roohu Cloud Player")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (pct >= 0) b.setProgress(100, pct, false);
        else b.setProgress(0, 0, true);
        return b.build();
    }

    private void fg(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NID, n);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        fg(build("Starting download...", -1));
        if (mon == null) {
            mon = new Thread(new Runnable() {
                public void run() {
                    int idle = 0;
                    while (true) {
                        int active = 0;
                        long done = 0, total = 0;
                        for (FastDl.Job j : FastDl.JOBS.values()) {
                            if (j.status == 1 || j.status == 2) {
                                active++;
                                done += j.done.get();
                                if (j.total > 0) total += j.total;
                            }
                        }
                        if (active == 0) {
                            if (++idle >= 2) break;
                        } else {
                            idle = 0;
                            int pct = total > 0 ? (int) (done * 100 / total) : -1;
                            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NID,
                                    build("Downloading " + active + " file(s)" + (pct >= 0 ? " - " + pct + "%" : ""), pct));
                        }
                        try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
                    }
                    stopForeground(true);
                    stopSelf();
                    mon = null;
                }
            });
            mon.start();
        }
        return START_NOT_STICKY;
    }
}
