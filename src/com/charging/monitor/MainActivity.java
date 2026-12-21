package com.charging.monitor;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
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
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Charging Monitor (root).
 * Sumber utama: /sys/charger/charger_sysfs (dibaca lewat `su -c`).
 * Pelengkap baterai (%/V/suhu): /sys/class/power_supply/battery via su yang sama.
 */
public class MainActivity extends Activity {

    private static final String CHARGER_DIR = "/sys/charger/charger_sysfs";
    private static final String BATTERY_DIR = "/sys/class/power_supply/battery";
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
    private boolean sysfsExpanded;
    private int sysfsCount;
    private final Map<String, TextView[]> metricViews = new LinkedHashMap<>();
    private TextView nodesView;
    private ProgressBar batteryBar;
    private CheckBox autoBox;

    private Map<String, String> prevCharger;
    private boolean running;
    private final java.util.concurrent.atomic.AtomicBoolean inFlight =
            new java.util.concurrent.atomic.AtomicBoolean(false);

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

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ctlLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ctlLp.topMargin = dp(6);
        controls.setLayoutParams(ctlLp);

        Button refreshBtn = new Button(this);
        refreshBtn.setText("Refresh");
        refreshBtn.setOnClickListener(v -> refreshAsync());
        controls.addView(refreshBtn);

        autoBox = new CheckBox(this);
        autoBox.setText("Auto 1 detik");
        autoBox.setTextColor(Color.WHITE);
        autoBox.setChecked(true);
        autoBox.setPadding(dp(16), 0, 0, 0);
        autoBox.setOnCheckedChangeListener((b, checked) -> {
            ui.removeCallbacks(tick);
            if (checked && running) ui.post(tick);
        });
        controls.addView(autoBox);
        root.addView(controls);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.topMargin = dp(8);
        scroll.setLayoutParams(scrollLp);

        // Section sysfs mentah: default tertutup, tap header untuk membuka
        LinearLayout bottomCol = new LinearLayout(this);
        bottomCol.setOrientation(LinearLayout.VERTICAL);
        sysfsHeader = text("▸ Data sysfs mentah", 14, Color.WHITE, true);
        sysfsHeader.setPadding(dp(4), dp(10), dp(4), dp(6));
        sysfsHeader.setOnClickListener(v -> {
            sysfsExpanded = !sysfsExpanded;
            nodesView.setVisibility(sysfsExpanded ? View.VISIBLE : View.GONE);
            refreshSysfsHeader();
        });
        bottomCol.addView(sysfsHeader);

        nodesView = text("", 12, 0xFFB0BEC5, false);
        nodesView.setTypeface(Typeface.MONOSPACE);
        nodesView.setPadding(dp(4), dp(4), dp(4), dp(24));
        nodesView.setVisibility(View.GONE); // default tertutup
        bottomCol.addView(nodesView);
        scroll.addView(bottomCol);
        root.addView(scroll);

        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        running = true;
        ui.removeCallbacks(tick);
        if (autoBox != null && autoBox.isChecked()) ui.post(tick);
        else refreshAsync();
    }

    @Override protected void onPause() {
        running = false;
        ui.removeCallbacks(tick);
        super.onPause();
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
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

    /**
     * Satu panggilan `su` untuk semua file: satu proses `head -v` membaca
     * semua file sekaligus (header ==> path <== per file).
     * Cara lama (printf + cat per file) butuh ~4,3 dtk/poll; cara ini ~0,07 dtk.
     */
    private Map<String, String> readViaRoot() {
        String script =
                "set --; for f in " + CHARGER_DIR + "/* " + BATTERY_DIR + "/*; do "
              + "[ -f \"$f\" ] && set -- \"$@\" \"$f\"; done; "
              + "[ $# -gt 0 ] && head -v -n 1000 \"$@\" 2>/dev/null; true";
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
        for (String dir : new String[]{CHARGER_DIR, BATTERY_DIR}) {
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
        for (Map.Entry<String, String> e : s.raw.entrySet()) {
            String name = new File(e.getKey()).getName();
            if (e.getKey().startsWith(CHARGER_DIR)) charger.put(name, e.getValue());
            else if (e.getKey().startsWith(BATTERY_DIR)
                    && isBatteryKey(name)) battery.put(name, e.getValue());
        }

        String now = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        statusView.setText(s.viaRoot
                ? "Root: OK (su)   •   update " + now
                : "Root: GAGAL via su — izinkan app ini di KernelSU/Magisk, "
                  + "lalu tekan Refresh   •   fallback direct   •   " + now);

        updateSummary(charger, battery);

        nodesView.setText(buildNodeList(charger));
        prevCharger = charger;
    }

    private void updateSummary(Map<String, String> c, Map<String, String> b) {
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

        setMetric("vbus", vbus == null ? "--" : fmt("%.2f V", vbus),
                vbusMv == null ? "" : vbusMv.longValue() + " mV");
        setMetric("arus", ichg == null ? "--" : fmt("%.2f A", ichg),
                ichgMa == null ? "" : ichgMa.longValue() + " mA");
        setMetric("daya", (vbus == null || ichg == null) ? "--" : fmt("%.1f W", vbus * ichg),
                (vbus == null || ichg == null) ? "" : "VBUS x I");

        Double vbUv = num(b, "voltage_now");
        Double ibUa = num(b, "current_now");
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
        String tipeValue = pd != null ? pd : (ct != null ? ct : "--");
        // Charging_mode (ALG_NOT_RUNNING) tidak berguna — tidak ditampilkan.
        String tipeSub = ct != null ? "Charger_Type " + ct : "";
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

    // -------------------------------------------------------------- helpers
    private void refreshSysfsHeader() {
        if (sysfsHeader == null) return;
        sysfsHeader.setText((sysfsExpanded ? "▾ " : "▸ ") + "Data sysfs mentah ("
                + sysfsCount + (sysfsExpanded ? ")" : ") — tap untuk membuka"));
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

    private static String flat(String v, int limit) {
        if (v == null) return "";
        String s = v.replace("\n", " | ").trim();
        return s.length() <= limit ? s : s.substring(0, limit - 1) + "…";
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
