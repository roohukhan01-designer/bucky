package com.roohu.clouddrive;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Multi-connection downloader. TeraBox slows down one connection, so we open many. */
public class FastDl {
    static final int THREADS = 8;
    static final long CHUNK = 4L * 1024 * 1024;
    static final long BASE = 1000000000L;
    static final AtomicLong IDS = new AtomicLong(BASE);
    static final ConcurrentHashMap<Long, Job> JOBS = new ConcurrentHashMap<>();
    private static boolean loaded = false;

    static class Job {
        long id;
        String name, url, cookie, ua, referer;
        volatile int status = 1; // 1 waiting, 2 running, 8 done, 16 failed
        volatile long total = -1;
        final AtomicLong done = new AtomicLong(0);
        volatile String error = "";
        volatile String uri;
        volatile boolean cancel = false;
    }

    static synchronized void loadHistory(Context ctx) {
        if (loaded) return;
        loaded = true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences("fastdl", Context.MODE_PRIVATE);
            JSONArray a = new JSONArray(sp.getString("done", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Job j = new Job();
                j.id = IDS.incrementAndGet();
                j.name = o.optString("name");
                j.uri = o.optString("uri");
                j.total = o.optLong("total", -1);
                j.done.set(Math.max(0, j.total));
                j.status = 8;
                JOBS.put(j.id, j);
            }
        } catch (Exception e) {
        }
    }

    static synchronized void saveHistory(Context ctx) {
        try {
            List<Job> l = new ArrayList<>(JOBS.values());
            Collections.sort(l, (x, y) -> Long.compare(x.id, y.id));
            JSONArray a = new JSONArray();
            for (Job j : l) {
                if (j.status == 8 && j.uri != null && !j.uri.isEmpty()) {
                    JSONObject o = new JSONObject();
                    o.put("name", j.name);
                    o.put("uri", j.uri);
                    o.put("total", j.total);
                    a.put(o);
                }
            }
            ctx.getSharedPreferences("fastdl", Context.MODE_PRIVATE).edit().putString("done", a.toString()).apply();
        } catch (Exception e) {
        }
    }

    static List<Job> list(Context ctx) {
        loadHistory(ctx);
        List<Job> l = new ArrayList<>(JOBS.values());
        Collections.sort(l, (x, y) -> Long.compare(y.id, x.id));
        return l;
    }

    static void remove(Context ctx, long id) {
        Job j = JOBS.remove(id);
        if (j == null) return;
        j.cancel = true;
        try {
            if (j.uri != null && !j.uri.isEmpty()) {
                Uri u = Uri.parse(j.uri);
                if ("content".equals(u.getScheme())) ctx.getContentResolver().delete(u, null, null);
                else if (u.getPath() != null) new File(u.getPath()).delete();
            }
        } catch (Exception e) {
        }
        saveHistory(ctx);
    }

    static long start(Context ctx, String url, String name, String cookie, String ua, String referer) {
        final Context app = ctx.getApplicationContext();
        loadHistory(app);
        final Job j = new Job();
        j.id = IDS.incrementAndGet();
        j.name = clean(name);
        j.url = url;
        j.cookie = cookie;
        j.ua = ua;
        j.referer = referer;
        JOBS.put(j.id, j);
        try {
            Intent si = new Intent(app, FastDlService.class);
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(si);
            else app.startService(si);
        } catch (Exception e) {
        }
        new Thread(() -> run(app, j)).start();
        return j.id;
    }

    private static String clean(String n) {
        if (n == null || n.isEmpty()) n = "video_" + System.currentTimeMillis();
        return n.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private static String mime(String name) {
        try {
            int i = name.lastIndexOf('.');
            if (i > 0) {
                String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(i + 1).toLowerCase());
                if (m != null) return m;
            }
        } catch (Exception e) {
        }
        return "application/octet-stream";
    }

