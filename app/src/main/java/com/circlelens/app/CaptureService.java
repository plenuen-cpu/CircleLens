package com.circlelens.app;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.widget.*;
import androidx.core.content.FileProvider;
import java.io.*;
import java.util.*;

public class CaptureService extends AccessibilityService {
    static CaptureService instance;
    final Handler h = new Handler(Looper.getMainLooper());
    WindowManager wm;
    View bubble, overlay;
    Bitmap screenshot;
    boolean busy = false, wantBubble = false;
    static final long TTL = 120000;

    @Override
    protected void onServiceConnected() {
        instance = this;
        wm = getSystemService(WindowManager.class);
        clean(this, TTL);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() { close(); }

    @Override
    public void onDestroy() {
        instance = null;
        close();
        removeBubble();
        super.onDestroy();
    }

    int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + .5f); }
    void msg(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    boolean isAutoSearch() { return getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("auto_search", true); }

    void toggleBubble() {
        wantBubble = !wantBubble;
        if (wantBubble && !busy) showBubble();
        else removeBubble();
    }

    void showBubble() {
        if (bubble != null || wm == null) return;
        TextView b = new TextView(this);
        b.setText("⌕");
        b.setTextSize(32);
        b.setGravity(Gravity.CENTER);
        b.setTextColor(0xff17212e);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xffc5dbff);
        bg.setCornerRadius(dp(28));
        b.setBackground(bg);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                dp(52), dp(52),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        p.x = dp(12);
        b.setOnClickListener(v -> request(300));
        try {
            wm.addView(b, p);
            bubble = b;
        } catch (Exception e) {
            msg("플로팅 버튼을 표시할 수 없습니다");
        }
    }

    void removeBubble() {
        if (bubble != null) {
            try { wm.removeView(bubble); } catch (Exception ignored) {}
            bubble = null;
        }
    }

    void request(long delay) {
        if (busy) return;
        busy = true;
        removeBubble();
        clean(this, TTL);
        h.postDelayed(() -> {
            if (instance != this || !busy) return;
            if (getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                fail("잠금 화면은 캡처하지 않습니다");
                return;
            }
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                    public void onSuccess(ScreenshotResult r) {
                        HardwareBuffer buf = r.getHardwareBuffer();
                        try {
                            if (instance != CaptureService.this || !busy) return;
                            Bitmap hw = Bitmap.wrapHardwareBuffer(buf, r.getColorSpace());
                            if (hw == null) { fail("캡처 실패"); return; }
                            screenshot = hw.copy(Bitmap.Config.ARGB_8888, false);
                            hw.recycle();
                            if (screenshot == null) { fail("캡처 실패"); return; }
                            showSelection();
                        } catch (Exception e) {
                            fail("캡처 처리 실패");
                        } finally {
                            buf.close();
                        }
                    }

                    public void onFailure(int code) {
                        fail("화면 캡처 실패: " + code);
                    }
                });
            } catch (Exception e) {
                fail("화면 캡처 권한을 확인하세요");
            }
        }, delay);
    }

    void fail(String s) { msg(s); close(); }

    void close() {
        if (overlay != null) {
            try { wm.removeView(overlay); } catch (Exception ignored) {}
            overlay = null;
        }
        if (screenshot != null) {
            screenshot.recycle();
            screenshot = null;
        }
        busy = false;
        if (wantBubble && instance == this) showBubble();
    }

    void showSelection() {
        Selection v = new Selection();
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                -1, -1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        if (Build.VERSION.SDK_INT >= 30) p.setFitInsetsTypes(0);
        try {
            wm.addView(v, p);
            overlay = v;
        } catch (Exception e) {
            fail("선택 화면 표시 실패");
        }
    }

    class Selection extends View {
        final Paint paint = new Paint(3);
        final Path path = new Path();
        final RectF bounds = new RectF();
        boolean drawing = false, ready = false;
        float sx, sy;
        final RectF cancel = new RectF(), search = new RectF();
        final boolean autoSearch = isAutoSearch();

        Selection() {
            super(CaptureService.this);
            setFocusableInTouchMode(true);
            requestFocus();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (screenshot == null) return;
            float scale = Math.min((float) getWidth() / screenshot.getWidth(), (float) getHeight() / screenshot.getHeight());
            float w = screenshot.getWidth() * scale, hh = screenshot.getHeight() * scale;
            sx = (getWidth() - w) / 2;
            sy = (getHeight() - hh) / 2;
            c.drawColor(Color.BLACK);
            paint.setColor(Color.WHITE);
            c.drawBitmap(screenshot, null, new RectF(sx, sy, sx + w, sy + hh), paint);
            if (ready || drawing) {
                c.save();
                c.clipOutRect(bounds);
                c.drawColor(0x88000000);
                c.restore();
                paint.setColor(0xffc5dbff);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(3));
                c.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
            } else {
                c.drawColor(0x44000000);
            }
            float y = getHeight() - dp(76);
            cancel.set(dp(16), y, dp(116), y + dp(48));
            button(c, cancel, "취소", true);
            if (!autoSearch) {
                search.set(getWidth() - dp(132), y, getWidth() - dp(16), y + dp(48));
                button(c, search, "검색", ready);
            }
            paint.setColor(Color.WHITE);
            paint.setTextSize(dp(16));
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(autoSearch ? "검색할 영역을 그리면 바로 검색됩니다" : "검색할 영역을 그리세요", getWidth() / 2f, dp(34), paint);
        }

        void button(Canvas c, RectF r, String t, boolean enabled) {
            paint.setColor(enabled ? 0xffc5dbff : 0xff777777);
            c.drawRoundRect(r, dp(24), dp(24), paint);
            paint.setColor(0xff17212e);
            paint.setTextSize(dp(17));
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(t, r.centerX(), r.centerY() + dp(6), paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (cancel.contains(x, y)) { close(); return true; }
                    if (!autoSearch && search.contains(x, y)) { if (ready) submit(); return true; }
                    drawing = true;
                    ready = false;
                    path.reset();
                    path.moveTo(x, y);
                    bounds.set(x, y, x, y);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (drawing) {
                        path.lineTo(x, y);
                        bounds.set(Math.min(bounds.left, x), Math.min(bounds.top, y), Math.max(bounds.right, x), Math.max(bounds.bottom, y));
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (drawing) {
                        drawing = false;
                        path.lineTo(x, y);
                        bounds.set(Math.min(bounds.left, x), Math.min(bounds.top, y), Math.max(bounds.right, x), Math.max(bounds.bottom, y));
                        ready = bounds.width() > dp(12) && bounds.height() > dp(12);
                        invalidate();
                        if (ready && autoSearch) {
                            submit();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    drawing = false;
                    ready = false;
                    invalidate();
                    return true;
            }
            return true;
        }

        void submit() {
            if (screenshot == null) return;
            float scale = Math.min((float) getWidth() / screenshot.getWidth(), (float) getHeight() / screenshot.getHeight());
            int l = Math.max(0, (int) Math.floor((bounds.left - sx) / scale));
            int t = Math.max(0, (int) Math.floor((bounds.top - sy) / scale));
            int r = Math.min(screenshot.getWidth(), (int) Math.ceil((bounds.right - sx) / scale));
            int b = Math.min(screenshot.getHeight(), (int) Math.ceil((bounds.bottom - sy) / scale));
            if (r <= l || b <= t) { msg("영역을 다시 선택하세요"); return; }
            Bitmap crop = Bitmap.createBitmap(screenshot, l, t, r - l, b - t);
            try { share(crop); }
            finally { if (crop != screenshot) crop.recycle(); close(); }
        }

        @Override
        public boolean onKeyDown(int key, KeyEvent e) {
            if (key == KeyEvent.KEYCODE_BACK) { close(); return true; }
            return super.onKeyDown(key, e);
        }
    }

    void share(Bitmap b) {
        File f = null;
        try {
            Intent base = new Intent(Intent.ACTION_SEND).setType("image/png");
            ComponentName receiver = null;
            for (String pkg : new String[]{"com.google.ar.lens", "com.google.android.googlequicksearchbox"}) {
                for (ResolveInfo ri : getPackageManager().queryIntentActivities(new Intent(base).setPackage(pkg), 0)) {
                    ActivityInfo a = ri.activityInfo;
                    if (a != null && a.exported && a.enabled && (pkg.equals("com.google.ar.lens") || a.name.toLowerCase(Locale.ROOT).contains("lens"))) {
                        receiver = new ComponentName(pkg, a.name);
                        break;
                    }
                }
                if (receiver != null) break;
            }
            if (receiver == null) {
                msg("호환되는 Google Lens 공유 기능이 없습니다. Google 앱/Lens를 확인하세요.");
                return;
            }
            File dir = new File(getCacheDir(), "search");
            dir.mkdirs();
            f = File.createTempFile("lens-", ".png", dir);
            try (FileOutputStream out = new FileOutputStream(f)) {
                if (!b.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("encode");
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
            Intent send = new Intent(base).setComponent(receiver).putExtra(Intent.EXTRA_STREAM, uri);
            send.setClipData(ClipData.newRawUri("선택 영역", uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(send);
            File saved = f;
            h.postDelayed(() -> {
                revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                saved.delete();
            }, TTL);
        } catch (Exception e) {
            if (f != null) f.delete();
            msg("Lens 실행 실패: " + e.getClass().getSimpleName());
        }
    }

    static void clean(Context c, long age) {
        File[] fs = new File(c.getCacheDir(), "search").listFiles();
        if (fs != null) for (File f : fs) if (age == 0 || System.currentTimeMillis() - f.lastModified() >= age) {
            try {
                c.revokeUriPermission(FileProvider.getUriForFile(c, c.getPackageName() + ".files", f), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            f.delete();
        }
    }
}
