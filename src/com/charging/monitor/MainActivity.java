package com.charging.monitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Charging Monitor (root).
 * Sumber utama: /sys/charger/charger_sysfs (dibaca lewat `su -c`).
 * Pelengkap baterai (%/V/suhu): /sys/class/power_supply/battery via su yang sama.
 */
public class MainActivity extends Activity {

    private static final String CHARGER_DIR = "/sys/charger/charger_sysfs";
    private static final String BATTERY_DIR = "/sys/class/power_supply/battery";
    private static final String CHARGER_PS_DIR = "/sys/class/power_supply/charger";
    private static final String[] CHARGER_PS_KEYS = {"type", "status", "online", "usb_type"};
    private static final String[] BATTERY_KEYS = {
            "status", "capacity", "voltage_now", "current_now", "current_avg",
            "temp", "health", "cycle_count", "charge_counter", "charge_full",
            "charge_full_design", "time_to_full_now", "constant_charge_voltage",
            "technology", "present"
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();

    private TextView statusView;
    private TextView heroPercent;
    private TextView heroStatus;
    private TextView heroSub;
    private TextView sysfsHeader;
    private AlertDialog sysfsDialog;
    private ScrollView sysfsScrollView;
    private TextView sysfsDialogText;
    private Spanned lastNodesText;
    private int sysfsCount;
    private final Map<String, TextView[]> metricViews = new LinkedHashMap<>();
    private GraphView graphView;
    private ProgressBar batteryBar;
    private final Button[] speedButtons = new Button[3];
    private int currentSpeedMode = -1;
    private int currentSpeedFront = 1;
    private boolean chargerPlugged;

    private Map<String, String> prevCharger;
    private boolean running;
    private final java.util.concurrent.atomic.AtomicBoolean inFlight =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    // Shell root persisten: satu proses `su` interaktif dipakai ulang.
    // Semua akses hanya dari executor thread, diserialisasi oleh rootLock.
    private static final String ROOT_EOF = (char) 0 + "__ROOT_EOF__";
    private final Object rootLock = new Object();
    private volatile Process rootProcess;
    private volatile boolean rootClosed;
    private BufferedWriter rootWriter;
    private BlockingQueue<String> rootQueue;
    private int rootSeq;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            refreshAsync();
            ui.postDelayed(this, 1000);
        }
    };

    // ---------------------------------------------------------------- UI
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF121212);
        int pad = dp(16);
        // Edge-to-edge (target SDK 36): konten digambar di belakang status/nav
        // bar, jadi tambahkan padding sebesar kedua bar itu agar tidak tertutup.
        root.setPadding(pad, pad + systemBarHeight("status_bar_height", dp(24)),
                pad, pad + systemBarHeight("navigation_bar_height", 0));

        TextView title = text("Charging Monitor", 24, Color.WHITE, true);
        root.addView(title);
        root.addView(text(CHARGER_DIR + "  (root)", 13, 0xFF90A4AE, false));

        statusView = text("cek root...", 12, 0xFF90A4AE, false);
        statusView.setPadding(0, dp(8), 0, dp(8));
        root.addView(statusView);

        // Hero: % baterai besar + status + progress bar berwarna
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(16), dp(14), dp(16), dp(14));
        hero.setBackground(cardBg(0xFF1E2A38));

        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        heroPercent = text("--%", 40, Color.WHITE, true);
        heroTop.addView(heroPercent);

        LinearLayout heroTexts = new LinearLayout(this);
        heroTexts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams htLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        htLp.leftMargin = dp(14);
        heroTexts.setLayoutParams(htLp);
        heroStatus = text("—", 18, Color.WHITE, true);
        heroSub = text("", 13, 0xFF90A4AE, false);
        heroTexts.addView(heroStatus);
        heroTexts.addView(heroSub);
        heroTop.addView(heroTexts);
        hero.addView(heroTop);

        batteryBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        batteryBar.setMax(100);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14));
        barLp.topMargin = dp(12);
        batteryBar.setLayoutParams(barLp);
        hero.addView(batteryBar);
        root.addView(hero);

        // Grid metrik 2 kolom × 3 baris
        root.addView(metricRow(
                metricCard("vbus", "VBUS", 0, dp(4)),
                metricCard("arus", "ARUS", dp(4), 0)));
        root.addView(metricRow(
                metricCard("daya", "DAYA", 0, dp(4)),
                metricCard("baterai", "BATERAI", dp(4), 0)));
        root.addView(metricRow(
                metricCard("suhu", "SUHU", 0, dp(4)),
                metricCard("tipe", "TIPE CHARGER", dp(4), 0)));

        // Grafik live 60 detik terakhir: daya (hijau, fill) + arus (amber).
        // VBUS tidak digambar karena relatif stabil di ~9 V (garis datar).
        LinearLayout graphCard = new LinearLayout(this);
        graphCard.setOrientation(LinearLayout.VERTICAL);
        graphCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        graphCard.setBackground(cardBg(0xFF1B2836));
        LinearLayout.LayoutParams gcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gcLp.topMargin = dp(8);
        graphCard.setLayoutParams(gcLp);

        LinearLayout graphHeader = new LinearLayout(this);
        TextView graphTitle = text("Grafik 60 detik terakhir", 12, 0xFF90A4AE, true);
        LinearLayout.LayoutParams gtLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        graphTitle.setLayoutParams(gtLp);
        graphHeader.addView(graphTitle);
        graphHeader.addView(text("● Daya", 11, 0xFF66BB6A, false));
        graphHeader.addView(text("  ● Arus", 11, 0xFFFFA726, false));
        graphCard.addView(graphHeader);

        graphView = new GraphView(this);
        graphView.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(110)));
        graphCard.addView(graphView);
        root.addView(graphCard);

        // Tombol mode charging: tulis chgspeed_ctl (angka belakang = mode)
        LinearLayout speedRow = new LinearLayout(this);
        speedRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = dp(8);
        speedRow.setLayoutParams(srLp);
        speedButtons[0] = speedButton("Hyper", 1, 0, dp(4));
        speedButtons[1] = speedButton("Smart", 2, dp(4), dp(4));
        speedButtons[2] = speedButton("Low-Temp", 3, dp(4), 0);
        for (Button b : speedButtons) speedRow.addView(b);
        root.addView(speedRow);

        // Refresh otomatis selalu aktif (default) — tanpa tombol manual.

        // Data sysfs mentah dibuka sebagai popup yang bisa di-scroll
        sysfsHeader = text("Data sysfs mentah", 14, Color.WHITE, true);
        sysfsHeader.setPadding(dp(4), dp(12), dp(4), dp(12));
        sysfsHeader.setOnClickListener(v -> showSysfsPopup());
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        shLp.topMargin = dp(4);
        sysfsHeader.setLayoutParams(shLp);
        root.addView(sysfsHeader);

        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        running = true;
        ui.removeCallbacks(tick);
        ui.post(tick); // auto-refresh 1 dtk selalu aktif
    }

    @Override protected void onPause() {
        running = false;
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override protected void onDestroy() {
        running = false;
        ui.removeCallbacks(tick);
        rootClosed = true;
        Process p = rootProcess;
        if (p != null) p.destroyForcibly();
        exec.shutdownNow();
        super.onDestroy();
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable buttonBg(boolean active, boolean enabled) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(14));
        if (!enabled) {
            g.setColor(0xFF121A24);
        } else if (active) {
            g.setColor(0xFF2E7D32);
            g.setStroke(dp(1), 0xFF66BB6A);
        } else {
            g.setColor(0xFF1B2836);
            g.setStroke(dp(1), 0xFF37474F);
        }
        return g;
    }

    private Button speedButton(String label, final int mode, int marginLeft, int marginRight) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(0xFFB0BEC5);
        b.setElevation(0f);
        b.setStateListAnimator(null);
        b.setBackgroundTintList(null);
        b.setBackground(buttonBg(false, true));
        b.setMinimumHeight(dp(44));
        b.setPadding(dp(8), dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = marginLeft;
        lp.rightMargin = marginRight;
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> setChargeSpeed(mode));
        return b;
    }

    private void updateSpeedButtons() {
        for (int i = 0; i < speedButtons.length; i++) {
            Button b = speedButtons[i];
            if (b == null) continue;
            boolean active = chargerPlugged && (i + 1) == currentSpeedMode;
            b.setEnabled(chargerPlugged);
            b.setBackground(buttonBg(active, chargerPlugged));
            b.setTextColor(!chargerPlugged ? 0xFF607080
                    : active ? Color.WHITE : 0xFFB0BEC5);
        }
    }

    /** Tulis mode ke chgspeed_ctl via su (pertahankan angka depan), lalu read-back. */
    private void setChargeSpeed(final int mode) {
        if (!chargerPlugged) {
            Toast.makeText(this, "Tidak ada charger", Toast.LENGTH_SHORT).show();
            return;
        }
        exec.execute(() -> {
            String val = currentSpeedFront + ":" + mode;
            boolean ok = writeChargeSpeed(val, mode);
            String label = chargeSpeedLabel(String.valueOf(mode));
            ui.post(() -> {
                Toast.makeText(this,
                        ok ? "Speed: " + label : "Gagal mengubah speed",
                        Toast.LENGTH_SHORT).show();
                refreshAsync();
            });
        });
    }

    private boolean writeChargeSpeed(String val, int expectMode) {
        String node = CHARGER_DIR + "/chgspeed_ctl";
        if (!runSu("printf %s '" + val + "' > " + node)) return false;
        return chargeSpeedMode(runSuRead(node)) == expectMode;
    }

    private String runSuRead(String path) {
        return runSuOutput("cat " + path);
    }

    private boolean runSu(String cmd) {
        return runSuOutput(cmd) != null;
    }

    /** Utamakan shell persisten; bila gagal, fallback ke `su -c` sekali jalan. */
    private String runSuOutput(String cmd) {
        String r = runPersistent(cmd);
        if (r != null) return r;
        return runSuOnce(cmd);
    }

    private String runSuOnce(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd)
                    .redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) out.append(line).append('\n');
            if (!p.waitFor(8, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return out.toString().trim();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Jalankan satu perintah di shell root persisten, tunggu sentinel
     * bernomor sebagai penanda selesai. Timeout 3 dtk: shell dihancurkan
     * (poll berikutnya spawn ulang). Mengembalikan null bila gagal.
     */
    private String runPersistent(String cmd) {
        synchronized (rootLock) {
            if (rootClosed) return null;
            try {
                ensureRootShellLocked();
                String sentinel = "__DONE_" + (++rootSeq) + "__";
                rootWriter.write(cmd + "; echo " + sentinel + "\n");
                rootWriter.flush();
                StringBuilder out = new StringBuilder();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (true) {
                    long remainMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (remainMs <= 0) throw new IllegalStateException("timeout");
                    String line = rootQueue.poll(remainMs, TimeUnit.MILLISECONDS);
                    if (line == null || ROOT_EOF.equals(line))
                        throw new IllegalStateException("shell mati/timeout");
                    if (line.trim().equals(sentinel)) return out.toString().trim();
                    out.append(line).append('\n');
                }
            } catch (Exception e) {
                destroyRootShellLocked();
                return null;
            }
        }
    }

    private void ensureRootShellLocked() throws Exception {
        if (rootProcess != null && rootProcess.isAlive()) return;
        BlockingQueue<String> q = new LinkedBlockingQueue<>();
        rootQueue = q;
        Process p = new ProcessBuilder("su")
                .redirectErrorStream(false).start();
        rootProcess = p;
        rootWriter = new BufferedWriter(
                new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
        // Reader stdout -> queue (poll membaca dari sini dengan timeout)
        Thread reader = new Thread(() -> {
            try {
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) q.offer(line);
            } catch (Exception ignored) {
            }
            q.offer(ROOT_EOF);
        });
        reader.setDaemon(true);
        reader.start();
        // Kuras stderr agar pipe tidak penuh; isinya tidak dipakai
        Thread errDrain = new Thread(() -> {
            try {
                byte[] buf = new byte[1024];
                while (p.getErrorStream().read(buf) != -1) {
                    // buang
                }
            } catch (Exception ignored) {
            }
        });
        errDrain.setDaemon(true);
        errDrain.start();
    }

    private void destroyRootShellLocked() {
        try {
            if (rootWriter != null) rootWriter.close();
        } catch (Exception ignored) {
        }
        if (rootProcess != null) {
            rootProcess.destroyForcibly();
            rootProcess = null;
        }
        rootWriter = null;
        rootQueue = null;
    }

    private GradientDrawable cardBg(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        return g;
    }

    private LinearLayout metricCard(String key, String label, int marginLeft, int marginRight) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(cardBg(0xFF1B2836));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = marginLeft;
        lp.rightMargin = marginRight;
        card.setLayoutParams(lp);

        TextView value = text("--", 20, Color.WHITE, true);
        value.setMaxLines(1);
        value.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView sub = text("", 11, 0xFF90A4AE, false);
        sub.setMaxLines(2);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);

        card.addView(text(label, 11, 0xFF90A4AE, true));
        card.addView(value);
        card.addView(sub);
        metricViews.put(key, new TextView[]{value, sub});
        return card;
    }

    private LinearLayout metricRow(LinearLayout left, LinearLayout right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);
        row.addView(left);
        row.addView(right);
        return row;
    }

    private void setMetric(String key, String value, String sub) {
        TextView[] v = metricViews.get(key);
        if (v == null) return;
        v[0].setText(value);
        v[1].setText(sub == null ? "" : sub);
    }

    private int systemBarHeight(String dimen, int fallback) {
        int id = getResources().getIdentifier(dimen, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : fallback;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    // ------------------------------------------------------------- reading
    private static class Snapshot {
        Map<String, String> raw;
        boolean viaRoot;
    }

    private void refreshAsync() {
        if (!inFlight.compareAndSet(false, true)) return; // su belum selesai, jangan antre
        exec.execute(() -> {
            Snapshot s = readAll();
            inFlight.set(false);
            ui.post(() -> updateUI(s));
        });
    }

    private Snapshot readAll() {
        Snapshot s = new Snapshot();
        Map<String, String> viaSu = readViaRoot();
        if (viaSu != null && !viaSu.isEmpty()) {
            s.raw = viaSu;
            s.viaRoot = true;
        } else {
            s.raw = readDirect();
            s.viaRoot = false;
        }
        return s;
    }

    private String headCommand() {
        return "set --; for f in " + CHARGER_DIR + "/* " + BATTERY_DIR + "/* "
              + CHARGER_PS_DIR + "/*; do "
              + "[ -f \"$f\" ] && set -- \"$@\" \"$f\"; done; "
              + "[ $# -gt 0 ] && head -v -n 1000 \"$@\" 2>/dev/null; true";
    }

    /**
     * Baca semua node charger+battery: utamakan shell persisten,
     * fallback ke satu panggilan `su -c` berisi satu proses `head -v`
     * (header ==> path <== per file; cara lama printf+cat ~4,3 dtk/poll).
     */
    private Map<String, String> readViaRoot() {
        String dump = runPersistent(headCommand());
        if (dump != null) {
            Map<String, String> parsed = parseDump(dump);
            if (!parsed.isEmpty()) return parsed;
        }
        return readViaRootOnce();
    }

    private Map<String, String> readViaRootOnce() {
        String script = headCommand();
        try {
            Process p = new ProcessBuilder("su", "-c", script)
                    .redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) out.append(line).append('\n');
            if (!p.waitFor(8, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            // Exit code diabaikan: sebagian node memang error dibaca (I/O
            // error/kosong), tapi node lain tetap valid di output yang sama.
            Map<String, String> parsed = parseDump(out.toString());
            return parsed.isEmpty() ? null : parsed;
        } catch (Exception e) {
            return null;
        }
    }

    /** Parse output `head -v`: header "==> /path <==" diikuti isi file. */
    private Map<String, String> parseDump(String dump) {
        Map<String, String> out = new LinkedHashMap<>();
        String path = null;
        StringBuilder buf = null;
        for (String line : dump.split("\n", -1)) {
            if (line.startsWith("==> ") && line.endsWith(" <==")) {
                if (path != null) out.put(path, buf.toString().trim());
                path = line.substring(4, line.length() - 4).trim();
                buf = new StringBuilder();
            } else if (path != null) {
                buf.append(line).append('\n');
            }
        }
        if (path != null) out.put(path, buf.toString().trim());
        return out;
    }

    /** Fallback tanpa root (di sebagian ROM node charger terbuka sebagian). */
    private Map<String, String> readDirect() {
        Map<String, String> out = new LinkedHashMap<>();
        for (String dir : new String[]{CHARGER_DIR, BATTERY_DIR, CHARGER_PS_DIR}) {
            File d = new File(dir);
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile()) continue;
                try {
                    StringBuilder sb = new StringBuilder();
                    BufferedReader br = new BufferedReader(new FileReader(f));
                    String l;
                    while ((l = br.readLine()) != null) sb.append(l).append('\n');
                    br.close();
                    out.put(f.getAbsolutePath(), sb.toString().trim());
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    // ----------------------------------------------------------------- UI update
    private void updateUI(Snapshot s) {
        Map<String, String> charger = new LinkedHashMap<>();
        Map<String, String> battery = new LinkedHashMap<>();
        Map<String, String> chargerPs = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : s.raw.entrySet()) {
            String name = new File(e.getKey()).getName();
            if (e.getKey().startsWith(CHARGER_DIR)) charger.put(name, e.getValue());
            else if (e.getKey().startsWith(BATTERY_DIR)
                    && isBatteryKey(name)) battery.put(name, e.getValue());
            else if (e.getKey().startsWith(CHARGER_PS_DIR)
                    && isChargerPsKey(name)) chargerPs.put(name, e.getValue());
        }

        String now = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        statusView.setText(s.viaRoot
                ? "Root: OK (su)   •   update " + now
                : "Root: GAGAL via su — izinkan app ini di KernelSU/Magisk, "
                  + "lalu buka lagi app ini   •   fallback direct   •   " + now);

        updateSummary(charger, battery, chargerPs);

        lastNodesText = buildNodeList(charger);
        if (sysfsDialog != null && sysfsDialog.isShowing() && sysfsDialogText != null) {
            // setText me-reset scroll ke atas; simpan & kembalikan posisi scroll
            int sy = sysfsScrollView == null ? 0 : sysfsScrollView.getScrollY();
            sysfsDialogText.setText(lastNodesText);
            if (sysfsScrollView != null) {
                sysfsScrollView.post(() -> sysfsScrollView.scrollTo(0, sy));
            }
            sysfsDialog.setTitle("Data sysfs mentah (" + sysfsCount + ")");
        }
        prevCharger = charger;
    }

    private void updateSummary(Map<String, String> c, Map<String, String> b,
                               Map<String, String> p) {
        Double capD = num(b, "capacity");
        int cap = capD == null ? -1 : capD.intValue();
        String status = b.get("status");
        boolean charging = status != null && (status.equalsIgnoreCase("Charging")
                || status.equalsIgnoreCase("Full"));

        int color;
        if (cap < 0) color = 0xFF90A4AE;
        else if (!charging) color = 0xFF42A5F5;
        else if (cap <= 10) color = 0xFFEF5350;
        else if (cap <= 20) color = 0xFFFFA726;
        else color = 0xFF66BB6A;

        heroPercent.setText(cap < 0 ? "--%" : cap + "%");
        heroPercent.setTextColor(color);
        heroStatus.setText(status == null ? "Tidak ada data" : status);
        heroStatus.setTextColor(color);

        StringBuilder sub = new StringBuilder();
        Double ttf = num(b, "time_to_full_now");
        if (charging && ttf != null && ttf > 0)
            sub.append("Penuh lagi ~").append(formatDuration(ttf.longValue()));

        Double chargeFull = num(b, "charge_full"); // uAh, kapasitas penuh
        if (chargeFull == null) chargeFull = num(b, "charge_full_design");
        if (chargeFull != null && chargeFull > 0) {
            if (sub.length() > 0) sub.append("  •  ");
            sub.append(fmt("%,d mAh", chargeFull.longValue() / 1000));
        }
        if (b.get("cycle_count") != null) {
            if (sub.length() > 0) sub.append("  •  ");
            sub.append("Siklus ").append(b.get("cycle_count"));
        }
        heroSub.setText(sub.length() == 0 ? "—" : sub.toString());

        batteryBar.setProgress(cap < 0 ? 0 : cap);
        batteryBar.setProgressTintList(ColorStateList.valueOf(color));

        Double vbusMv = firstNum(c, "ADC_Charger_Voltage", "charger_voltage");
        Double ichgMa = firstNum(c, "ADC_Charging_Current", "charging_current");
        Double vbus = vbusMv == null ? null : vbusMv / 1000.0;
        Double ichg = ichgMa == null ? null : ichgMa / 1000.0;
        // Tanpa charger, VBUS ~0 dan arus ADC negatif (cermin arus baterai);
        // arus/daya baterai (current_now) tetap berguna dipantau saat discharging.
        boolean plugged = vbusMv != null && vbusMv >= 500;
        chargerPlugged = plugged;
        Double vbUv = num(b, "voltage_now");
        Double ibUa = num(b, "current_now");

        setMetric("vbus", !plugged || vbus == null ? "--" : fmt("%.2f V", vbus),
                plugged && vbusMv != null ? vbusMv.longValue() + " mV" : "tanpa charger");
        if (!plugged && ibUa != null) {
            setMetric("arus", fmt("%.2f A", ibUa / 1e6),
                    (ibUa.longValue() / 1000) + " mA • baterai");
            setMetric("daya", vbUv == null ? "--"
                            : fmt("%.1f W", Math.abs((vbUv / 1e6) * (ibUa / 1e6))),
                    vbUv == null ? "" : "dari baterai");
        } else {
            setMetric("arus", !plugged || ichg == null ? "--" : fmt("%.2f A", ichg),
                    !plugged || ichgMa == null ? "" : ichgMa.longValue() + " mA");
            setMetric("daya", !plugged || vbus == null || ichg == null ? "--" : fmt("%.1f W", vbus * ichg),
                    !plugged || vbus == null || ichg == null ? "" : "VBUS x I");
        }

        if (graphView != null) {
            Float dayaSample = null;
            Float arusSample = null;
            if (plugged && vbus != null && ichg != null) {
                dayaSample = vbus.floatValue() * ichg.floatValue();
                arusSample = ichg.floatValue();
            } else if (!plugged && vbUv != null && ibUa != null) {
                dayaSample = (float) Math.abs((vbUv / 1e6) * (ibUa / 1e6));
                arusSample = (float) Math.abs(ibUa / 1e6);
            }
            graphView.addSample(dayaSample, arusSample);
            graphView.invalidate();
        }
        String battSub = "";
        if (ibUa != null) battSub = fmt("%+.2f A", ibUa / 1e6)
                + (vbUv != null ? fmt(" (~%.1f W)", vbUv / 1e6 * Math.abs(ibUa) / 1e6) : "");
        setMetric("baterai", vbUv == null ? "--" : fmt("%.3f V", vbUv / 1e6), battSub);

        Double temp = num(b, "temp");
        if (temp != null) setMetric("suhu", fmt("%.1f °C", temp / 10.0), "");
        else if (c.get("tran_bat_temp") != null)
            setMetric("suhu", c.get("tran_bat_temp") + " °C", "tran_bat_temp");
        else setMetric("suhu", "--", "");

        String ct = c.get("Charger_Type");
        String pd = c.get("pd_type");
        // pd_type berisi literal "None" saat tidak ada PD (mis. powerbank USB DCP);
        // perlakukan sebagai tidak ada, lalu pakai deteksi USB dari power_supply.
        boolean pdNone = pd == null || pd.trim().isEmpty()
                || pd.trim().equalsIgnoreCase("None");
        String tipeValue;
        if (!plugged) {
            tipeValue = "--";
        } else if (!pdNone) {
            tipeValue = pd.trim();
        } else {
            String psLabel = friendlyChargerType(p.get("type"));
            tipeValue = psLabel != null ? psLabel
                    : (ct != null && !ct.trim().equals("0") ? "Type " + ct.trim() : "--");
        }
        // Charging_mode (ALG_NOT_RUNNING) tidak berguna — tidak ditampilkan.
        // chgspeed_ctl "x:y": angka belakang y=1 hyper, 2 normal/smart, 3 low-temp.
        String tipeSub = "";
        String speed = chargeSpeedLabel(c.get("chgspeed_ctl"));
        currentSpeedMode = chargeSpeedMode(c.get("chgspeed_ctl"));
        currentSpeedFront = chargeSpeedFront(c.get("chgspeed_ctl"));
        updateSpeedButtons();
        if (plugged && speed != null) tipeSub = speed;
        if (plugged && ct != null) tipeSub += (tipeSub.isEmpty() ? "" : " • ") + "Type " + ct;
        setMetric("tipe", tipeValue, tipeSub);
    }

    private Spanned buildNodeList(Map<String, String> charger) {
        List<String> keys = new ArrayList<>(charger.keySet());
        // Sembunyikan Charging_mode (ALG_NOT_RUNNING) dan noise: kosong/ERR/(null)
        keys.removeIf(k -> k.equalsIgnoreCase("Charging_mode")
                || isNoiseValue(charger.get(k)));
        Collections.sort(keys);
        sysfsCount = keys.size();
        refreshSysfsHeader();
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append("Baris kuning = berubah\n\n");
        if (keys.isEmpty()) sb.append("(tidak ada node bermakna)\n");
        int nameW = 0;
        for (String k : keys) nameW = Math.max(nameW, k.length());
        for (String k : keys) {
            boolean changed = prevCharger != null && !charger.get(k).equals(prevCharger.get(k));
            int start = sb.length();
            sb.append(changed ? "* " : "  ");
            sb.append(String.format(Locale.US, "%-" + nameW + "s  %s", k, flat(charger.get(k), 90)));
            sb.append("\n");
            if (changed) sb.setSpan(new ForegroundColorSpan(0xFFFFD54F),
                    start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    /** Grafik garis 60 sampel terakhir (~60 dtk): daya (fill) + arus, skala auto. */
    static class GraphView extends View {
        private final List<Float> daya = new ArrayList<>();
        private final List<Float> arus = new ArrayList<>();

        GraphView(Context context) {
            super(context);
        }

        void addSample(Float d, Float a) {
            daya.add(d);
            arus.add(a);
            while (daya.size() > 60) {
                daya.remove(0);
                arus.remove(0);
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w == 0 || h == 0) return;
            float density = getResources().getDisplayMetrics().density;

            Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
            grid.setColor(0xFF37474F);
            grid.setStrokeWidth(density);
            for (int i = 1; i <= 3; i++) {
                float y = h * i / 4f;
                canvas.drawLine(0, y, w, y, grid);
            }

            int n = daya.size();
            if (n < 2) {
                drawCentered(canvas, w, h, density, "Menunggu data...");
                return;
            }
            boolean anyData = false;
            for (Float v : daya) {
                if (v != null) {
                    anyData = true;
                    break;
                }
            }
            if (!anyData) {
                drawCentered(canvas, w, h, density, "Charger tidak terhubung");
                return;
            }

            // Sampel sedikit -> direntangkan selebar view (langsung terlihat
            // penuh); setelah 60 sampel, spacing mengunci ke w/59.
            float stepX = w / (float) Math.max(1, Math.min(59, n - 1));
            drawSeries(canvas, daya, maxOf(daya, 10f), 0xFF66BB6A, w, h, stepX, density, true);
            drawSeries(canvas, arus, maxOf(arus, 1f), 0xFFFFA726, w, h, stepX, density, false);
        }

        private void drawCentered(Canvas canvas, int w, int h, float density, String msg) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0xFF90A4AE);
            p.setTextSize(13 * density);
            canvas.drawText(msg, (w - p.measureText(msg)) / 2, h / 2f, p);
        }

        private float maxOf(List<Float> values, float min) {
            float m = min;
            for (Float v : values) if (v != null) m = Math.max(m, v);
            return m * 1.15f;
        }

        private void drawSeries(Canvas canvas, List<Float> values, float max, int color,
                                int w, int h, float stepX, float density, boolean fill) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(color);
            p.setStrokeWidth(2.2f * density);
            p.setStyle(Paint.Style.STROKE);
            Path path = new Path();
            boolean penDown = false;
            float firstX = 0;
            float lastX = 0;
            boolean hasPoint = false;
            for (int i = 0; i < values.size(); i++) {
                Float v = values.get(i);
                if (v == null) {
                    penDown = false;
                    continue;
                }
                float x = w - (values.size() - 1 - i) * stepX;
                float y = Math.max(0, Math.min(h, h - (v / max) * (h - 4 * density)));
                if (!hasPoint) {
                    firstX = x;
                    hasPoint = true;
                }
                lastX = x;
                if (!penDown) {
                    path.moveTo(x, y);
                    penDown = true;
                } else {
                    path.lineTo(x, y);
                }
            }
            if (fill && hasPoint) {
                Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);
                fp.setColor((color & 0x00FFFFFF) | 0x33000000);
                fp.setStyle(Paint.Style.FILL);
                Path fillPath = new Path(path);
                fillPath.lineTo(lastX, h);
                fillPath.lineTo(firstX, h);
                fillPath.close();
                canvas.drawPath(fillPath, fp);
            }
            canvas.drawPath(path, p);
        }
    }

    // -------------------------------------------------------------- helpers
    private void refreshSysfsHeader() {
        if (sysfsHeader == null) return;
        sysfsHeader.setText("Data sysfs mentah (" + sysfsCount + ")  ›");
    }

    /** Popup data sysfs mentah dengan ScrollView sendiri (bisa di-scroll). */
    private void showSysfsPopup() {
        ScrollView scroll = new ScrollView(this);
        sysfsScrollView = scroll;
        sysfsDialogText = text("", 12, 0xFFB0BEC5, false);
        sysfsDialogText.setTypeface(Typeface.MONOSPACE);
        sysfsDialogText.setPadding(dp(16), dp(8), dp(16), dp(16));
        sysfsDialogText.setTextIsSelectable(true);
        if (lastNodesText != null) sysfsDialogText.setText(lastNodesText);
        scroll.addView(sysfsDialogText);

        sysfsDialog = new AlertDialog.Builder(this)
                .setTitle("Data sysfs mentah (" + sysfsCount + ")")
                .setView(scroll)
                .setNegativeButton("Tutup", null)
                .create();
        sysfsDialog.show();
        Window w = sysfsDialog.getWindow();
        if (w != null) {
            int bgId = getResources().getIdentifier(
                    "dialog_rounded_bg", "drawable", getPackageName());
            if (bgId != 0) {
                w.setBackgroundDrawableResource(bgId);
                w.getDecorView().setClipToOutline(true);
            }
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92),
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.75));
        }
    }

    private static boolean isNoiseValue(String v) {
        if (v == null) return true;
        String s = v.trim();
        return s.isEmpty() || s.equalsIgnoreCase("ERR") || s.equals("(null)");
    }

    private static boolean isBatteryKey(String name) {
        for (String k : BATTERY_KEYS) if (k.equals(name)) return true;
        return false;
    }

    private static boolean isChargerPsKey(String name) {
        for (String k : CHARGER_PS_KEYS) if (k.equals(name)) return true;
        return false;
    }

    /** Label ramah dari power_supply charger/type, mis. USB_DCP -> "USB DCP". */
    private static String friendlyChargerType(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.isEmpty() || t.equalsIgnoreCase("Unknown")) return null;
        switch (t.toUpperCase(Locale.US)) {
            case "USB_DCP": return "USB DCP";
            case "USB_CDP": return "USB CDP";
            case "USB_SDP": return "USB SDP";
            case "USB_PD": return "USB PD";
            case "AC": return "AC";
            case "WIRELESS": return "Wireless";
            default: return t;
        }
    }

    private static String flat(String v, int limit) {
        if (v == null) return "";
        String s = v.replace("\n", " | ").trim();
        return s.length() <= limit ? s : s.substring(0, limit - 1) + "…";
    }

    /** chgspeed_ctl format "x:y" (mis. "1:1"): angka belakang y yang jadi mode. */
    private static int chargeSpeedMode(String raw) {
        if (raw == null) return -1;
        String[] parts = raw.trim().split("[:\\s]+");
        try {
            return Integer.parseInt(parts[parts.length - 1]);
        } catch (Exception e) {
            return -1;
        }
    }

    private static int chargeSpeedFront(String raw) {
        if (raw == null) return 1;
        String[] parts = raw.trim().split("[:\\s]+");
        try {
            return Integer.parseInt(parts[0]);
        } catch (Exception e) {
            return 1;
        }
    }

    private static String chargeSpeedLabel(String raw) {
        int mode = chargeSpeedMode(raw);
        switch (mode) {
            case 1: return "Hyper Charging";
            case 2: return "Normal/Smart Charging";
            case 3: return "Low-Temp Charging";
            default: return (mode == -1 || raw == null) ? null : "Mode " + raw.trim();
        }
    }

    /** 3957 -> "65 mnt 57 dtk"; di bawah 1 menit tetap "45 dtk". */
    private static String formatDuration(long sec) {
        if (sec < 60) return sec + " dtk";
        return (sec / 60) + " mnt " + (sec % 60) + " dtk";
    }

    private static String fmt(String format, Object... args) {
        return String.format(Locale.US, format, args);
    }

    private static Double num(Map<String, String> d, String... keys) {
        for (String k : keys) {
            String v = d.get(k);
            if (v == null) continue;
            try {
                return Double.parseDouble(v.trim().split("\\s+")[0].replace(',', '.'));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** Ambil angka dari node bernama persis, atau yang mengandung substring. */
    private static Double firstNum(Map<String, String> d, String exact, String contains) {
        Double v = num(d, exact);
        if (v != null) return v;
        for (String k : d.keySet()) {
            if (k.toLowerCase(Locale.US).contains(contains.toLowerCase(Locale.US)))
                return num(d, k);
        }
        return null;
    }
}
