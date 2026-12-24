package com.bilel.astrolinux;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;

/**
 * Minimal RFB (VNC) client view: Raw + CopyRect + Hextile encodings,
 * touch -> pointer (tap = left click, drag = drag, long-press = right
 * click), hardware/soft keys -> X keysyms. Built for the localhost
 * TigerVNC server AstroLinux starts inside Ubuntu proot, so raw frames
 * never leave the phone and stay smooth.
 */
public class VncView extends View {
    Bitmap bmp;
    int[] pixels;
    int fbW, fbH;
    volatile boolean running = false;
    volatile String status = "Connecting to Ubuntu desktop…";
    Socket sock;
    DataInputStream in;
    OutputStream out;
    final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Handler handler = new Handler(Looper.getMainLooper());
    float downX, downY;
    boolean longPressed = false;
    Runnable longPressTask;

    public VncView(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        setFocusable(true);
        setFocusableInTouchMode(true);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(42f);
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void connect(final String host, final int port) {
        stop();
        running = true;
        status = "Connecting to Ubuntu desktop…";
        new Thread(() -> {
            try {
                // VNC server may need a few seconds to start inside proot.
                Exception last = null;
                for (int i = 0; i < 40 && running; i++) {
                    try { sock = new Socket(host, port); last = null; break; }
                    catch (Exception e) { last = e; Thread.sleep(500); }
                }
                if (sock == null) throw last != null ? last : new IOException("no server");
                sock.setTcpNoDelay(true);
                in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 1 << 18));
                out = sock.getOutputStream();
                handshake();
                status = "";
                requestUpdate(false);
                while (running) readServerMessage();
            } catch (Exception e) {
                if (running) status = "Desktop connection lost: " + e.getMessage()
                        + "\nTap Start Desktop again.";
                postInvalidate();
            }
        }).start();
    }

    public void stop() {
        running = false;
        try { if (sock != null) sock.close(); } catch (Exception ignored) {}
        sock = null;
    }

    void handshake() throws IOException {
        byte[] ver = readN(12); // "RFB 003.008\n"
        if (ver[0] != 'R') throw new IOException("not a VNC server");
        out.write("RFB 003.008\n".getBytes("US-ASCII"));
        out.flush();
        int nSec = in.readUnsignedByte();
        if (nSec == 0) throw new IOException("VNC security refused");
        byte[] secs = readN(nSec);
        boolean none = false;
        for (byte s : secs) if (s == 1) none = true;
        if (!none) throw new IOException("VNC server wants a password (expected None on localhost)");
        out.write(1); out.flush();               // security type None
        int result = in.readInt();               // SecurityResult
        if (result != 0) throw new IOException("VNC security failed");
        out.write(1); out.flush();               // ClientInit: shared
        fbW = in.readUnsignedShort();
        fbH = in.readUnsignedShort();
        readN(16);                               // server pixel format
        int nameLen = in.readInt();
        if (nameLen > 0 && nameLen < 4096) readN(nameLen);
        pixels = new int[fbW * fbH];
        bmp = Bitmap.createBitmap(fbW, fbH, Bitmap.Config.ARGB_8888);
        // SetPixelFormat: 32bpp, depth 24, little-endian, R<<16 G<<8 B<<0
        byte[] spf = new byte[20];
        spf[0] = 0; spf[4] = 32; spf[5] = 24; spf[6] = 0; spf[7] = 1;
        put16(spf, 8, 255); put16(spf, 10, 255); put16(spf, 12, 255);
        spf[14] = 16; spf[15] = 8; spf[16] = 0;
        out.write(spf);
        // SetEncodings: Hextile, CopyRect, Raw
        byte[] se = new byte[4 + 12];
        se[0] = 2; put16(se, 2, 3);
        put32(se, 4, 5); put32(se, 8, 1); put32(se, 12, 0);
        out.write(se);
        out.flush();
    }

    void requestUpdate(boolean incremental) throws IOException {
        byte[] r = new byte[10];
        r[0] = 3; r[1] = (byte) (incremental ? 1 : 0);
        put16(r, 2, 0); put16(r, 4, 0); put16(r, 6, fbW); put16(r, 8, fbH);
        synchronized (this) { out.write(r); out.flush(); }
    }

    void readServerMessage() throws IOException {
        int type = in.readUnsignedByte();
        if (type == 0) { // FramebufferUpdate
            in.readUnsignedByte();
            int rects = in.readUnsignedShort();
            for (int i = 0; i < rects; i++) {
                int x = in.readUnsignedShort(), y = in.readUnsignedShort();
                int w = in.readUnsignedShort(), h = in.readUnsignedShort();
                int enc = in.readInt();
                if (enc == 0) readRaw(x, y, w, h);
                else if (enc == 1) {
                    int sx = in.readUnsignedShort(), sy = in.readUnsignedShort();
                    copyRect(x, y, w, h, sx, sy);
                } else if (enc == 5) readHextile(x, y, w, h);
                else throw new IOException("unsupported VNC encoding " + enc);
            }
            if (bmp != null) bmp.setPixels(pixels, 0, fbW, 0, 0, fbW, fbH);
            postInvalidate();
            requestUpdate(true);
        } else if (type == 1) { // SetColourMapEntries
            in.readUnsignedByte();
            in.readUnsignedShort();
            int n = in.readUnsignedShort();
            readN(n * 6);
        } else if (type == 2) { // Bell
        } else if (type == 3) { // ServerCutText
            readN(3);
            int len = in.readInt();
            if (len > 0) readN(len);
        } else {
            throw new IOException("unknown VNC message " + type);
        }
    }

    int readPixel() throws IOException {
        int b = in.readUnsignedByte(), g = in.readUnsignedByte();
        int r = in.readUnsignedByte();
        in.readUnsignedByte();
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    void readRaw(int x, int y, int w, int h) throws IOException {
        byte[] buf = readN(w * h * 4);
        int p = 0;
        for (int row = 0; row < h; row++) {
            int base = (y + row) * fbW + x;
            for (int col = 0; col < w; col++) {
                int b = buf[p++] & 0xFF, g = buf[p++] & 0xFF, r = buf[p++] & 0xFF;
                p++;
                if (base + col < pixels.length)
                    pixels[base + col] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
    }

    void copyRect(int x, int y, int w, int h, int sx, int sy) {
        int[] tmp = new int[w * h];
        for (int row = 0; row < h; row++)
            System.arraycopy(pixels, (sy + row) * fbW + sx, tmp, row * w, w);
        for (int row = 0; row < h; row++)
            System.arraycopy(tmp, row * w, pixels, (y + row) * fbW + x, w);
    }

    void readHextile(int x, int y, int w, int h) throws IOException {
        int bg = 0xFF000000, fg = 0xFFFFFFFF;
        for (int ty = y; ty < y + h; ty += 16) {
            int th = Math.min(16, y + h - ty);
            for (int tx = x; tx < x + w; tx += 16) {
                int tw = Math.min(16, x + w - tx);
                int sub = in.readUnsignedByte();
                if ((sub & 1) != 0) { readRaw(tx, ty, tw, th); continue; }
                if ((sub & 2) != 0) bg = readPixel();
                if ((sub & 4) != 0) fg = readPixel();
                for (int row = 0; row < th; row++) {
                    int base = (ty + row) * fbW + tx;
                    for (int col = 0; col < tw; col++) pixels[base + col] = bg;
                }
                if ((sub & 8) == 0) continue;
                int n = in.readUnsignedByte();
                boolean coloured = (sub & 16) != 0;
                for (int i = 0; i < n; i++) {
                    int colour = coloured ? readPixel() : fg;
                    int xy = in.readUnsignedByte();
                    int wh = in.readUnsignedByte();
                    int sx = (xy >> 4) & 0xF, sy = xy & 0xF;
                    int sw = ((wh >> 4) & 0xF) + 1, sh = (wh & 0xF) + 1;
                    for (int row = 0; row < sh && sy + row < th; row++) {
                        int base = (ty + sy + row) * fbW + tx + sx;
                        for (int col = 0; col < sw && sx + col < tw; col++)
                            pixels[base + col] = colour;
                    }
                }
            }
        }
    }

    byte[] readN(int n) throws IOException {
        byte[] buf = new byte[n];
        in.readFully(buf);
        return buf;
    }
    static void put16(byte[] b, int off, int v) {
        b[off] = (byte) (v >> 8); b[off + 1] = (byte) v;
    }
    static void put32(byte[] b, int off, int v) {
        b[off] = (byte) (v >> 24); b[off + 1] = (byte) (v >> 16);
        b[off + 2] = (byte) (v >> 8); b[off + 3] = (byte) v;
    }

    float scale() {
        if (fbW == 0) return 1f;
        return Math.min((float) getWidth() / fbW, (float) getHeight() / fbH);
    }
    int toFbX(float vx) {
        float s = scale();
        float ox = (getWidth() - fbW * s) / 2f;
        return clamp((int) ((vx - ox) / s), 0, fbW - 1);
    }
    int toFbY(float vy) {
        float s = scale();
        float oy = (getHeight() - fbH * s) / 2f;
        return clamp((int) ((vy - oy) / s), 0, fbH - 1);
    }
    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bmp != null && fbW > 0) {
            float s = scale();
            int dw = Math.round(fbW * s), dh = Math.round(fbH * s);
            int ox = (getWidth() - dw) / 2, oy = (getHeight() - dh) / 2;
            canvas.drawBitmap(bmp, null, new Rect(ox, oy, ox + dw, oy + dh), paint);
        } else if (!status.isEmpty()) {
            String[] lines = status.split("\n");
            for (int i = 0; i < lines.length; i++)
                canvas.drawText(lines[i], getWidth() / 2f,
                        getHeight() / 2f + i * 52f, textPaint);
        }
    }

    void sendPointer(int x, int y, int mask) {
        if (out == null) return;
        byte[] m = new byte[6];
        m[0] = 5; m[1] = (byte) mask;
        put16(m, 2, x); put16(m, 4, y);
        new Thread(() -> {
            try { synchronized (VncView.this) { out.write(m); out.flush(); } }
            catch (Exception ignored) {}
        }).start();
    }

    public void sendKey(int keysym, boolean down) {
        if (out == null) return;
        byte[] m = new byte[8];
        m[0] = 4; m[1] = (byte) (down ? 1 : 0);
        put32(m, 4, keysym);
        new Thread(() -> {
            try { synchronized (VncView.this) { out.write(m); out.flush(); } }
            catch (Exception ignored) {}
        }).start();
    }
    public void tapKey(int keysym) { sendKey(keysym, true); sendKey(keysym, false); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (fbW == 0) return true;
        requestFocus();
        int x = toFbX(e.getX()), y = toFbY(e.getY());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY(); longPressed = false;
                sendPointer(x, y, 1);
                longPressTask = () -> {
                    longPressed = true;
                    sendPointer(x, y, 0);
                    sendPointer(x, y, 4); // right button
                    sendPointer(x, y, 0);
                };
                handler.postDelayed(longPressTask, 550);
                break;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(e.getX() - downX) > 24 || Math.abs(e.getY() - downY) > 24)
                    handler.removeCallbacks(longPressTask);
                if (!longPressed) sendPointer(x, y, 1);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPressTask);
                if (!longPressed) sendPointer(x, y, 0);
                break;
        }
        return true;
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent e) {
        int ks = keysym(keyCode, e);
        if (ks > 0) { sendKey(ks, true); return true; }
        return super.onKeyDown(keyCode, e);
    }
    @Override public boolean onKeyUp(int keyCode, KeyEvent e) {
        int ks = keysym(keyCode, e);
        if (ks > 0) { sendKey(ks, false); return true; }
        return super.onKeyUp(keyCode, e);
    }
    static int keysym(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER: return 0xff0d;
            case KeyEvent.KEYCODE_DEL: return 0xff08;
            case KeyEvent.KEYCODE_TAB: return 0xff09;
            case KeyEvent.KEYCODE_ESCAPE: return 0xff1b;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0xff51;
            case KeyEvent.KEYCODE_DPAD_UP: return 0xff52;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0xff53;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0xff54;
            case KeyEvent.KEYCODE_MOVE_HOME: return 0xff50;
            case KeyEvent.KEYCODE_MOVE_END: return 0xff57;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 0xffff;
            case KeyEvent.KEYCODE_SPACE: return 0x20;
            default:
                int u = e.getUnicodeChar();
                return u > 0 ? u : 0;
        }
    }
}
