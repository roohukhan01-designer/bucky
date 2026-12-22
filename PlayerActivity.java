package com.roohu.clouddrive;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

public class PlayerActivity extends Activity {
    private ExoPlayer player;
    private PlayerView pv;
    private LinearLayout bar, errBox;
    private TextView errText, titleTv, hud;
    private Button speedBtn, resizeBtn;
    private String token, cookie, ua, referer;
    private final List<String> urls = new ArrayList<>();
    private final List<String> titles = new ArrayList<>();
    private final List<String> keys = new ArrayList<>();
    private int startIndex = 0;
    private long resumeAt = -1;
    private int resumeIndex = -1;

    private final float[] speeds = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private int speedI = 2;
    private final int[] modes = {AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM, AspectRatioFrameLayout.RESIZE_MODE_FILL};
    private final String[] modeNames = {"Fit", "Zoom", "Fill"};
    private int modeI = 0;

    private GestureDetector gd;
    private int swipeMode = 0;
    private float brightness = -1f, volF = -1f;
    private AudioManager am;
    private int maxVol = 15;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable hideHud = new Runnable() {
        public void run() { hud.setVisibility(View.GONE); }
    };
    private final Runnable saver = new Runnable() {
        public void run() {
            saveProgress();
            h.postDelayed(this, 3000);
        }
    };

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private Button mk(String t, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(4);
        b.setLayoutParams(lp);
        return b;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        token = getIntent().getStringExtra("token");
        cookie = getIntent().getStringExtra("cookie");
        ua = getIntent().getStringExtra("ua");
        referer = getIntent().getStringExtra("referer");
        String url = getIntent().getStringExtra("url");
        String title = getIntent().getStringExtra("title");
        String key = getIntent().getStringExtra("key");
        if (title == null || title.isEmpty()) title = "video";
        if (key == null || key.isEmpty()) key = url;
        String queue = getIntent().getStringExtra("queue");
        startIndex = getIntent().getIntExtra("index", 0);
        boolean gotQueue = false;
        if (queue != null && !queue.isEmpty() && !"null".equals(queue)) {
            try {
                JSONArray a = new JSONArray(queue);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    urls.add(o.getString("url"));
                    titles.add(o.optString("title", "video"));
                    keys.add(o.optString("key", o.getString("url")));
                }
                gotQueue = urls.size() > 0;
            } catch (Exception e) {
                urls.clear(); titles.clear(); keys.clear();
            }
        }
        if (!gotQueue) {
            urls.add(url);
            titles.add(title);
            keys.add(key);
            startIndex = 0;
        }
        if (startIndex < 0 || startIndex >= urls.size()) startIndex = 0;

        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        maxVol = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        pv = new PlayerView(this);
        root.addView(pv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xAA000000);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));
        Button back = mk("\u2190", new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        titleTv = new TextView(this);
        titleTv.setText(titles.get(startIndex));
        titleTv.setTextColor(Color.WHITE);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setPadding(dp(8), 0, dp(8), 0);
        speedBtn = mk("1x", new View.OnClickListener() {
            public void onClick(View v) {
                speedI = (speedI + 1) % speeds.length;
                applySpeed();
                showHud("Speed " + speeds[speedI] + "x");
            }
        });
        resizeBtn = mk("Fit", new View.OnClickListener() {
            public void onClick(View v) {
                modeI = (modeI + 1) % modes.length;
                pv.setResizeMode(modes[modeI]);
                resizeBtn.setText(modeNames[modeI]);
            }
        });
        bar.addView(back);
        bar.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(speedBtn);
        bar.addView(resizeBtn);
        boolean anyHttp = false;
        for (String u : urls) if (u != null && u.startsWith("http")) anyHttp = true;
        if (anyHttp) {
            bar.addView(mk("\u2B07", new View.OnClickListener() {
                public void onClick(View v) { startDownload(); }
            }));
        }
        root.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        hud = new TextView(this);
        hud.setTextColor(Color.WHITE);
        hud.setTextSize(22);
        hud.setBackgroundColor(0xAA000000);
        hud.setPadding(dp(18), dp(10), dp(18), dp(10));
        hud.setVisibility(View.GONE);
        root.addView(hud, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        errBox = new LinearLayout(this);
        errBox.setOrientation(LinearLayout.VERTICAL);
        errBox.setGravity(Gravity.CENTER);
        errBox.setPadding(dp(24), dp(24), dp(24), dp(24));
        errBox.setVisibility(View.GONE);
        errText = new TextView(this);
        errText.setTextColor(0xFFFF8A8A);
        errText.setTextSize(16);
        errText.setGravity(Gravity.CENTER);
        Button retry = new Button(this);
        retry.setText("Try again");
        retry.setAllCaps(false);
        retry.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { start(); }
        });
        errBox.addView(errText);
        errBox.addView(retry);
        root.addView(errBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        setContentView(root);

        pv.setControllerVisibilityListener(new PlayerView.ControllerVisibilityListener() {
            @Override
            public void onVisibilityChanged(int visibility) {
                bar.setVisibility(visibility);
            }
        });

        gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                int w = pv.getWidth(), hh = pv.getHeight();
                if (player == null || e.getY() < hh * 0.15f || e.getY() > hh * 0.8f) return false;
                long d = e.getX() < w / 2f ? -10000 : 10000;
                long np = Math.max(0, player.getCurrentPosition() + d);
                long dur = player.getDuration();
                if (dur > 0) np = Math.min(np, dur);
                player.seekTo(np);
                showHud(d < 0 ? "\u23EA 10s" : "10s \u23E9");
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (e1 == null) return false;
                int w = pv.getWidth(), hh = Math.max(1, pv.getHeight());
                if (swipeMode == 0) {
                    if (Math.abs(dy) > Math.abs(dx) * 1.5f && e1.getY() > hh * 0.15f && e1.getY() < hh * 0.8f)
                        swipeMode = e1.getX() < w / 2f ? 1 : 2;
                    else swipeMode = -1;
                }
                float frac = dy / hh * 1.5f;
                if (swipeMode == 1) {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    if (brightness < 0) brightness = lp.screenBrightness >= 0 ? lp.screenBrightness : 0.5f;
                    brightness = Math.max(0.02f, Math.min(1f, brightness + frac));
                    lp.screenBrightness = brightness;
                    getWindow().setAttributes(lp);
                    showHud("\u2600 " + Math.round(brightness * 100) + "%");
                    return true;
                } else if (swipeMode == 2) {
                    if (volF < 0) volF = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    volF = Math.max(0f, Math.min((float) maxVol, volF + frac * maxVol));
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(volF), 0);
                    showHud("\uD83D\uDD0A " + Math.round(volF * 100f / maxVol) + "%");
                    return true;
                }
                return false;
            }
        });

        start();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) swipeMode = 0;
        if (gd != null) gd.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    private void showHud(String t) {
        hud.setText(t);
        hud.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideHud);
        h.postDelayed(hideHud, 800);
    }

    private void applySpeed() {
        speedBtn.setText(speeds[speedI] == 1f ? "1x" : speeds[speedI] + "x");
        if (player != null) player.setPlaybackParameters(new PlaybackParameters(speeds[speedI]));
    }

    private void startDownload() {
        try {
            int i = player != null ? player.getCurrentMediaItemIndex() : startIndex;
            if (i < 0 || i >= urls.size()) i = 0;
            String u = urls.get(i), t = titles.get(i);
            if (cookie != null && !cookie.isEmpty()) FastDl.start(this, u, t, cookie, ua, referer);
            else NativePlayerPlugin.enqueue(this, u, t, token, cookie, ua, referer);
            Toast.makeText(this, "Download started. See the Saved tab in the app.", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Download failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private SharedPreferences sp() {
        return getSharedPreferences("pos", Context.MODE_PRIVATE);
    }

    private void saveProgress() {
        try {
            if (player == null) return;
            int st = player.getPlaybackState();
            if (st == Player.STATE_IDLE) return;
            int i = player.getCurrentMediaItemIndex();
            if (i < 0 || i >= keys.size()) return;
            long d = player.getDuration();
            long p = player.getCurrentPosition();
            if (d <= 0 || p < 0) return;
            if (st == Player.STATE_ENDED) p = d;
            sp().edit().putLong("p_" + keys.get(i), p).putLong("d_" + keys.get(i), d).apply();
        } catch (Exception e) {
        }
    }

    private void start() {
        errBox.setVisibility(View.GONE);
        int idx = startIndex;
        long pos = -1;
        if (player != null) {
            resumeAt = player.getCurrentPosition();
            resumeIndex = player.getCurrentMediaItemIndex();
            player.release();
            player = null;
        }
        if (resumeIndex >= 0 && resumeIndex < urls.size()) {
            idx = resumeIndex;
            pos = resumeAt;
        } else {
            long p = sp().getLong("p_" + keys.get(idx), 0);
            long d = sp().getLong("d_" + keys.get(idx), 0);
            if (p > 5000 && (d <= 0 || p < d - 15000)) pos = p;
        }

        Map<String, String> hd = new HashMap<>();
        if (token != null && !token.isEmpty()) hd.put("Authorization", "Bearer " + token);
        if (cookie != null && !cookie.isEmpty()) hd.put("Cookie", cookie);
        if (referer != null && !referer.isEmpty()) hd.put("Referer", referer);
        DefaultHttpDataSource.Factory df = new DefaultHttpDataSource.Factory()
                .setDefaultRequestProperties(hd)
                .setConnectTimeoutMs(20000)
                .setReadTimeoutMs(30000)
                .setAllowCrossProtocolRedirects(true);
        if (ua != null && !ua.isEmpty()) df.setUserAgent(ua);
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this).setEnableDecoderFallback(true);
        player = new ExoPlayer.Builder(this, rf)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, df)))
                .build();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(PlaybackException e) {
                errText.setText(explain(e));
                errBox.setVisibility(View.VISIBLE);
                bar.setVisibility(View.VISIBLE);
            }

            @Override
            public void onMediaItemTransition(MediaItem item, int reason) {
                int i = player.getCurrentMediaItemIndex();
                if (i >= 0 && i < titles.size()) titleTv.setText(titles.get(i));
            }
        });
        pv.setPlayer(player);
        pv.setResizeMode(modes[modeI]);
        List<MediaItem> list = new ArrayList<>();
        for (int i = 0; i < urls.size(); i++) {
            list.add(new MediaItem.Builder()
                    .setUri(urls.get(i))
                    .setMediaId(keys.get(i))
                    .setMediaMetadata(new MediaMetadata.Builder().setTitle(titles.get(i)).build())
                    .build());
        }
        titleTv.setText(titles.get(idx));
        if (pos > 0) player.setMediaItems(list, idx, pos);
        else player.setMediaItems(list, idx, 0L);
        player.setPlaybackParameters(new PlaybackParameters(speeds[speedI]));
        player.prepare();
        player.play();
        h.removeCallbacks(saver);
        h.postDelayed(saver, 3000);
    }

    private String explain(PlaybackException e) {
        Throwable c = e.getCause();
        if (c instanceof HttpDataSource.InvalidResponseCodeException) {
            int code = ((HttpDataSource.InvalidResponseCodeException) c).responseCode;
            if (code == 401) return "Login expired (401). Log out, log in again, and try again.";
            if (code == 403) return "Access blocked (403). Log in again. If it still fails, this file may have too many views. Try later.";
            if (code == 404) return "File not found (404).";
            if (code == 429) return "Too many requests (429). Wait a few minutes and try again.";
            return "Server error " + code + ".";
        }
        if (c instanceof HttpDataSource.HttpDataSourceException) {
            return "Network problem. Check your internet and tap Try again.";
        }
        switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
                return "This video format is not supported on this phone. Download it and open it with another player.";
            default:
                return "Cannot play this video (" + e.getErrorCodeName() + ").";
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        saveProgress();
        if (player != null) player.pause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        saveProgress();
        h.removeCallbacksAndMessages(null);
        if (player != null) player.release();
    }
}
