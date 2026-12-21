package com.charging.monitor;

import android.app.Activity;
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
    private TextView summaryView;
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

        summaryView = text("", 13, 0xFFE0E0E0, false);
        summaryView.setTypeface(Typeface.MONOSPACE);
        summaryView.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable card = new GradientDrawable();
        card.setColor(0xFF1B2836);
        card.setCornerRadius(dp(10));
        summaryView.setBackground(card);
        root.addView(summaryView);

        batteryBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        batteryBar.setMax(100);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(10));
        barLp.topMargin = dp(10);
        batteryBar.setLayoutParams(barLp);
        root.addView(batteryBar);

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

        nodesView = text("", 12, 0xFFB0BEC5, false);
        nodesView.setTypeface(Typeface.MONOSPACE);
        nodesView.setPadding(dp(4), dp(4), dp(4), dp(24));
        scroll.addView(nodesView);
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

    /** Satu panggilan `su` untuk semua file: marker __NODE__path / __END__. */
    private Map<String, String> readViaRoot() {
        String script =
                "for f in " + CHARGER_DIR + "/* " + BATTERY_DIR + "/*; do "
              + "[ -f \"$f\" ] || continue; "
              + "printf '__NODE__%s\\n' \"$f\"; cat \"$f\" 2>/dev/null; "
              + "printf '\\n__END__\\n'; done";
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
            if (p.exitValue() != 0) return null;
            return parseDump(out.toString());
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, String> parseDump(String dump) {
        Map<String, String> out = new LinkedHashMap<>();
        String path = null;
        StringBuilder buf = null;
        for (String line : dump.split("\n", -1)) {
            if (line.startsWith("__NODE__")) {
                path = line.substring("__NODE__".length()).trim();
                buf = new StringBuilder();
            } else if (line.trim().equals("__END__") && path != null) {
                out.put(path, buf.toString().trim());
                path = null;
            } else if (path != null) {
                buf.append(line).append('\n');
            }
        }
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

        summaryView.setText(buildSummary(charger, battery));

        Double cap = num(battery, "capacity");
        batteryBar.setProgress(cap == null ? 0 : cap.intValue());

        nodesView.setText(buildNodeList(charger));
        prevCharger = charger;
    }

    private String buildSummary(Map<String, String> c, Map<String, String> b) {
        StringBuilder sb = new StringBuilder();
        Double vbusMv = firstNum(c, "ADC_Charger_Voltage", "charger_voltage");
        Double ichgMa = firstNum(c, "ADC_Charging_Current", "charging_current");
        Double vbus = vbusMv == null ? null : vbusMv / 1000.0;
        Double ichg = ichgMa == null ? null : ichgMa / 1000.0;

        String status = b.get("status");
        String cap = b.get("capacity");
        if (status != null) line(sb, "Status",
                status + (cap != null ? " (" + cap + "%)" : ""));
        if (vbus != null) line(sb, "VBUS",
                fmt("%.2f V (%d mV)", vbus, vbusMv.longValue()));
        if (ichg != null) line(sb, "Arus",
                fmt("%.2f A (%d mA)", ichg, ichgMa.longValue()));
        if (vbus != null && ichg != null)
            line(sb, "Daya", fmt("%.1f W", vbus * ichg) + " (VBUS x I)");

        Double vbUv = num(b, "voltage_now");
        Double ibUa = num(b, "current_now");
        if (vbUv != null) {
            String v = fmt("%.3f V", vbUv / 1e6);
            if (ibUa != null) v += fmt(" / %+.2f A (~%.1f W)",
                    ibUa / 1e6, vbUv / 1e6 * Math.abs(ibUa) / 1e6);
            line(sb, "Baterai", v);
        }
        Double temp = num(b, "temp");
        if (temp != null) line(sb, "Suhu", fmt("%.1f C", temp / 10.0));
        else if (c.get("tran_bat_temp") != null)
            line(sb, "Suhu", c.get("tran_bat_temp") + " C (tran_bat_temp)");

        String ct = c.get("Charger_Type");
        String pd = c.get("pd_type");
        if (ct != null) line(sb, "Charger_Type", ct + (pd != null ? "  (" + pd + ")" : ""));
        else if (pd != null) line(sb, "pd_type", pd);
        if (c.get("Charging_mode") != null) line(sb, "Mode", c.get("Charging_mode"));
        if (c.get("Pump_Express") != null) line(sb, "PumpExp", c.get("Pump_Express"));
        if (c.get("enable_hv_charging") != null)
            line(sb, "HV chg", c.get("enable_hv_charging"));
        Double ic = num(c, "input_current");
        if (ic != null) line(sb, "In limit", fmt("%.2f A", ic / 1e6));
        if (c.get("adapter_capacity") != null)
            line(sb, "Adapter", c.get("adapter_capacity"));
        if (b.get("cycle_count") != null) line(sb, "Siklus", b.get("cycle_count"));
        Double ttf = num(b, "time_to_full_now");
        if (ttf != null && ttf > 0) line(sb, "Penuh", ttf.longValue() + " dtk");

        if (sb.length() == 0)
            sb.append("Tidak ada data charger_sysfs terbaca.\n")
              .append("Root belum diizinkan untuk app ini.");
        return sb.toString().trim();
    }

    private Spanned buildNodeList(Map<String, String> charger) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append("Semua node charger_sysfs (").append(String.valueOf(charger.size()))
          .append(" file) — baris kuning = berubah\n\n");
        List<String> keys = new ArrayList<>(charger.keySet());
        Collections.sort(keys);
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
    private static boolean isBatteryKey(String name) {
        for (String k : BATTERY_KEYS) if (k.equals(name)) return true;
        return false;
    }

    private static String flat(String v, int limit) {
        if (v == null) return "";
        String s = v.replace("\n", " | ").trim();
        return s.length() <= limit ? s : s.substring(0, limit - 1) + "…";
    }

    private static void line(StringBuilder sb, String label, String value) {
        sb.append(String.format(Locale.US, "%-13s %s", label + ":", value)).append('\n');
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
