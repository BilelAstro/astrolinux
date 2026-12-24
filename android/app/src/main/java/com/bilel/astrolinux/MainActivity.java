package com.bilel.astrolinux;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.view.MotionEvent;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ProgressBar;
import android.view.HapticFeedbackConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * AstroLinux v0.1 — real Linux userland on Android, no root.
 *
 * How it works (proven on host before building this):
 *  - Downloads the official Alpine Linux minirootfs for the phone CPU.
 *  - Extracts it into app-private storage.
 *  - Runs BusyBox/ash through Alpine's musl loader explicitly, because
 *    Android has no /lib/ld-musl-*.so.1 for the ELF interpreter path.
 *  - Replaces applet symlinks / ELF binaries in bin|sbin|usr/bin|usr/sbin
 *    with tiny /system/bin/sh wrappers that invoke the musl loader, so
 *    pipes, PATH commands and `apk add` (with --root, --no-scripts)
 *    really work. Run `astrowrap` after installing new packages.
 *  - targetSdk 28 is deliberate: Android 10+ blocks execve() from
 *    app-writable storage for targetSdk 29+ (the Termux approach).
 *
 * Honest limits of v0.1: no proot yet, so absolute paths like /etc refer
 * to Android, not the rootfs (use ../etc from ~). No GUI/X11 yet.
 * Roadmap v0.2: bundle proot for a true chroot view + X11 desktop.
 */
public class MainActivity extends Activity {
    // Ubuntu / Yaru dark palette
    static final int BG = Color.parseColor("#2C001E");       // aubergine
    static final int PANEL = Color.parseColor("#333333");    // Yaru window surface
    static final int PANEL2 = Color.parseColor("#1E1E1E");   // terminal / log
    static final int ACCENT = Color.parseColor("#E95420");   // Ubuntu orange
    static final int GOLD = Color.parseColor("#E95420");
    static final int TEXT = Color.parseColor("#F7F7F7");
    static final int MUTED = Color.parseColor("#BBBBBB");
    static final int TERM = Color.parseColor("#8AE234");
    static final String ALPINE_VERSION = "3.24.4";
    static final String ALPINE_BRANCH = "v3.24";

    File rootfs, homeDir, cwd, ubuntuRoot, prootBin;
    String ubuntuCwd = "/root";
    View vncOverlay;
    VncView vncView;
    TextView statusPill, termOut, distroLog, systemOut, filesPath;
    ScrollView termScroll;
    EditText cmdInput;
    Button runBtn;
    LinearLayout filesList;
    FrameLayout content;               // desktop stage (windows live here)
    View[] pages = new View[4];
    LinearLayout[] windows = new LinearLayout[4];
    Button[] tabBtns = new Button[4];  // dock buttons
    TextView[] dockDots = new TextView[4];
    boolean[] winOpen = new boolean[4];
    boolean[] winMax = new boolean[4];
    int activeWin = -1;
    View appGrid, quickPanel, welcomeOverlay;
    TextView welcomeStatus, welcomeSteps;
    ProgressBar welcomeProgress;
    Button welcomeAction;
    TextView clockView, statusIcons;
    final Handler clockHandler = new Handler(Looper.getMainLooper());
    static final String[] APP_NAMES = {"Terminal", "Files", "Software", "Settings"};
    static final String[] APP_GLYPHS = {">_", "▤", "A", "⚙"};
    static final int[] APP_COLORS = {
        Color.parseColor("#300A24"), Color.parseColor("#E95420"),
        Color.parseColor("#77216F"), Color.parseColor("#5E5E5E")};
    volatile boolean busy = false;
    File filesCwd;

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    String arch() {
        String abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "arm64-v8a";
        if (abi.contains("arm64")) return "aarch64";
        if (abi.contains("x86_64")) return "x86_64";
        if (abi.contains("armeabi")) return "armv7";
        if (abi.contains("x86")) return "x86";
        return "aarch64";
    }
    File loader() { return new File(rootfs, "lib/ld-musl-" + arch() + ".so.1"); }
    boolean alpineInstalled() {
        return new File(rootfs, "bin/busybox").exists() && loader().exists()
                && new File(rootfs, ".astrolinux-installed").exists();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        rootfs = new File(getFilesDir(), "alpine");
        ubuntuRoot = new File(getFilesDir(), "ubuntu");
        prootBin = new File(getFilesDir(), "bin/proot");
        homeDir = new File(getFilesDir(), "home");
        homeDir.mkdirs();
        cwd = alpineInstalled() ? new File(rootfs, "root") : homeDir;
        filesCwd = cwd;

        setContentView(buildDesktop());
        refreshStatus();
        printWelcome();
        if (!ubuntuInstalled()) {
            // v0.4: Ubuntu is preinstalled inside the APK (arm64).
            // First launch auto-extracts it — no download tap.
            showWelcome();
            if (bundledUbuntu()) installUbuntu();
        } else {
            showPage(0);
        }
    }

    @Override public void onBackPressed() {
        if (welcomeOverlay != null) { hideWelcome(); showPage(0); return; }
        if (vncOverlay != null && vncOverlay.getVisibility() == View.VISIBLE) { hideVnc(); return; }
        if (appGrid != null && appGrid.getVisibility() == View.VISIBLE) { hideOverlays(); return; }
        if (quickPanel != null && quickPanel.getVisibility() == View.VISIBLE) { hideOverlays(); return; }
        if (activeWin >= 0) { minimizeWindow(activeWin); return; }
        super.onBackPressed();
    }

    TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    Button actionBtn(String s, int bg, int fg) {
        Button btn = new Button(this);
        btn.setText(s); btn.setAllCaps(false); btn.setTextColor(fg);
        btn.setBackgroundColor(bg); btn.setTextSize(14);
        return btn;
    }