    private static HttpURLConnection open(String u, Job j) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("User-Agent", (j.ua != null && !j.ua.isEmpty()) ? j.ua : "Mozilla/5.0");
        if (j.cookie != null && !j.cookie.isEmpty()) c.setRequestProperty("Cookie", j.cookie);
        if (j.referer != null && !j.referer.isEmpty()) c.setRequestProperty("Referer", j.referer);
        return c;
    }

    private static void write(FileChannel ch, byte[] b, int n, long pos) throws Exception {
        ByteBuffer bb = ByteBuffer.wrap(b, 0, n);
        long p = pos;
        while (bb.hasRemaining()) p += ch.write(bb, p);
    }

    private static void run(Context ctx, Job j) {
        ContentResolver cr = ctx.getContentResolver();
        Uri mediaUri = null;
        File outFile = null;
        ParcelFileDescriptor pfd = null;
        FileOutputStream fos = null;
        FileChannel ch = null;
        boolean ok = false;
        try {
            j.status = 2;
            String cur = j.url;
            long total = -1;
            boolean ranges = false, probed = false;
            for (int hop = 0; hop < 10 && !probed; hop++) {
                HttpURLConnection c = open(cur, j);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("Range", "bytes=0-0");
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    if (loc == null) throw new Exception("Bad redirect");
                    cur = new URL(new URL(cur), loc).toString();
                    continue;
                }
                if (code == 206) {
                    String r = c.getHeaderField("Content-Range");
                    if (r != null && r.indexOf('/') > 0) {
                        try {
                            total = Long.parseLong(r.substring(r.indexOf('/') + 1).trim());
                            ranges = total > 0;
                        } catch (Exception e) {
                        }
                    }
                } else if (code == 200) {
                    total = c.getContentLengthLong();
                } else {
                    c.disconnect();
                    throw new Exception("Server said " + code + ((code == 401 || code == 403) ? ". Log in to TeraBox again." : ""));
                }
                c.disconnect();
                probed = true;
            }
            if (!probed) throw new Exception("Too many redirects");
            j.total = total;
            final String fu = cur;

            // make the output file
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, j.name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime(j.name));
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                mediaUri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (mediaUri == null) throw new Exception("Cannot create file in Downloads");
                pfd = cr.openFileDescriptor(mediaUri, "rw");
                fos = new FileOutputStream(pfd.getFileDescriptor());
            } else {
                File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                dir.mkdirs();
                outFile = new File(dir, j.name);
                fos = new FileOutputStream(outFile, false);
            }
            ch = fos.getChannel();
            final FileChannel fch = ch;

            if (ranges) {
                final long tot = total;
                int n = (int) Math.min(THREADS, (tot + CHUNK - 1) / CHUNK);
                final AtomicLong next = new AtomicLong(0);
                final AtomicReference<String> fail = new AtomicReference<>(null);
                List<Thread> ts = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    Thread t = new Thread(() -> worker(j, fu, fch, tot, next, fail));
                    t.start();
                    ts.add(t);
                }
                for (Thread t : ts) t.join();
                if (fail.get() != null) throw new Exception(fail.get());
            } else {
                single(j, fu, fch);
            }
            if (j.cancel) throw new Exception("Cancelled");
            ok = true;
        } catch (Exception e) {
            j.error = String.valueOf(e.getMessage());
        } finally {
            try { if (ch != null) ch.close(); } catch (Exception e) { }
            try { if (fos != null) fos.close(); } catch (Exception e) { }
            try { if (pfd != null) pfd.close(); } catch (Exception e) { }
        }

        try {
            if (ok && !j.cancel) {
                if (mediaUri != null) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    cr.update(mediaUri, v, null, null);
                    j.uri = mediaUri.toString();
                } else if (outFile != null) {
                    j.uri = Uri.fromFile(outFile).toString();
                }
                if (j.total <= 0) j.total = j.done.get();
                j.status = 8;
                saveHistory(ctx);
            } else {
                if (mediaUri != null) cr.delete(mediaUri, null, null);
                if (outFile != null) outFile.delete();
                j.status = 16;
                if (j.error == null || j.error.isEmpty()) j.error = "Failed";
            }
        } catch (Exception e) {
            j.status = 16;
            j.error = String.valueOf(e.getMessage());
        }
    }

    private static void single(Job j, String u, FileChannel ch) throws Exception {
        HttpURLConnection c = open(u, j);
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new Exception("Server said " + code);
        }
        InputStream in = c.getInputStream();
        byte[] buf = new byte[65536];
        int r;
        long pos = 0;
        while (!j.cancel && (r = in.read(buf)) > 0) {
            write(ch, buf, r, pos);
            pos += r;
            j.done.addAndGet(r);
        }
        in.close();
        c.disconnect();
        if (!j.cancel && j.total > 0 && pos < j.total) throw new Exception("Connection dropped");
    }

    private static void worker(Job j, String u, FileChannel ch, long tot, AtomicLong next, AtomicReference<String> fail) {
        byte[] buf = new byte[65536];
        while (!j.cancel && fail.get() == null) {
            long start = next.getAndIncrement() * CHUNK;
            if (start >= tot) return;
            long end = Math.min(tot - 1, start + CHUNK - 1);
            long pos = start;
            int tries = 0;
            while (pos <= end && !j.cancel && fail.get() == null) {
                long before = pos;
                try {
                    HttpURLConnection c = open(u, j);
                    c.setRequestProperty("Range", "bytes=" + pos + "-" + end);
                    int code = c.getResponseCode();
                    if (code != 206) {
                        c.disconnect();
                        throw new Exception("Server said " + code);
                    }
                    InputStream in = c.getInputStream();
                    int r;
                    while (pos <= end && !j.cancel && (r = in.read(buf, 0, (int) Math.min(buf.length, end - pos + 1))) > 0) {
                        write(ch, buf, r, pos);
                        pos += r;
                        j.done.addAndGet(r);
                    }
                    in.close();
                    c.disconnect();
                } catch (Exception e) {
                    if (pos == before) tries++;
                    else tries = 0;
                    if (tries > 5) {
                        fail.compareAndSet(null, String.valueOf(e.getMessage()));
                        return;
                    }
                    try { Thread.sleep(800L * Math.max(1, tries)); } catch (InterruptedException ie) { return; }
                    continue;
                }
                if (pos == before) {
                    if (++tries > 5) {
                        fail.compareAndSet(null, "Download stopped early");
                        return;
                    }
                    try { Thread.sleep(800L * tries); } catch (InterruptedException ie) { return; }
                } else {
                    tries = 0;
                }
            }
        }
    }
}
