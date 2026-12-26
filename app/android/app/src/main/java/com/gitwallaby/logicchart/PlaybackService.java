package com.gitwallaby.logicchart;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.media.AudioManager;
import android.view.KeyEvent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * 画面を消しても読み上げを続けるための前景サービス(g202612172319 アプリ化 g②)。
 * ・通知欄に「いま再生中のブロックの文」と 前へ/一時停止(再生)/次へ を出す
 * ・本文を最後まで読めるように、本文だけの通知(広げると全部出る。音は鳴らない)をもう1つ出す(g202612251130)
 * ・どちらの通知も音・振動なし。ウォッチへは転送しない(setLocalOnly)。ブロックが切り替わっても鳴らない(g202612262043)
 * ・再生中だけ CPU を眠らせない(部分的なウェイクロック)
 * ・他の音との重なり方(音声フォーカス): mix=何もしない / duck=小さくしてもらう(既定) / exclusive=他を止める
 */
public class PlaybackService extends Service {
    static final String CH = "lc_playback2";
    static final int NID = 4101;
    static final String CH_TEXT = "lc_text2";
    static final int NID_TEXT = 4102;
    static final String A_START = "lc.START";
    static final String A_STOP = "lc.STOP";
    static final String A_PLAY = "lc.PLAY";
    static final String A_PAUSE = "lc.PAUSE";
    static final String A_NEXT = "lc.NEXT";
    static final String A_PREV = "lc.PREV";