    // ---------------- Ubuntu / GNOME desktop shell ----------------
    GradientDrawable round(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radiusDp));
        return d;
    }

    View buildDesktop() {
        FrameLayout desktop = new FrameLayout(this);
        desktop.setBackgroundColor(BG);
        ImageView wallpaper = new ImageView(this);
        wallpaper.setImageResource(R.drawable.wallpaper);
        wallpaper.setScaleType(ImageView.ScaleType.CENTER_CROP);
        desktop.addView(wallpaper, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        desktop.addView(shell, new FrameLayout.LayoutParams(-1, -1));

        // GNOME top bar: Activities | clock | status
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.argb(235, 24, 24, 24));
        topBar.setPadding(dp(14), 0, dp(14), 0);
        TextView activities = tv("Activities", 14, TEXT, true);
        activities.setPadding(dp(4), dp(8), dp(12), dp(8));
        activities.setOnClickListener(v -> toggleAppGrid());
        topBar.addView(activities);
        clockView = tv("", 14, TEXT, true);
        clockView.setGravity(Gravity.CENTER);
        topBar.addView(clockView, new LinearLayout.LayoutParams(0, -2, 1));
        statusIcons = tv("⌁  ♪  ⏻", 14, TEXT, false);
        statusIcons.setPadding(dp(12), dp(8), dp(4), dp(8));
        statusIcons.setOnClickListener(v -> toggleQuickPanel());
        topBar.addView(statusIcons);
        shell.addView(topBar, new LinearLayout.LayoutParams(-1, dp(40)));
        startClock();

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        shell.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        // Ubuntu dock (left)
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setGravity(Gravity.CENTER_HORIZONTAL);
        dock.setBackgroundColor(Color.argb(200, 30, 10, 26));
        dock.setPadding(dp(6), dp(12), dp(6), dp(12));
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            Button btn = new Button(this);
            btn.setText(APP_GLYPHS[i]);
            btn.setTextSize(i == 0 ? 15 : 20);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
            btn.setTextColor(Color.WHITE);
            btn.setAllCaps(false);
            btn.setBackground(round(APP_COLORS[i], 12));
            btn.setContentDescription(APP_NAMES[i]);
            btn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                hideOverlays();
                if (winOpen[idx] && activeWin == idx && windows[idx].getVisibility() == View.VISIBLE)
                    minimizeWindow(idx);
                else showPage(idx);
            });
            cell.addView(btn, new LinearLayout.LayoutParams(dp(52), dp(52)));
            dockDots[i] = tv("●", 7, ACCENT, false);
            dockDots[i].setGravity(Gravity.CENTER);
            dockDots[i].setVisibility(View.INVISIBLE);
            cell.addView(dockDots[i], new LinearLayout.LayoutParams(-1, dp(12)));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
            cp.bottomMargin = dp(8);
            dock.addView(cell, cp);
            tabBtns[i] = btn;
        }
        View spacer = new View(this);
        dock.addView(spacer, new LinearLayout.LayoutParams(-1, 0, 1));
        Button gridBtn = new Button(this);
        gridBtn.setText("⠿"); gridBtn.setTextSize(22); gridBtn.setTextColor(Color.WHITE);
        gridBtn.setAllCaps(false);
        gridBtn.setBackground(round(Color.argb(90, 255, 255, 255), 12));
        gridBtn.setContentDescription("Show Applications");
        gridBtn.setOnClickListener(v -> toggleAppGrid());
        dock.addView(gridBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
        body.addView(dock, new LinearLayout.LayoutParams(dp(64), -1));

        // Stage: desktop shortcuts + windows + overlays
        content = new FrameLayout(this);
        body.addView(content, new LinearLayout.LayoutParams(0, -1, 1));

        // Mobile desktop widget: big clock + Ubuntu status (GNOME-style)
        LinearLayout widget = new LinearLayout(this);
        widget.setOrientation(LinearLayout.VERTICAL);
        widget.setBackground(round(Color.argb(165, 30, 10, 26), 20));
        widget.setPadding(dp(18), dp(14), dp(18), dp(14));
        TextView wClock = tv(new SimpleDateFormat("HH:mm", Locale.ENGLISH).format(new Date()), 34, TEXT, true);
        TextView wDate = tv(new SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(new Date()), 14, MUTED, false);
        TextView wSub = tv(ubuntuInstalled() ? "Ubuntu 24.04 ready" : "Ubuntu preinstalled — setting up…", 13, Color.parseColor("#F7B27A"), true);
        wSub.setPadding(0, dp(6), 0, 0);
        widget.addView(wClock); widget.addView(wDate); widget.addView(wSub);
        FrameLayout.LayoutParams wp0 = new FrameLayout.LayoutParams(-2, -2);
        wp0.gravity = Gravity.TOP | Gravity.END;
        wp0.topMargin = dp(14); wp0.rightMargin = dp(14); wp0.leftMargin = dp(96);
        content.addView(widget, wp0);

        LinearLayout shortcuts = new LinearLayout(this);
        shortcuts.setOrientation(LinearLayout.VERTICAL);
        shortcuts.setPadding(dp(14), dp(14), 0, 0);
        shortcuts.addView(desktopIcon("▤", "Home", () -> showPage(1)));
        shortcuts.addView(desktopIcon(">_", "Terminal", () -> showPage(0)));
        shortcuts.addView(desktopIcon("A", "Software", () -> showPage(2)));
        content.addView(shortcuts, new FrameLayout.LayoutParams(-2, -2));

        statusPill = tv("", 12, TEXT, false);
        statusPill.setBackground(round(Color.argb(200, 24, 24, 24), 14));
        statusPill.setPadding(dp(12), dp(7), dp(12), dp(7));
        FrameLayout.LayoutParams spp = new FrameLayout.LayoutParams(-2, -2);
        spp.gravity = Gravity.BOTTOM | Gravity.START;
        spp.leftMargin = dp(12); spp.bottomMargin = dp(12); spp.rightMargin = dp(12);
        content.addView(statusPill, spp);

        pages[0] = buildTerminal();
        pages[1] = buildFiles();
        pages[2] = buildDistro();
        pages[3] = buildSystem();
        for (int i = 0; i < 4; i++) {
            windows[i] = buildWindow(i);
            windows[i].setVisibility(View.GONE);
            content.addView(windows[i], windowParams(false));
        }

        appGrid = buildAppGrid();
        appGrid.setVisibility(View.GONE);
        content.addView(appGrid, new FrameLayout.LayoutParams(-1, -1));
        quickPanel = buildQuickPanel();
        quickPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams qp = new FrameLayout.LayoutParams(dp(280), -2);
        qp.gravity = Gravity.TOP | Gravity.END;
        qp.topMargin = dp(8); qp.rightMargin = dp(8);
        content.addView(quickPanel, qp);
        return desktop;
    }

    View desktopIcon(String glyph, String label, Runnable action) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(0, 0, 0, dp(14));
        TextView icon = tv(glyph, 20, Color.WHITE, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(round(Color.argb(150, 44, 0, 30), 12));
        cell.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(52)));
        TextView name = tv(label, 12, Color.WHITE, false);
        name.setGravity(Gravity.CENTER);
        name.setShadowLayer(4, 0, 1, Color.BLACK);
        cell.addView(name, new LinearLayout.LayoutParams(dp(72), -2));
        cell.setOnClickListener(v -> action.run());
        return cell;
    }

    FrameLayout.LayoutParams windowParams(boolean max) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -1);
        int m = max ? 0 : dp(10);
        p.setMargins(m, m, m, m);
        return p;
    }

    LinearLayout buildWindow(final int idx) {
        LinearLayout win = new LinearLayout(this);
        win.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = round(Color.parseColor("#2C2C2C"), 12);
        bg.setStroke(dp(1), Color.parseColor("#4A4A4A"));
        win.setBackground(bg);
        win.setClipToOutline(true);
        win.setElevation(dp(12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.parseColor("#353535"));
        header.setPadding(dp(12), dp(4), dp(6), dp(4));
        TextView title = tv(APP_GLYPHS[idx] + "   " + APP_NAMES[idx], 14, TEXT, true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(winBtn("–", v -> minimizeWindow(idx)));
        header.addView(winBtn("□", v -> toggleMax(idx)));
        header.addView(winBtn("×", v -> closeWindow(idx)));
        // Drag window by its header (Ubuntu behaviour)
        final float[] drag = new float[4];
        header.setOnTouchListener((v, e) -> {
            if (winMax[idx]) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    drag[0] = e.getRawX(); drag[1] = e.getRawY();
                    drag[2] = win.getTranslationX(); drag[3] = win.getTranslationY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    win.setTranslationX(clamp(drag[2] + e.getRawX() - drag[0], -dp(60), dp(60)));
                    win.setTranslationY(clamp(drag[3] + e.getRawY() - drag[1], -dp(20), dp(120)));
                    return true;
                default: return true;
            }
        });
        win.addView(header, new LinearLayout.LayoutParams(-1, dp(44)));
        View page = pages[idx];
        page.setPadding(dp(12), dp(10), dp(12), dp(12));
        win.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        return win;
    }
    float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
    Button winBtn(String glyph, View.OnClickListener cb) {
        Button b = new Button(this);
        b.setText(glyph); b.setTextSize(16); b.setTextColor(TEXT); b.setAllCaps(false);
        b.setBackground(round(Color.parseColor("#4A4A4A"), 18));
        b.setOnClickListener(cb);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(40), dp(40));
        p.leftMargin = dp(6);
        b.setLayoutParams(p);
        return b;
    }

    void showPage(int idx) {
        hideOverlays();
        winOpen[idx] = true;
        activeWin = idx;
        windows[idx].setVisibility(View.VISIBLE);
        windows[idx].setAlpha(0f);
        windows[idx].setScaleX(0.96f); windows[idx].setScaleY(0.96f);
        windows[idx].animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start();
        content.bringChildToFront(windows[idx]);
        if (idx == 1) refreshFiles();
        if (idx == 3) refreshSystem();
        refreshDock();
    }
    void minimizeWindow(int idx) {
        windows[idx].setVisibility(View.GONE);
        if (activeWin == idx) activeWin = -1;
        refreshDock();
    }
    void closeWindow(int idx) {
        windows[idx].setVisibility(View.GONE);
        winOpen[idx] = false;
        if (activeWin == idx) activeWin = -1;
        refreshDock();
    }
    void toggleMax(int idx) {
        winMax[idx] = !winMax[idx];
        windows[idx].setTranslationX(0); windows[idx].setTranslationY(0);
        windows[idx].setLayoutParams(windowParams(winMax[idx]));
    }
    void refreshDock() {
        for (int i = 0; i < 4; i++) {
            dockDots[i].setVisibility(winOpen[i] ? View.VISIBLE : View.INVISIBLE);
            dockDots[i].setTextColor(i == activeWin ? ACCENT : Color.WHITE);
        }
    }
    void hideOverlays() {
        if (appGrid != null) appGrid.setVisibility(View.GONE);
        if (quickPanel != null) quickPanel.setVisibility(View.GONE);
    }
    void toggleAppGrid() {
        boolean show = appGrid.getVisibility() != View.VISIBLE;
        hideOverlays();
        if (show) { appGrid.setVisibility(View.VISIBLE); content.bringChildToFront(appGrid);
            appGrid.setAlpha(0f); appGrid.setScaleX(0.97f); appGrid.setScaleY(0.97f);
            appGrid.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).start(); }
    }
    void toggleQuickPanel() {
        boolean show = quickPanel.getVisibility() != View.VISIBLE;
        hideOverlays();
        if (show) { refreshQuickPanel(); quickPanel.setVisibility(View.VISIBLE); content.bringChildToFront(quickPanel);
            quickPanel.setAlpha(0f); quickPanel.setTranslationY(-dp(16));
            quickPanel.animate().alpha(1f).translationY(0).setDuration(200).start(); }
    }

    View buildAppGrid() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.argb(242, 36, 10, 32));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(24), dp(20), dp(24));
        TextView search = tv("⌕   Type to search", 15, MUTED, false);
        search.setBackground(round(Color.argb(40, 255, 255, 255), 22));
        search.setPadding(dp(18), dp(12), dp(18), dp(12));
        col.addView(search, new LinearLayout.LayoutParams(-1, -2));
        TextView head = tv("Applications", 16, TEXT, true);
        head.setPadding(0, dp(22), 0, dp(12));
        col.addView(head);
        for (int row = 0; row < 2; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                int i = row * 3 + c;
                if (i < 4) {
                    final int idx = i;
                    r.addView(gridCell(APP_GLYPHS[i], APP_NAMES[i], APP_COLORS[i],
                            () -> showPage(idx)),
                            new LinearLayout.LayoutParams(0, -2, 1));
                } else if (i == 4) {
                    r.addView(gridCell("⬇", "Install\nUbuntu", ACCENT,
                            () -> { showPage(2); installUbuntu(); }),
                            new LinearLayout.LayoutParams(0, -2, 1));
                } else {
                    r.addView(gridCell("i", "About\nAstroLinux", Color.parseColor("#77216F"),
                            () -> { showPage(3); }),
                            new LinearLayout.LayoutParams(0, -2, 1));
                }
            }
            col.addView(r);
        }
        TextView note = tv("AstroLinux — real Ubuntu 24.04 in proot. Type `desktop` "
                + "for the XFCE/Yaru X11 desktop. Windows drag by the header; – minimizes, "
                + "□ maximizes, × closes. Dock dot = app running.", 13, MUTED, false);
        note.setPadding(0, dp(20), 0, 0);
        col.addView(note);
        sv.addView(col);
        return sv;
    }
    View gridCell(String glyph, String label, int color, Runnable action) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(dp(6), dp(12), dp(6), dp(12));
        TextView icon = tv(glyph, 24, Color.WHITE, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(round(color, 16));
        cell.addView(icon, new LinearLayout.LayoutParams(dp(64), dp(64)));
        TextView name = tv(label, 13, TEXT, false);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(8), 0, 0);
        cell.addView(name);
        cell.setOnClickListener(v -> action.run());
        return cell;
    }

    TextView quickInfo;
    View buildQuickPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(round(Color.parseColor("#2C2C2C"), 16));
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        panel.setElevation(dp(16));
        quickInfo = tv("", 14, TEXT, false);
        panel.addView(quickInfo);
        Button term = actionBtn(">_   Terminal", PANEL, TEXT);
        term.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        term.setOnClickListener(v -> showPage(0));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(48));
        tp.topMargin = dp(12);
        panel.addView(term, tp);
        Button settings = actionBtn("⚙   Android Settings", PANEL, TEXT);
        settings.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        settings.setOnClickListener(v -> {
            hideOverlays();
            try { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
            catch (Exception e) { toast("Settings unavailable"); }
        });
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(-1, dp(48));
        sp2.topMargin = dp(8);
        panel.addView(settings, sp2);
        return panel;
    }
    void refreshQuickPanel() {
        int pct = -1;
        try {
            Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) pct = level * 100 / scale;
            }
        } catch (Exception ignored) {}
        quickInfo.setText("bilel@astrolinux\n"
                + (pct >= 0 ? "Battery " + pct + "%\n" : "")
                + (ubuntuInstalled() ? "Ubuntu 24.04 ready" : alpineInstalled() ? "Alpine ready" : "No distro installed"));
    }

    void startClock() {
        Runnable tick = new Runnable() {
            @Override public void run() {
                String now = new SimpleDateFormat("EEE d MMM   HH:mm", Locale.ENGLISH)
                        .format(new Date());
                clockView.setText(now);
                clockHandler.postDelayed(this, 20000);
            }
        };
        tick.run();
    }

    void refreshStatus() {
        statusPill.setText(ubuntuInstalled()
                ? (desktopInstalled() ? "● Ubuntu 24.04 + desktop ready" : "● Ubuntu 24.04 ready — install desktop in Software")
                : alpineInstalled() ? "● Alpine ready — Ubuntu in Software app"
                : "○ Ubuntu preinstalled in app — first-run setup");
    }

    // ---------------- Terminal ----------------
    View buildTerminal() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        termOut = new TextView(this);
        termOut.setTextColor(TERM);
        termOut.setTextSize(13);
        termOut.setTypeface(Typeface.MONOSPACE);
        termOut.setPadding(dp(12), dp(12), dp(12), dp(12));
        termOut.setTextIsSelectable(true);
        termScroll = new ScrollView(this);
        termScroll.setBackgroundColor(PANEL2);
        termScroll.addView(termOut);
        page.addView(termScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        String[] quick = {"help", "uname -a", "ls -la", "os", "desktop"};
        for (String q : quick) {
            Button c = actionBtn(q, PANEL, TERM);
            c.setTextSize(11);
            c.setOnClickListener(v -> { cmdInput.setText(q); runCommand(); });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(38), 1);
            p.topMargin = dp(6); p.rightMargin = dp(4);
            chips.addView(c, p);
        }
        page.addView(chips);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        cmdInput = new EditText(this);
        cmdInput.setHint("Type a Linux command…");
        cmdInput.setHintTextColor(MUTED);
        cmdInput.setTextColor(TEXT);
        cmdInput.setTypeface(Typeface.MONOSPACE);
        cmdInput.setBackgroundColor(PANEL);
        cmdInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        cmdInput.setSingleLine(true);
        cmdInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        cmdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        cmdInput.setOnEditorActionListener((v, a, e) -> { runCommand(); return true; });
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, dp(52), 1);
        ip.topMargin = dp(6);
        row.addView(cmdInput, ip);
        runBtn = actionBtn("RUN", GOLD, Color.WHITE);
        runBtn.setTypeface(Typeface.DEFAULT_BOLD);
        runBtn.setOnClickListener(v -> runCommand());
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(dp(84), dp(52));
        rp.topMargin = dp(6); rp.leftMargin = dp(6);
        row.addView(runBtn, rp);
        page.addView(row);
        return page;
    }

    void printWelcome() {
        appendTerm("AstroLinux v0.4.1 — Ubuntu for mobile — " + Build.MANUFACTURER + " " + Build.MODEL
                + " • Android " + Build.VERSION.RELEASE + " • " + arch() + "\n");
        if (ubuntuInstalled()) {
            appendTerm("Ubuntu 24.04 LTS is installed (proot, true /etc /usr /home). "
                    + "Try: ls -la, apt update, os\n");
            appendTerm(desktopInstalled()
                    ? "Desktop installed: type `desktop` for the real XFCE/Yaru Ubuntu desktop.\n"
                    : "Next: Software -> Install Desktop apps (XFCE + Yaru, ~250 MB), then `desktop`.\n");
        } else if (alpineInstalled()) {
            appendTerm("Alpine is installed. Ubuntu sets up automatically on first launch.\n");
        } else {
            appendTerm("Ubuntu 24.04 is preinstalled inside this app. "
                    + "First launch sets it up automatically — no download.\n");
        }
        appendTerm("Type `help` for commands.\n\n");
        prompt();
    }
    String promptStr() {
        if (ubuntuInstalled()) {
            String p = ubuntuCwd.equals("/root") ? "~" : ubuntuCwd;
            return "root@ubuntu:" + p + "# ";
        }
        String p = cwd.getAbsolutePath();
        String home = (alpineInstalled() ? new File(rootfs, "root") : homeDir).getAbsolutePath();
        if (p.equals(home)) p = "~";
        else if (p.startsWith(home + "/")) p = "~" + p.substring(home.length());
        return "bilel@astrolinux:" + p + "$ ";
    }
    void prompt() { appendTerm(promptStr()); }
    void appendTerm(final String s) {
        runOnUiThread(() -> {
            termOut.append(s);
            termScroll.post(() -> termScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    void runCommand() {
        if (busy) return;
        String cmd = cmdInput.getText().toString().trim();
        cmdInput.setText("");
        appendTerm(cmd + "\n");
        if (cmd.isEmpty()) { prompt(); return; }
        if (cmd.equals("clear")) { termOut.setText(""); prompt(); return; }
        if (cmd.equals("help")) {
            appendTerm("AstroLinux commands:\n"
                    + "  help             this help\n"
                    + "  os               show distro info\n"
                    + "  install-ubuntu   set up preinstalled Ubuntu 24.04\n"
                    + "  install-desktop  XFCE + Yaru desktop + VNC (~250 MB)\n"
                    + "  desktop          start the real Ubuntu desktop\n"
                    + "  install-alpine   small Alpine userland (4 MB)\n"
                    + "  clear            clear terminal\n"
                    + "Everything else runs in real Ubuntu bash via proot (true\n"
                    + "/etc, /usr, /home). Packages: apt install python3 git\n"
                    + "curl nano htop gcc — full Ubuntu archive.\n\n");
            prompt(); return;
        }
        if (cmd.equals("os")) {
            if (ubuntuInstalled()) runShell("cat /etc/os-release; echo; apt --version | head -1");
            else if (alpineInstalled()) runShell("cat ../etc/os-release; echo; apk --version");
            else { appendTerm("Ubuntu is setting up — wait a moment, then try `os` again.\n\n"); prompt(); }
            return;
        }
        if (cmd.equals("install-ubuntu")) { installUbuntu(); return; }
        if (cmd.equals("install-desktop")) { installDesktop(); return; }
        if (cmd.equals("desktop")) { startDesktop(); return; }
        if (cmd.equals("install-alpine")) { installAlpine(); return; }
        if (cmd.equals("astrowrap")) {
            busy = true;
            new Thread(() -> {
                try { int n = wrapBinaries(); appendTerm("Wrapped " + n + " binaries. New packages are runnable now.\n\n"); }
                catch (Exception e) { appendTerm("astrowrap failed: " + e.getMessage() + "\n\n"); }
                busy = false; prompt();
            }).start();
            return;
        }
        runShell(cmd);
    }

    void runShell(final String cmd) {
        busy = true;
        runBtn.setEnabled(false);
        new Thread(() -> {
            try {
                ProcessBuilder pb;
                boolean ubuntu = ubuntuInstalled();
                String script = "cd " + shellQuote(ubuntu ? ubuntuCwd : cwd.getAbsolutePath()) + " 2>/dev/null; "
                        + cmd + "\n__ec=$?; echo \"__ASTRO_PWD__=$(pwd)\"; echo \"__ASTRO_EXIT__=$__ec\"";
                if (ubuntu) {
                    ensureProot();
                    pb = new ProcessBuilder(prootArgs("/bin/bash", "-c", script));
                    pb.environment().put("HOME", "/root");
                    pb.environment().put("USER", "root");
                    pb.environment().put("PROOT_TMP_DIR", tmpDir().getAbsolutePath());
                    pb.environment().put("PROOT_NO_SECCOMP", "1");
                } else if (alpineInstalled()) {
                    pb = new ProcessBuilder(loader().getAbsolutePath(),
                            "--library-path", rootfs + "/lib:" + rootfs + "/usr/lib",
                            new File(rootfs, "bin/busybox").getAbsolutePath(), "sh", "-c", script);
                    pb.environment().put("PATH", rootfs + "/bin:" + rootfs + "/usr/bin:"
                            + rootfs + "/sbin:" + rootfs + "/usr/sbin:/system/bin");
                    pb.environment().put("HOME", new File(rootfs, "root").getAbsolutePath());
                    pb.environment().put("LD_LIBRARY_PATH", rootfs + "/lib:" + rootfs + "/usr/lib");
                    pb.environment().put("TMPDIR", new File(rootfs, "tmp").getAbsolutePath());
                } else {
                    pb = new ProcessBuilder("/system/bin/sh", "-c", script);
                    pb.environment().put("HOME", homeDir.getAbsolutePath());
                }
                pb.environment().put("TERM", "xterm-256color");
                pb.environment().put("USER", "bilel");
                pb.environment().put("LANG", "C.UTF-8");
                pb.redirectErrorStream(true);
                Process proc = pb.start();
                BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("__ASTRO_PWD__=")) {
                        String np = line.substring(14).trim();
                        if (ubuntu) { if (np.startsWith("/")) ubuntuCwd = np; }
                        else { File nf = new File(np); if (nf.isDirectory()) cwd = nf; }
                    } else if (line.startsWith("__ASTRO_EXIT__=")) {
                        String ec = line.substring(15).trim();
                        if (!ec.equals("0")) appendTerm("[exit " + ec + "]\n");
                    } else {
                        appendTerm(line + "\n");
                    }
                }
                proc.waitFor();
            } catch (Exception e) {
                appendTerm("Error: " + e.getMessage() + "\n");
            }
            appendTerm("\n");
            busy = false;
            runOnUiThread(() -> runBtn.setEnabled(true));
            prompt();
        }).start();
    }
    static String shellQuote(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    // ---------------- Files ----------------
    View buildFiles() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        filesPath = tv("", 13, TERM, true);
        filesPath.setTypeface(Typeface.MONOSPACE);
        page.addView(filesPath);
        LinearLayout row = new LinearLayout(this);
        Button up = actionBtn("↑ Up", PANEL, TEXT);
        up.setOnClickListener(v -> {
            File parent = filesCwd.getParentFile();
            if (parent != null) { filesCwd = parent; refreshFiles(); }
        });
        Button newFile = actionBtn("+ File", PANEL, TEXT);
        newFile.setOnClickListener(v -> nameDialog("New file", name -> {
            try { new File(filesCwd, name).createNewFile(); refreshFiles(); }
            catch (Exception e) { toast(e.getMessage()); }
        }));
        Button newDir = actionBtn("+ Folder", PANEL, TEXT);
        newDir.setOnClickListener(v -> nameDialog("New folder", name -> {
            new File(filesCwd, name).mkdirs(); refreshFiles();
        }));
        for (Button b : new Button[]{up, newFile, newDir}) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(44), 1);
            p.topMargin = dp(8); p.rightMargin = dp(6);
            row.addView(b, p);
        }
        page.addView(row);
        ScrollView sv = new ScrollView(this);
        filesList = new LinearLayout(this);
        filesList.setOrientation(LinearLayout.VERTICAL);
        sv.addView(filesList);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, 0, 1);
        sp.topMargin = dp(8);
        page.addView(sv, sp);
        return page;
    }
    interface NameCb { void onName(String name); }
    void nameDialog(String title, NameCb cb) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setPositiveButton("Create", (d, w) -> {
                    String n = input.getText().toString().trim();
                    if (!n.isEmpty() && !n.contains("/")) cb.onName(n);
                })
                .setNegativeButton("Cancel", null).show();
    }
    void refreshFiles() {
        if (!filesCwd.exists()) filesCwd = alpineInstalled() ? new File(rootfs, "root") : homeDir;
        filesPath.setText(filesCwd.getAbsolutePath());
        filesList.removeAllViews();
        File[] files = filesCwd.listFiles();
        if (files == null) files = new File[0];
        Arrays.sort(files, Comparator.comparing((File f) -> !f.isDirectory())
                .thenComparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        if (files.length == 0) filesList.addView(tv("(empty)", 14, MUTED, false));
        for (File f : files) {
            String label = (f.isDirectory() ? "📁 " : "📄 ") + f.getName()
                    + (f.isDirectory() ? "/" : "   " + humanSize(f.length()));
            Button b = actionBtn(label, PANEL, f.isDirectory() ? TERM : TEXT);
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setTypeface(Typeface.MONOSPACE);
            b.setOnClickListener(v -> {
                if (f.isDirectory()) { filesCwd = f; refreshFiles(); }
                else editFile(f);
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(46));
            p.bottomMargin = dp(4);
            filesList.addView(b, p);
        }
    }
    void editFile(File f) {
        if (f.length() > 512 * 1024) { toast("File too large for built-in editor"); return; }
        try {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            EditText editor = new EditText(this);
            editor.setText(text);
            editor.setTypeface(Typeface.MONOSPACE);
            editor.setTextSize(13);
            editor.setGravity(Gravity.TOP);
            editor.setMinLines(12);
            new AlertDialog.Builder(this).setTitle(f.getName()).setView(editor)
                    .setPositiveButton("Save", (d, w) -> {
                        try {
                            Files.write(f.toPath(), editor.getText().toString().getBytes(StandardCharsets.UTF_8));
                            toast("Saved " + f.getName());
                        } catch (Exception e) { toast(e.getMessage()); }
                    })
                    .setNegativeButton("Close", null).show();
        } catch (Exception e) { toast("Cannot open: " + e.getMessage()); }
    }
    static String humanSize(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", n / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", n / 1048576.0);
    }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    // ---------------- Distro ----------------
    View buildDistro() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(tv("Software", 22, TEXT, true));
        TextView info = tv("Ubuntu 24.04 LTS is PREINSTALLED inside AstroLinux (arm64) — "
                + "first launch sets it up automatically, no download. Real Ubuntu in proot (no root): true /etc, /usr, /home, "
                + "bash + apt with the full Ubuntu archive. Then the real graphic desktop: "
                + "XFCE with Ubuntu Yaru theme + wallpaper over X11/VNC, smooth on localhost. "
                + "GNOME Shell itself needs systemd/GPU and is not smooth in proot — XFCE+Yaru is "
                + "the fast Ubuntu desktop (same route as Andronix).", 14, MUTED, false);
        info.setPadding(0, dp(8), 0, dp(12));
        page.addView(info);
        Button install = actionBtn("✓  Ubuntu 24.04 — preinstalled, set up now", ACCENT, Color.WHITE);
        install.setTypeface(Typeface.DEFAULT_BOLD);
        install.setOnClickListener(v -> installUbuntu());
        page.addView(install, new LinearLayout.LayoutParams(-1, dp(56)));
        Button desk = actionBtn("⬇  Install Desktop apps — XFCE + Yaru  (~250 MB, Wi-Fi)", ACCENT, Color.WHITE);
        desk.setTypeface(Typeface.DEFAULT_BOLD);
        desk.setOnClickListener(v -> installDesktop());
        LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(-1, dp(56));
        dp2.topMargin = dp(8);
        page.addView(desk, dp2);
        Button start = actionBtn("▶  Open Ubuntu Desktop", Color.parseColor("#77216F"), Color.WHITE);
        start.setTypeface(Typeface.DEFAULT_BOLD);
        start.setOnClickListener(v -> startDesktop());
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(-1, dp(56));
        stp.topMargin = dp(8);
        page.addView(start, stp);
        Button wrap = actionBtn("Small option: Install Alpine Linux (4 MB)", PANEL, TEXT);
        wrap.setOnClickListener(v -> installAlpine());
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(-1, dp(48));
        wp.topMargin = dp(8);
        page.addView(wrap, wp);
        distroLog = tv("", 13, TERM, false);
        distroLog.setTypeface(Typeface.MONOSPACE);
        distroLog.setPadding(dp(12), dp(12), dp(12), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(PANEL2);
        sv.addView(distroLog);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, 0, 1);
        sp.topMargin = dp(12);
        page.addView(sv, sp);
        return page;
    }
    void onExtractProgress(long done, long total) {
        if (total <= 0 || welcomeProgress == null) return;
        int pct = (int) Math.min(100, done * 100 / total);
        runOnUiThread(() -> {
            welcomeProgress.setProgress(pct);
            if (welcomeStatus != null)
                welcomeStatus.setText("Setting up Ubuntu… " + pct + "%");
        });
    }
    boolean bundledUbuntu() {
        if (!arch().equals("aarch64")) return false;
        try { getAssets().openFd("ubuntu-base-arm64.tar.gz").close(); return true; }
        catch (Exception e) { return false; }
    }
    void dlog(String s) {
        runOnUiThread(() -> distroLog.append(s + "\n"));
        appendTerm(s + "\n");
    }

    void installAlpine() {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            try {
                String file = "alpine-minirootfs-" + ALPINE_VERSION + "-" + arch() + ".tar.gz";
                String[] urls = {
                    "https://dl-cdn.alpinelinux.org/alpine/" + ALPINE_BRANCH + "/releases/" + arch() + "/" + file,
                    "https://mirrors.edge.kernel.org/alpine/" + ALPINE_BRANCH + "/releases/" + arch() + "/" + file
                };
                File tarball = new File(getCacheDir(), file);
                boolean ok = false;
                for (String u : urls) {
                    try { dlog("Downloading " + u); download(u, tarball); ok = true; break; }
                    catch (Exception e) { dlog("Mirror failed: " + e.getMessage()); }
                }
                if (!ok) throw new IOException("All mirrors failed — check connection");
                dlog("Downloaded " + humanSize(tarball.length()) + ". Extracting…");
                deleteRec(rootfs);
                rootfs.mkdirs();
                extractTarGz(tarball, rootfs);
                // DNS + repositories for apk
                writeText(new File(rootfs, "etc/resolv.conf"), "nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
                writeText(new File(rootfs, "etc/apk/repositories"),
                        "https://dl-cdn.alpinelinux.org/alpine/" + ALPINE_BRANCH + "/main\n"
                        + "https://dl-cdn.alpinelinux.org/alpine/" + ALPINE_BRANCH + "/community\n");
                new File(rootfs, "root").mkdirs();
                new File(rootfs, "tmp").mkdirs();
                writeText(new File(rootfs, "root/welcome.txt"),
                        "Welcome to AstroLinux!\nTry: apk add nano python3 git\nThen run: astrowrap\n");
                int n = wrapBinaries();
                writeText(new File(rootfs, ".astrolinux-installed"), ALPINE_VERSION + " " + arch() + "\n");
                cwd = new File(rootfs, "root");
                filesCwd = cwd;
                dlog("✓ Alpine " + ALPINE_VERSION + " installed, " + n + " binaries wrapped.");
                dlog("Go to Terminal: ls -la, apk add nano, os");
            } catch (Exception e) {
                dlog("✗ Install failed: " + e.getMessage());
            }
            busy = false;
            runOnUiThread(this::refreshStatus);
            prompt();
        }).start();
    }

    void download(String url, File dest) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000); c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "AstroLinux/0.1");
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("HTTP " + code);
        long total = c.getContentLengthLong(), done = 0; int lastPct = -1;
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[65536]; int r;
            while ((r = in.read(buf)) > 0) {
                out.write(buf, 0, r); done += r;
                if (total > 0) {
                    int pct = (int) (done * 100 / total);
                    if (pct >= lastPct + 10) { lastPct = pct; dlog("  " + pct + "%"); }
                }
            }
        }
    }

    // Minimal ustar extractor: files, dirs, symlinks, hardlinks, pax/GNU long names.
    void extractTarGz(File tarball, File destRoot) throws IOException {
        try (InputStream in = new FileInputStream(tarball)) { extractTarGz(in, destRoot, -1); }
    }
    void extractTarGz(InputStream raw, File destRoot, long totalBytes) throws IOException {
        String destCanon = destRoot.getCanonicalPath();
        final long[] read = {0};
        InputStream counting = new java.io.FilterInputStream(raw) {
            @Override public int read(byte[] b, int off, int len) throws IOException {
                int r = super.read(b, off, len);
                if (r > 0) { read[0] += r; onExtractProgress(read[0], totalBytes); }
                return r;
            }
        };
        try (GZIPInputStream gz = new GZIPInputStream(counting)) {
            byte[] header = new byte[512];
            String longName = null;
            while (readFully(gz, header)) {
                if (isZeroBlock(header)) break;
                String name = tarStr(header, 0, 100);
                String prefix = tarStr(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                if (longName != null) { name = longName; longName = null; }
                long size = tarOctal(header, 124, 12);
                char type = (char) header[156];
                String link = tarStr(header, 157, 100);
                if (type == 'L') { longName = new String(readN(gz, size), StandardCharsets.UTF_8).trim(); skipPad(gz, size); continue; }
                if (type == 'x' || type == 'g') {
                    String pax = new String(readN(gz, size), StandardCharsets.UTF_8);
                    for (String rec : pax.split("\n")) {
                        int eq = rec.indexOf(" path=");
                        if (eq >= 0) longName = rec.substring(eq + 6).trim();
                    }
                    skipPad(gz, size); continue;
                }
                File out = new File(destRoot, name);
                if (!out.getCanonicalPath().startsWith(destCanon)) { skipN(gz, size); skipPad(gz, size); continue; }
                if (type == '5') {
                    out.mkdirs(); skipN(gz, size);
                } else if (type == '2') {
                    out.getParentFile().mkdirs();
                    if (out.exists() || Files.isSymbolicLink(out.toPath())) out.delete();
                    try { Files.createSymbolicLink(out.toPath(), Paths.get(link)); } catch (Exception ignored) {}
                    skipN(gz, size);
                } else if (type == '1') {
                    out.getParentFile().mkdirs();
                    File target = new File(destRoot, link);
                    if (target.exists()) {
                        copyFile(target, out);
                        if ((tarOctal(header, 100, 8) & 0111) != 0) out.setExecutable(true, false);
                    }
                    skipN(gz, size);
                } else if (type == '0' || type == 0) {
                    out.getParentFile().mkdirs();
                    try (OutputStream os = new FileOutputStream(out)) {
                        long left = size; byte[] buf = new byte[65536];
                        while (left > 0) {
                            int r = gz.read(buf, 0, (int) Math.min(buf.length, left));
                            if (r < 0) break;
                            os.write(buf, 0, r); left -= r;
                        }
                    }
                    long mode = tarOctal(header, 100, 8);
                    if ((mode & 0111) != 0) out.setExecutable(true, false);
                } else {
                    skipN(gz, size);
                }
                skipPad(gz, size);
            }
        }
    }
    static boolean readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int r = in.read(buf, off, buf.length - off);
            if (r < 0) return off > 0;
            off += r;
        }
        return true;
    }
    static boolean isZeroBlock(byte[] b) { for (byte x : b) if (x != 0) return false; return true; }
    static String tarStr(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8).trim();
    }
    static long tarOctal(byte[] b, int off, int len) {
        String s = tarStr(b, off, len).trim();
        if (s.isEmpty()) return 0;
        try { return Long.parseLong(s, 8); } catch (NumberFormatException e) { return 0; }
    }
    static byte[] readN(InputStream in, long n) throws IOException {
        byte[] data = new byte[(int) n]; int off = 0;
        while (off < n) { int r = in.read(data, off, (int) n - off); if (r < 0) break; off += r; }
        return data;
    }
    static void skipN(InputStream in, long n) throws IOException {
        long left = n; byte[] buf = new byte[8192];
        while (left > 0) { int r = in.read(buf, 0, (int) Math.min(buf.length, left)); if (r < 0) break; left -= r; }
    }
    static void skipPad(InputStream in, long size) throws IOException {
        long pad = (512 - (size % 512)) % 512;
        if (pad > 0) skipN(in, pad);
    }
    static void copyFile(File a, File b) throws IOException {
        try (InputStream in = new FileInputStream(a); OutputStream out = new FileOutputStream(b)) {
            byte[] buf = new byte[65536]; int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        }
        b.setExecutable(a.canExecute(), false);
    }
    static void writeText(File f, String s) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), s.getBytes(StandardCharsets.UTF_8));
    }
    static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    /**
     * Replace applet symlinks and ELF binaries with loader wrappers so they
     * execute despite the missing /lib/ld-musl interpreter on Android.
     */
    int wrapBinaries() throws IOException {
        int count = 0;
        String loaderPath = loader().getAbsolutePath();
        String libPath = rootfs + "/lib:" + rootfs + "/usr/lib";
        String busybox = new File(rootfs, "bin/busybox").getAbsolutePath();
        for (String dirName : new String[]{"bin", "sbin", "usr/bin", "usr/sbin"}) {
            File dir = new File(rootfs, dirName);
            File[] entries = dir.listFiles();
            if (entries == null) continue;
            for (File f : entries) {
                String name = f.getName();
                if (name.equals("busybox") || name.endsWith(".real")) continue;
                Path p = f.toPath();
                if (Files.isSymbolicLink(p)) {
                    String target = Files.readSymbolicLink(p).toString();
                    if (target.contains("busybox")) {
                        Files.delete(p);
                        writeWrapper(f, loaderPath, libPath, busybox + " " + name);
                        count++;
                    } else if (target.startsWith("/")) {
                        // absolute symlink -> repoint inside rootfs, relative
                        File realTarget = new File(rootfs, target.substring(1));
                        Files.delete(p);
                        try {
                            Path rel = dir.toPath().relativize(realTarget.toPath());
                            Files.createSymbolicLink(p, rel);
                        } catch (Exception ignored) {}
                    }
                } else if (f.isFile() && isElf(f)) {
                    File real = new File(dir, name + ".real");
                    if (real.exists()) real.delete();
                    if (!f.renameTo(real)) continue;
                    real.setExecutable(true, false);
                    String extra = name.equals("apk")
                            ? " --root " + rootfs.getAbsolutePath() + " --no-scripts"
                              + " --repositories-file " + rootfs + "/etc/apk/repositories"
                              + " --keys-dir " + rootfs + "/etc/apk/keys"
                            : "";
                    writeWrapper(f, loaderPath, libPath, real.getAbsolutePath() + extra);
                    count++;
                } else if (f.isFile() && f.length() < 1024 * 1024) {
                    fixShebang(f);
                }
            }
        }
        new File(rootfs, "bin/busybox").setExecutable(true, false);
        loader().setExecutable(true, false);
        return count;
    }
    void writeWrapper(File f, String loaderPath, String libPath, String command) throws IOException {
        writeText(f, "#!/system/bin/sh\nexec " + loaderPath + " --library-path " + libPath
                + " " + command + " \"$@\"\n");
        f.setExecutable(true, false);
    }
    static boolean isElf(File f) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] m = new byte[4];
            return in.read(m) == 4 && m[0] == 0x7f && m[1] == 'E' && m[2] == 'L' && m[3] == 'F';
        } catch (Exception e) { return false; }
    }
    static void fixShebang(File f) {
        try {
            byte[] data = Files.readAllBytes(f.toPath());
            String head = new String(data, 0, Math.min(data.length, 128), StandardCharsets.UTF_8);
            if (head.startsWith("#!/bin/sh") || head.startsWith("#!/usr/bin/env sh")
                    || head.startsWith("#!/bin/ash")) {
                String text = new String(data, StandardCharsets.UTF_8);
                int nl = text.indexOf('\n');
                if (nl > 0) {
                    Files.write(f.toPath(), ("#!/system/bin/sh" + text.substring(nl)).getBytes(StandardCharsets.UTF_8));
                    f.setExecutable(true, false);
                }
            }
        } catch (Exception ignored) {}
    }

    // ---------------- System ----------------
    View buildSystem() {
        ScrollView sv = new ScrollView(this);
        systemOut = tv("", 14, TEXT, false);
        systemOut.setTypeface(Typeface.MONOSPACE);
        systemOut.setPadding(dp(4), dp(4), dp(4), dp(4));
        sv.addView(systemOut);
        return sv;
    }
    void refreshSystem() {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        if (am != null) am.getMemoryInfo(mi);
        StatFs sf = new StatFs(getFilesDir().getAbsolutePath());
        long free = sf.getAvailableBytes(), total = sf.getTotalBytes();
        StringBuilder s = new StringBuilder();
        s.append("AstroLinux system\n\n");
        s.append("Device      ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        s.append("Android     ").append(Build.VERSION.RELEASE)
         .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        s.append("Kernel      ").append(System.getProperty("os.version")).append("\n");
        s.append("CPU arch    ").append(arch()).append("  cores ").append(Runtime.getRuntime().availableProcessors()).append("\n");
        s.append("RAM total   ").append(humanSize(mi.totalMem)).append("\n");
        s.append("RAM free    ").append(humanSize(mi.availMem)).append("\n");
        s.append("Storage     ").append(humanSize(free)).append(" free / ").append(humanSize(total)).append("\n\n");
        s.append("Distro      ").append(ubuntuInstalled()
                ? "Ubuntu 24.04 LTS (proot)" + (desktopInstalled() ? " + XFCE/Yaru desktop" : "")
                : alpineInstalled() ? "Alpine " + ALPINE_VERSION : "not installed").append("\n");
        s.append("Rootfs      ").append(ubuntuRoot.getAbsolutePath()).append("\n");
        s.append("Rootfs size ").append(humanSize(dirSize(ubuntuRoot))).append("\n");
        s.append("Home        ").append((alpineInstalled() ? new File(rootfs, "root") : homeDir).getAbsolutePath()).append("\n\n");
        s.append("Power roadmap\n");
        s.append("v0.1  Alpine + apk + BusyBox shell  ✓\n");
        s.append("v0.2  Ubuntu mobile desktop: dock, windows, Activities  ✓\n");
        s.append("v0.3  Real Ubuntu 24.04 proot + XFCE/Yaru X11 desktop  ✓\n");
        s.append("v0.4.1  Ubuntu PREINSTALLED + new Logo 2 icon in APK + mobile welcome  ✓ this build\n");
        s.append("v0.5  SSH server, code-server, one-tap dev stacks\n");
        s.append("v0.6  GPU accel (virgl) + more desktop apps\n");
        systemOut.setText(s.toString());
    }
    static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long sum = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) sum += dirSize(k);
        return sum;
    }

    // ---------------- Real Ubuntu (proot + X11/VNC) ----------------
    boolean ubuntuInstalled() {
        return new File(ubuntuRoot, "bin/bash").exists()
                && new File(ubuntuRoot, ".astrolinux-ubuntu").exists();
    }
    boolean desktopInstalled() {
        return new File(ubuntuRoot, ".astrolinux-desktop").exists();
    }
    File tmpDir() {
        File t = new File(getFilesDir(), "tmp");
        t.mkdirs();
        return t;
    }
    String ubuntuArch() {
        String a = arch();
        if (a.equals("aarch64")) return "arm64";
        if (a.equals("x86_64")) return "amd64";
        return "armhf";
    }
    void ensureProot() throws IOException {
        if (prootBin.exists() && prootBin.length() > 100000) {
            prootBin.setExecutable(true, false);
            return;
        }
        prootBin.getParentFile().mkdirs();
        try (InputStream in = getAssets().open("proot-" + arch());
             OutputStream out = new FileOutputStream(prootBin)) {
            byte[] buf = new byte[65536]; int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        }
        prootBin.setExecutable(true, false);
    }
    List<String> prootArgs(String... cmd) {
        List<String> a = new ArrayList<>();
        a.add(prootBin.getAbsolutePath());
        a.add("-0");                       // fake root
        a.add("-r"); a.add(ubuntuRoot.getAbsolutePath());
        a.add("-b"); a.add("/proc");
        a.add("-b"); a.add("/dev");
        a.add("-b"); a.add("/sys");
        a.add("-b"); a.add(tmpDir().getAbsolutePath() + ":/tmp");
        a.add("-w"); a.add("/root");
        a.add("/usr/bin/env");
        a.add("HOME=/root"); a.add("USER=root"); a.add("TERM=xterm-256color");
        a.add("LANG=C.UTF-8"); a.add("DISPLAY=:1");
        for (String c : cmd) a.add(c);
        return a;
    }
    int runUbuntu(String script, boolean log) throws Exception {
        ensureProot();
        ProcessBuilder pb = new ProcessBuilder(prootArgs("/bin/bash", "-c", script));
        pb.environment().put("PROOT_TMP_DIR", tmpDir().getAbsolutePath());
        pb.environment().put("PROOT_NO_SECCOMP", "1");
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()));
        String line;
        while ((line = br.readLine()) != null) {
            if (log) dlog(line); else appendTerm(line + "\n");
        }
        return proc.waitFor();
    }

    void installUbuntu() {
        if (busy) return;
        if (ubuntuInstalled()) { dlog("Ubuntu already installed. Install Desktop next, or type `desktop`."); showPage(2); return; }
        busy = true;
        showPage(2);
        new Thread(() -> {
            try {
                ensureProot();
                deleteRec(ubuntuRoot);
                ubuntuRoot.mkdirs();
                if (bundledUbuntu()) {
                    // v0.4: official Ubuntu 24.04.5 arm64 rootfs ships INSIDE
                    // the APK — preinstall, zero download.
                    dlog("Ubuntu 24.04 is preinstalled in the app. Setting up…");
                    long total = getAssets().openFd("ubuntu-base-arm64.tar.gz").getLength();
                    try (InputStream in = getAssets().open("ubuntu-base-arm64.tar.gz")) {
                        extractTarGz(in, ubuntuRoot, total);
                    }
                } else {
                    String file = "ubuntu-base-24.04.5-base-" + ubuntuArch() + ".tar.gz";
                    String url = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/" + file;
                    File tarball = new File(getCacheDir(), file);
                    dlog("Downloading Ubuntu 24.04 LTS (" + ubuntuArch() + ", ~30 MB)…");
                    download(url, tarball);
                    dlog("Downloaded " + humanSize(tarball.length()) + ". Extracting…");
                    extractTarGz(tarball, ubuntuRoot);
                }
                writeText(new File(ubuntuRoot, "etc/resolv.conf"),
                        "nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
                writeText(new File(ubuntuRoot, "usr/sbin/policy-rc.d"),
                        "#!/bin/sh\nexit 101\n");
                new File(ubuntuRoot, "usr/sbin/policy-rc.d").setExecutable(true, false);
                new File(ubuntuRoot, "root").mkdirs();
                new File(ubuntuRoot, "tmp").mkdirs();
                // wallpaper for the desktop, from the bundled asset
                new File(ubuntuRoot, "usr/share/backgrounds").mkdirs();
                try (InputStream in = getAssets().open("wallpaper.jpg");
                     OutputStream out = new FileOutputStream(
                             new File(ubuntuRoot, "usr/share/backgrounds/astrolinux.jpg"))) {
                    byte[] buf = new byte[65536]; int r;
                    while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                } catch (Exception ignored) {}
                preconfigureUbuntu();
                writeText(new File(ubuntuRoot, ".astrolinux-ubuntu"), "24.04.5 " + ubuntuArch() + " bundled=" + bundledUbuntu() + "\n");
                dlog("Checking Ubuntu inside proot…");
                int ec = runUbuntu("cat /etc/os-release | head -1; uname -m; id; echo UBUNTU_OK", true);
                if (ec != 0) throw new IOException("Ubuntu check failed (exit " + ec + ")");
                dlog("✓ Ubuntu 24.04 ready. Terminal runs real Ubuntu bash + apt.");
                runOnUiThread(this::welcomeUbuntuReady);
                dlog("Next: Install Desktop apps (~250 MB, Wi-Fi) for the full graphic desktop.");
            } catch (Exception e) {
                dlog("✗ Ubuntu install failed: " + e.getMessage());
            }
            busy = false;
            runOnUiThread(this::refreshStatus);
            prompt();
        }).start();
    }

    /** Everything ready out of the box: hostname, user home, DNS, apt,
     *  Yaru desktop config + wallpaper — before any desktop download. */
    void preconfigureUbuntu() throws IOException {
        writeText(new File(ubuntuRoot, "etc/hostname"), "astrolinux\n");
        writeText(new File(ubuntuRoot, "etc/hosts"),
                "127.0.0.1 localhost astrolinux\n::1 localhost ip6-localhost\n");
        new File(ubuntuRoot, "home/bilel").mkdirs();
        writeText(new File(ubuntuRoot, "root/.bashrc"),
                "export PS1='\\[\\e[1;33m\\]bilel@astrolinux\\[\\e[0m\\]:\\w\\$ '\n"
                + "alias ll='ls -la'\nalias desktop='astro-desktop 900x1600'\n"
                + "echo 'AstroLinux — Ubuntu 24.04 for mobile. Type: desktop'\n");
        writeText(new File(ubuntuRoot, "etc/motd"),
                "AstroLinux — Ubuntu 24.04 LTS, built for mobile.\n");
        configureDesktop();
    }

    // ---------------- First-run welcome (Ubuntu-style, mobile) ----------------
    void showWelcome() {
        FrameLayout overlay = new FrameLayout(this);
        ImageView wp = new ImageView(this);
        wp.setImageResource(R.drawable.wallpaper);
        wp.setScaleType(ImageView.ScaleType.CENTER_CROP);
        overlay.addView(wp, new FrameLayout.LayoutParams(-1, -1));
        View shade = new View(this);
        shade.setBackgroundColor(Color.argb(120, 20, 0, 16));
        overlay.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(Color.argb(238, 36, 16, 36), 24));
        card.setPadding(dp(24), dp(28), dp(24), dp(24));
        card.setElevation(dp(16));
        TextView logo = tv("◉", 44, ACCENT, true);
        logo.setGravity(Gravity.CENTER);
        card.addView(logo);
        TextView title = tv("Welcome to AstroLinux", 24, TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(10), 0, 0);
        card.addView(title);
        TextView sub = tv("The same Ubuntu, built for mobile.\n"
                + "Ubuntu 24.04 LTS is preinstalled in this app — "
                + "no download, ready in a moment.", 15, MUTED, false);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(10), 0, dp(18));
        card.addView(sub);
        welcomeSteps = tv("◌  Ubuntu 24.04 (preinstalled)\n"
                + "◌  Terminal, Files, Software, Settings\n"
                + "◌  Desktop apps (one tap, ~250 MB Wi-Fi)", 14, TEXT, false);
        card.addView(welcomeSteps);
        welcomeProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        welcomeProgress.setMax(100);
        welcomeProgress.setProgress(bundledUbuntu() ? 2 : 0);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, dp(10));
        pp.topMargin = dp(18);
        card.addView(welcomeProgress, pp);
        welcomeStatus = tv(bundledUbuntu() ? "Setting up Ubuntu…" :
                "This CPU needs a one-time Ubuntu download (~30 MB).", 14, Color.parseColor("#F7B27A"), true);
        welcomeStatus.setPadding(0, dp(10), 0, 0);
        card.addView(welcomeStatus);
        welcomeAction = actionBtn(bundledUbuntu() ? "Please wait…" : "Download Ubuntu (30 MB)", ACCENT, Color.WHITE);
        welcomeAction.setTypeface(Typeface.DEFAULT_BOLD);
        welcomeAction.setEnabled(!bundledUbuntu());
        welcomeAction.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (ubuntuInstalled() && !desktopInstalled()) { hideWelcome(); showPage(2); installDesktop(); }
            else if (desktopInstalled()) { hideWelcome(); startDesktop(); }
            else installUbuntu();
        });
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, dp(56));
        ap.topMargin = dp(16);
        card.addView(welcomeAction, ap);
        Button skip = actionBtn("Explore the desktop first", Color.TRANSPARENT, MUTED);
        skip.setOnClickListener(v -> { hideWelcome(); showPage(0); });
        card.addView(skip, new LinearLayout.LayoutParams(-1, dp(48)));

        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-1, -2);
        cp.gravity = Gravity.CENTER;
        cp.leftMargin = dp(20); cp.rightMargin = dp(20);
        overlay.addView(card, cp);
        welcomeOverlay = overlay;
        content.addView(welcomeOverlay, new FrameLayout.LayoutParams(-1, -1));
        card.setAlpha(0f); card.setTranslationY(dp(28));
        card.animate().alpha(1f).translationY(0).setDuration(380).start();
    }
    void welcomeUbuntuReady() {
        if (welcomeOverlay == null) return;
        welcomeProgress.setProgress(100);
        welcomeSteps.setText("✓  Ubuntu 24.04 ready (bash + apt)\n"
                + "✓  Terminal, Files, Software, Settings\n"
                + "◌  Desktop apps (one tap, ~250 MB Wi-Fi)");
        welcomeStatus.setText(desktopInstalled()
                ? "Everything ready. Open your Ubuntu desktop."
                : "Ubuntu ready. One more tap installs the graphic desktop apps.");
        welcomeAction.setText(desktopInstalled() ? "Open Ubuntu Desktop" :
                "Install Desktop apps (~250 MB, Wi-Fi)");
        welcomeAction.setEnabled(true);
    }
    void hideWelcome() {
        if (welcomeOverlay == null) return;
        View o = welcomeOverlay;
        o.animate().alpha(0f).setDuration(220)
                .withEndAction(() -> content.removeView(o)).start();
        welcomeOverlay = null;
    }

    void installDesktop() {
        if (busy) return;
        if (!ubuntuInstalled()) { dlog("Ubuntu setup runs first — wait for it to finish."); showPage(2); return; }
        if (desktopInstalled()) { dlog("Desktop already installed. Tap Start Ubuntu Desktop."); showPage(2); return; }
        busy = true;
        showPage(2);
        new Thread(() -> {
            try {
                dlog("Installing XFCE + Ubuntu Yaru theme + TigerVNC (~250 MB)…");
                dlog("This takes minutes on Wi-Fi. Keep the app open.");
                String script = "export DEBIAN_FRONTEND=noninteractive; "
                        + "apt-get update && "
                        + "apt-get install -y --no-install-recommends "
                        + "xfce4-session xfwm4 xfce4-panel xfdesktop4 xfce4-terminal "
                        + "xfce4-settings xfce4-appfinder thunar tigervnc-standalone-server "
                        + "dbus-x11 yaru-theme-gtk yaru-theme-icon fonts-ubuntu "
                        + "adwaita-icon-theme x11-xserver-utils; "
                        + "apt-get install -f -y --no-install-recommends >/dev/null 2>&1; "
                        + "dbus-uuidgen > /var/lib/dbus/machine-id 2>/dev/null; "
                        + "test -x /usr/bin/startxfce4 && test -x /usr/bin/vncserver && echo DESKTOP_OK";
                int ec = runUbuntu(script, true);
                if (ec != 0) throw new IOException("apt failed (exit " + ec + ") — check connection and retry");
                configureDesktop();
                writeText(new File(ubuntuRoot, ".astrolinux-desktop"), "xfce-yaru\n");
                dlog("✓ Desktop installed. Tap Open Ubuntu Desktop.");
                runOnUiThread(this::welcomeUbuntuReady);
            } catch (Exception e) {
                dlog("✗ Desktop install failed: " + e.getMessage());
            }
            busy = false;
            runOnUiThread(this::refreshStatus);
            prompt();
        }).start();
    }

    void configureDesktop() throws IOException {
        // VNC session: real XFCE on X11 display :1
        writeText(new File(ubuntuRoot, "root/.vnc/xstartup"),
                "#!/bin/sh\n"
                + "export DISPLAY=:1\n"
                + "unset SESSION_MANAGER\n"
                + "exec dbus-launch --exit-with-session startxfce4\n");
        new File(ubuntuRoot, "root/.vnc/xstartup").setExecutable(true, false);
        // Yaru-dark theme + Ubuntu font + wallpaper (xfconf XML)
        String xf = "root/.config/xfce4/xfconf/xfce-perchannel-xml/";
        writeText(new File(ubuntuRoot, xf + "xsettings.xml"),
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<channel name=\"xsettings\" version=\"1.0\">\n"
                + " <property name=\"Net\" type=\"empty\">\n"
                + "  <property name=\"ThemeName\" type=\"string\" value=\"Yaru-dark\"/>\n"
                + "  <property name=\"IconThemeName\" type=\"string\" value=\"Yaru\"/>\n"
                + " </property>\n"
                + " <property name=\"Gtk\" type=\"empty\">\n"
                + "  <property name=\"FontName\" type=\"string\" value=\"Ubuntu 11\"/>\n"
                + " </property>\n</channel>\n");
        writeText(new File(ubuntuRoot, xf + "xfwm4.xml"),
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<channel name=\"xfwm4\" version=\"1.0\">\n"
                + " <property name=\"general\" type=\"empty\">\n"
                + "  <property name=\"theme\" type=\"string\" value=\"Yaru-dark\"/>\n"
                + "  <property name=\"use_compositing\" type=\"bool\" value=\"false\"/>\n"
                + " </property>\n</channel>\n");
        writeText(new File(ubuntuRoot, xf + "xfce4-desktop.xml"),
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<channel name=\"xfce4-desktop\" version=\"1.0\">\n"
                + " <property name=\"backdrop\" type=\"empty\">\n"
                + "  <property name=\"screen0\" type=\"empty\">\n"
                + "   <property name=\"monitorVNC-0\" type=\"empty\">\n"
                + "    <property name=\"workspace0\" type=\"empty\">\n"
                + "     <property name=\"last-image\" type=\"string\" value=\"/usr/share/backgrounds/astrolinux.jpg\"/>\n"
                + "     <property name=\"image-style\" type=\"int\" value=\"5\"/>\n"
                + "    </property>\n   </property>\n  </property>\n </property>\n</channel>\n");
        // start/stop helpers inside Ubuntu
        writeText(new File(ubuntuRoot, "usr/local/bin/astro-desktop"),
                "#!/bin/bash\n"
                + "export HOME=/root DISPLAY=:1\n"
                + "vncserver -kill :1 >/dev/null 2>&1\n"
                + "rm -f /tmp/.X1-lock /tmp/.X11-unix/X1\n"
                + "exec vncserver :1 -geometry ${1:-1280x720} -depth 24 -localhost yes "
                + "-SecurityTypes None --I-KNOW-THIS-IS-INSECURE\n");
        new File(ubuntuRoot, "usr/local/bin/astro-desktop").setExecutable(true, false);
    }

    void startDesktop() {
        if (!ubuntuInstalled()) { toast("Ubuntu is setting up — one moment"); showPage(2); return; }
        if (!desktopInstalled()) { toast("Install Desktop apps first (Software)"); showPage(2); return; }
        showVnc();
        new Thread(() -> {
            try {
                appendTerm("Starting Ubuntu desktop (XFCE/Yaru on X11 :1)…\n");
                int w = getResources().getDisplayMetrics().widthPixels;
                int h = getResources().getDisplayMetrics().heightPixels;
                int gw = Math.min(w, 900);
                int gh = Math.max(600, gw * h / Math.max(1, w));
                runUbuntu("astro-desktop " + gw + "x" + gh, false);
            } catch (Exception e) {
                appendTerm("Desktop start error: " + e.getMessage() + "\n");
            }
        }).start();
    }

    void showVnc() {
        if (vncOverlay == null) {
            FrameLayout overlay = new FrameLayout(this);
            overlay.setBackgroundColor(Color.BLACK);
            vncView = new VncView(this);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(vncView, new LinearLayout.LayoutParams(-1, 0, 1));
            LinearLayout bar = new LinearLayout(this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setBackgroundColor(Color.parseColor("#1E1E1E"));
            bar.setPadding(dp(8), dp(6), dp(8), dp(6));
            Button close = actionBtn("✕ Close", PANEL, TEXT);
            close.setOnClickListener(v -> hideVnc());
            bar.addView(close, new LinearLayout.LayoutParams(dp(96), dp(48)));
            final EditText keys = new EditText(this);
            keys.setHint("Tap here to type into Ubuntu…");
            keys.setHintTextColor(MUTED);
            keys.setTextColor(TEXT);
            keys.setSingleLine(true);
            keys.setBackgroundColor(PANEL);
            keys.setPadding(dp(12), dp(10), dp(12), dp(10));
            keys.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            keys.setText(" ");
            keys.setSelection(1);
            keys.addTextChangedListener(new TextWatcher() {
                boolean guard = false;
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                public void onTextChanged(CharSequence s, int a, int b, int c) {}
                public void afterTextChanged(Editable e) {
                    if (guard) return;
                    String t = e.toString();
                    if (t.length() > 1) {
                        char ch = t.charAt(t.length() - 1);
                        vncView.tapKey(ch == '\n' ? 0xff0d : ch);
                    } else if (t.length() == 0) {
                        vncView.tapKey(0xff08); // backspace
                    }
                    guard = true;
                    e.replace(0, e.length(), " ");
                    keys.setSelection(1);
                    guard = false;
                }
            });
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(0, dp(48), 1);
            kp.leftMargin = dp(8);
            bar.addView(keys, kp);
            Button enter = actionBtn("⏎", ACCENT, Color.WHITE);
            enter.setOnClickListener(v -> vncView.tapKey(0xff0d));
            LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(dp(64), dp(48));
            ep.leftMargin = dp(8);
            bar.addView(enter, ep);
            col.addView(bar, new LinearLayout.LayoutParams(-1, dp(60)));
            overlay.addView(col, new FrameLayout.LayoutParams(-1, -1));
            vncOverlay = overlay;
            content.addView(vncOverlay, new FrameLayout.LayoutParams(-1, -1));
        }
        hideOverlays();
        vncOverlay.setVisibility(View.VISIBLE);
        content.bringChildToFront(vncOverlay);
        vncView.connect("127.0.0.1", 5901);
        vncView.requestFocus();
    }
    void hideVnc() {
        if (vncView != null) vncView.stop();
        if (vncOverlay != null) vncOverlay.setVisibility(View.GONE);
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
    }
}