    static volatile boolean running = false;
    static volatile PlaybackService inst = null;
    static volatile String focusMode = "duck";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private String title = "ロジックチャート";
    private String text = "";
    private boolean playing = true;
    private boolean entered = false;
    /** 直前に本文の通知に出した中身(同じなら出し直さない) */
    private String shownText = null;
    private PowerManager.WakeLock wl;
    private AudioManager am;
    private AudioFocusRequest focusReq;
    private String heldMode = null;
    /** イヤホン・Bluetooth のボタンを受けるためのメディアセッション(g202612181739 ⑦) */
    private MediaSession session;
    /** 無音を鳴らし続けて、このアプリを『音を出しているアプリ』にする(イヤホンのボタンが、同時に鳴っている jazz radio などより先にこちらへ届くように) */
    private AudioTrack silent;
    /** 直前にイヤホンの再生/一時停止ボタンを受けた時刻(1回の押下が2回届いたときに打ち消し合わないようにする) */
    private long lastKeyAt = 0L;

    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(int change) {
            String s;
            if (change == AudioManager.AUDIOFOCUS_GAIN) s = "gain";
            else if (change == AudioManager.AUDIOFOCUS_LOSS) s = "loss";
            else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) s = "transient";
            else s = "duck";
            LcPlaybackPlugin.emitFocus(s);
        }
    };

    /** ページから呼ばれる。サービスが動いていなければ起動し、動いていれば内容だけ更新する */
    static void post(final Context c, final String t, final String x, final boolean p) {
        final PlaybackService s = inst;
        if (s != null) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    s.apply(t, x, p);
                }
            });
            return;
        }
        Intent i = new Intent(c, PlaybackService.class);
        i.setAction(A_START);
        i.putExtra("title", t);
        i.putExtra("text", x);
        i.putExtra("playing", p);
        c.startForegroundService(i);
    }

    static void end(final Context c) {
        final PlaybackService s = inst;
        if (s != null) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    s.shutdown();
                }
            });
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        running = true;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH, "読み上げ", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("カードの読み上げ中に、いま読んでいる文と操作ボタンを出します");
        quiet(ch);
        nm.createNotificationChannel(ch);
        // 本文だけの通知は重要度を最低にする(更新しても音・振動が出ない)
        NotificationChannel ct = new NotificationChannel(CH_TEXT, "読み上げの本文", NotificationManager.IMPORTANCE_MIN);
        quiet(ct);
        ct.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ct);
        // 通知の種類の設定はあとから変えられないので、前の版の種類は消して作り直す
        nm.deleteNotificationChannel("lc_playback");
        nm.deleteNotificationChannel("lc_text");
        try {
            session = new MediaSession(this, "logicchart");
            session.setCallback(new MediaSession.Callback() {
                /*
                 * g202612231658 ①: イヤホンの『再生』『一時停止』は、どちらが届いても「いまの逆」にする。
                 * 一時停止中も無音を流しているので、イヤホン側は「まだ再生中」と思い込み、次に押しても『一時停止』を送ってくる。
                 * そのまま従うと何も起きず、何度も押すことになる。
                 */
                @Override
                @SuppressWarnings("deprecation")
                public boolean onMediaButtonEvent(Intent intent) {
                    KeyEvent ke = intent == null ? null : (KeyEvent) intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                    if (ke != null) {
                        int code = ke.getKeyCode();
                        if (code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                            if (ke.getAction() == KeyEvent.ACTION_DOWN && ke.getRepeatCount() == 0) {
                                long now = SystemClock.uptimeMillis();
                                if (now - lastKeyAt > 350L) {
                                    lastKeyAt = now;
                                    LcPlaybackPlugin.emit("toggle");
                                }
                            }
                            return true;
                        }
                    }
                    return super.onMediaButtonEvent(intent);
                }

                @Override
                public void onPlay() {
                    LcPlaybackPlugin.emit("play");
                }

                @Override
                public void onPause() {
                    LcPlaybackPlugin.emit("pause");
                }

                @Override
                public void onStop() {
                    LcPlaybackPlugin.emit("pause");
                }

                @Override
                public void onSkipToNext() {
                    LcPlaybackPlugin.emit("next");
                }

                @Override
                public void onSkipToPrevious() {
                    LcPlaybackPlugin.emit("prev");
                }
            });
        } catch (Exception e) {
            session = null;
        }
    }

    private static void quiet(NotificationChannel ch) {
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.enableLights(false);
    }

    /** セッションの状態(再生中/一時停止)と表示を更新し、イヤホンのボタンの宛先を自分にする */
    private void updateSession() {
        if (session == null) return;
        try {
            long acts = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            PlaybackState ps = new PlaybackState.Builder()
                    .setActions(acts)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                            PlaybackState.PLAYBACK_POSITION_UNKNOWN, playing ? 1f : 0f)
                    .build();
            session.setPlaybackState(ps);
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, oneLine(text))
                    .build());
            if (!session.isActive()) session.setActive(true);
        } catch (Exception e) {
            // セッションを更新できなくても再生は続ける
        }
    }

    private static String oneLine(String s) {
        return s.replace('\n', ' ');
    }

    /** ブロックの文を全部読める通知。広げると本文が出る */
    private void showText() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (text.length() == 0) {
                nm.cancel(NID_TEXT);
                shownText = null;
                return;
            }
            String now = title + "\n" + text;
            if (now.equals(shownText)) return;
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            nm.notify(NID_TEXT, new Notification.Builder(this, CH_TEXT)
                    .setSmallIcon(R.drawable.ic_stat_lc)
                    .setContentTitle(title)
                    .setContentText(oneLine(text))
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(content)
                    .setOnlyAlertOnce(true)
                    .setOngoing(true)
                    .setLocalOnly(true)
                    .setShowWhen(false)
                    .setGroup(CH_TEXT)
                    .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .build());
            shownText = now;
        } catch (Exception e) {
            // 本文の通知を出せなくても再生は続ける
        }
    }

    private void cancelText() {
        ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NID_TEXT);
        shownText = null;
    }

    private void startSilent() {
        if (silent != null) return;
        try {
            AudioAttributes aa = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            AudioFormat af = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(8000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            byte[] zero = new byte[16000];
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(aa)
                    .setAudioFormat(af)
                    .setBufferSizeInBytes(zero.length)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            t.write(zero, 0, zero.length);
            t.setLoopPoints(0, 8000, -1);
            t.play();
            silent = t;
        } catch (Exception e) {
            silent = null;
        }
    }

    private void stopSilent() {
        if (silent == null) return;
        try {
            silent.stop();
        } catch (Exception e) {
            // 止められなくても手放す
        }
        try {
            silent.release();
        } catch (Exception e) {
            // 何もしない
        }
        silent = null;
    }

    @Override
    public int onStartCommand(Intent in, int flags, int startId) {
        String a = in == null ? null : in.getAction();
        if (A_START.equals(a)) {
            title = nz(in.getStringExtra("title"), "ロジックチャート");
            text = nz(in.getStringExtra("text"), "");
            playing = in.getBooleanExtra("playing", true);
            enter();
            sync();
        } else if (A_STOP.equals(a)) {
            shutdown();
        } else if (A_PLAY.equals(a)) {
            LcPlaybackPlugin.emit("play");
        } else if (A_PAUSE.equals(a)) {
            LcPlaybackPlugin.emit("pause");
        } else if (A_NEXT.equals(a)) {
            LcPlaybackPlugin.emit("next");
        } else if (A_PREV.equals(a)) {
            LcPlaybackPlugin.emit("prev");
        } else if (!entered) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private static String nz(String s, String d) {
        return s == null || s.length() == 0 ? d : s;
    }

    private void apply(String t, String x, boolean p) {
        title = nz(t, "ロジックチャート");
        text = nz(x, "");
        playing = p;
        if (!entered) enter();
        else ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(NID, build());
        sync();
    }

    private void enter() {
        Notification n = build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(NID, n);
        entered = true;
        startSilent();
        updateSession();
    }

    /** 再生中だけウェイクロックと音声フォーカスを持つ。一時停止のあいだは手放す(通知は残る) */
    private void sync() {
        updateSession();
        showText();
        if (playing) {
            if (wl == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "logicchart:play");
                wl.setReferenceCounted(false);
            }
            if (!wl.isHeld()) wl.acquire(4L * 60L * 60L * 1000L);
            String m = focusMode;
            if (heldMode == null || !heldMode.equals(m)) requestFocus(m);
        } else {
            if (wl != null && wl.isHeld()) wl.release();
            abandonFocus();
        }
    }

    private void requestFocus(String m) {
        abandonFocus();
        heldMode = m;
        if ("mix".equals(m)) return;
        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        int gain = "exclusive".equals(m) ? AudioManager.AUDIOFOCUS_GAIN : AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK;
        AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
        focusReq = new AudioFocusRequest.Builder(gain)
                .setAudioAttributes(aa)
                .setOnAudioFocusChangeListener(focusListener)
                .build();
        am.requestAudioFocus(focusReq);
    }

    private void abandonFocus() {
        if (am != null && focusReq != null) am.abandonAudioFocusRequest(focusReq);
        focusReq = null;
        heldMode = null;
    }

    private PendingIntent act(String a, int code) {
        Intent i = new Intent(this, PlaybackService.class);
        i.setAction(a);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Action action(int icon, String label, String a, int code) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, act(a, code)).build();
    }

    private Notification build() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat_lc)
                .setContentTitle(title)
                .setContentText(oneLine(text))
                .setContentIntent(content)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setLocalOnly(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT);
        b.addAction(action(android.R.drawable.ic_media_previous, "前へ", A_PREV, 1));
        if (playing) b.addAction(action(android.R.drawable.ic_media_pause, "一時停止", A_PAUSE, 2));
        else b.addAction(action(android.R.drawable.ic_media_play, "再生", A_PLAY, 2));
        b.addAction(action(android.R.drawable.ic_media_next, "次へ", A_NEXT, 3));
        Notification.MediaStyle ms = new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2);
        if (session != null) ms.setMediaSession(session.getSessionToken());
        b.setStyle(ms);
        return b.build();
    }

    void shutdown() {
        if (wl != null && wl.isHeld()) wl.release();
        abandonFocus();
        entered = false;
        stopSilent();
        cancelText();
        try {
            if (session != null) session.setActive(false);
        } catch (Exception e) {
            // 何もしない
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        shutdown();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (wl != null && wl.isHeld()) wl.release();
        abandonFocus();
        stopSilent();
        cancelText();
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
            }
        } catch (Exception e) {
            // 何もしない
        }
        session = null;
        running = false;
        inst = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
