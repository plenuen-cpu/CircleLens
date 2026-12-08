package com.circlelens.app;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.*;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.widget.*;
import androidx.core.content.FileProvider;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;
import java.io.*;
import java.util.*;
import java.util.regex.Pattern;

public class CaptureService extends AccessibilityService {
    static CaptureService instance;
    final Handler h = new Handler(Looper.getMainLooper());
    WindowManager wm;
    View bubble, overlay;
    Bitmap screenshot;
    TextRecognizer recognizer;
    boolean busy = false, wantBubble = false;
    static final long TTL = 120000;
    static final Pattern HANGUL = Pattern.compile("[\\uAC00-\\uD7A3\\u3131-\\u318E]");

    @Override
    protected void onServiceConnected() {
        instance = this;
        wm = getSystemService(WindowManager.class);
        if (recognizer == null) {
            try {
                recognizer = TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build());
            } catch (Exception ignored) {
                recognizer = null;
            }
        }
        clean(this, TTL);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() { close(); }

    @Override
    public void onDestroy() {
        instance = null;
        close();
        removeBubble();
        if (recognizer != null) {
            try { recognizer.close(); } catch (Exception ignored) {}
            recognizer = null;
        }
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
            if (overlay instanceof Selection) ((Selection) overlay).release();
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
        final RectF cancel = new RectF(), search = new RectF(), copy = new RectF(), translate = new RectF();
        final boolean autoSearch = isAutoSearch();

        /** 현재 선택 영역을 잘라 둔 비트맵. 검색에 쓰고, 선택이 바뀌거나 닫힐 때 반드시 recycle. */
        Bitmap crop;
        /** OCR 요청 번호. 값이 바뀌면 이전 요청의 결과는 버린다. */
        int ocrSeq = 0;
        boolean ocrRunning = false, ocrDone = false, ocrFound = false;
        String recognized = "";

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
            float pad = dp(16), gap = dp(8);
            if (ocrFound) {
                // [취소] [복사] [번역] [검색] — 화면 폭을 4등분해 균등 배치
                float bw = (getWidth() - 2 * pad - 3 * gap) / 4f;
                cancel.set(pad, y, pad + bw, y + dp(48));
                copy.set(pad + bw + gap, y, pad + 2 * bw + gap, y + dp(48));
                translate.set(pad + 2 * (bw + gap), y, pad + 3 * bw + 2 * gap, y + dp(48));
                search.set(pad + 3 * (bw + gap), y, getWidth() - pad, y + dp(48));
                button(c, cancel, "취소", true);
                button(c, copy, "복사", true);
                button(c, translate, "번역", true);
                button(c, search, "검색", true);
            } else {
                cancel.set(pad, y, pad + dp(100), y + dp(48));
                button(c, cancel, "취소", true);
                copy.setEmpty();
                translate.setEmpty();
                if (!autoSearch) {
                    search.set(getWidth() - dp(132), y, getWidth() - pad, y + dp(48));
                    button(c, search, "검색", ready);
                } else {
                    search.setEmpty();
                }
            }
            paint.setColor(Color.WHITE);
            paint.setTextSize(dp(16));
            paint.setTextAlign(Paint.Align.CENTER);
            String head = header();
            TextPaint tp = new TextPaint(paint);
            tp.setColor(Color.WHITE);
            tp.setTextSize(dp(16));
            tp.setTextAlign(Paint.Align.CENTER);
            CharSequence el = TextUtils.ellipsize(head, tp, Math.max(dp(60), getWidth() - dp(32)), TextUtils.TruncateAt.END);
            c.drawText(el.toString(), getWidth() / 2f, dp(34), tp);
        }

        String header() {
            if (ocrRunning) return "텍스트를 인식하는 중…";
            if (ocrFound) return "인식: " + recognized.replaceAll("\\s+", " ");
            if (ocrDone) return autoSearch ? "텍스트가 없습니다" : "텍스트가 없습니다 · 검색을 누르세요";
            return autoSearch ? "검색할 영역을 그리면 바로 검색됩니다" : "검색할 영역을 그리세요";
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
                    if (ocrFound && copy.contains(x, y)) { copyText(); return true; }
                    if (ocrFound && translate.contains(x, y)) { translateText(); return true; }
                    if (!search.isEmpty() && search.contains(x, y)) { if (ready) submit(); return true; }
                    // 새로운 선택을 시작하면 진행 중인 OCR 결과와 이전 크롭은 버린다.
                    ocrSeq++;
                    ocrRunning = false;
                    ocrDone = false;
                    ocrFound = false;
                    recognized = "";
                    recycleCrop();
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
                        if (ready) beginOcr();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    drawing = false;
                    ready = false;
                    ocrSeq++;
                    ocrRunning = false;
                    ocrFound = false;
                    recycleCrop();
                    invalidate();
                    return true;
            }
            return true;
        }

        /** 현재 선택 영역을 crop 비트맵으로 만든다. 실패하면 false. */
        boolean makeCrop() {
            if (screenshot == null || getWidth() == 0 || getHeight() == 0) return false;
            float scale = Math.min((float) getWidth() / screenshot.getWidth(), (float) getHeight() / screenshot.getHeight());
            int l = Math.max(0, (int) Math.floor((bounds.left - sx) / scale));
            int t = Math.max(0, (int) Math.floor((bounds.top - sy) / scale));
            int r = Math.min(screenshot.getWidth(), (int) Math.ceil((bounds.right - sx) / scale));
            int b = Math.min(screenshot.getHeight(), (int) Math.ceil((bounds.bottom - sy) / scale));
            if (r <= l || b <= t) return false;
            recycleCrop();
            try {
                crop = Bitmap.createBitmap(screenshot, l, t, r - l, b - t);
            } catch (Exception e) {
                crop = null;
            }
            return crop != null;
        }

        void recycleCrop() {
            if (crop != null) {
                crop.recycle();
                crop = null;
            }
        }

        /** 선택이 끝나면 온디바이스 OCR을 비동기로 돌린다. */
        void beginOcr() {
            if (!makeCrop()) { msg("영역을 다시 선택하세요"); return; }
            if (recognizer == null) {
                // 인식기를 못 만들면 예전 동작(자동 검색/검색 버튼)으로 그대로 간다.
                ocrDone = true;
                if (autoSearch) submit();
                else invalidate();
                return;
            }
            ocrRunning = true;
            ocrFound = false;
            ocrDone = false;
            recognized = "";
            final int mySeq = ++ocrSeq;
            invalidate();
            Bitmap input = crop;
            Bitmap ocrBitmap = null;
            try {
                ocrBitmap = crop.copy(Bitmap.Config.ARGB_8888, false);
            } catch (Exception ignored) {}
            if (ocrBitmap != null) input = ocrBitmap;
            final Bitmap pending = ocrBitmap;
            try {
                InputImage image = InputImage.fromBitmap(input, 0);
                recognizer.process(image)
                        .addOnSuccessListener(t -> {
                            if (pending != null) pending.recycle();
                            onOcr(mySeq, t == null ? "" : t.getText());
                        })
                        .addOnFailureListener(e -> {
                            if (pending != null) pending.recycle();
                            onOcr(mySeq, "");
                        });
            } catch (Exception e) {
                if (pending != null) pending.recycle();
                onOcr(mySeq, "");
            }
        }

        void onOcr(int seq, String raw) {
            if (seq != ocrSeq || overlay != this || getParent() == null) return;
            ocrRunning = false;
            ocrDone = true;
            recognized = raw == null ? "" : raw.trim();
            ocrFound = !recognized.isEmpty();
            invalidate();
            if (!ocrFound && autoSearch && ready) submit();
        }

        void copyText() {
            if (!ocrFound) return;
            try {
                ClipboardManager cm = getSystemService(ClipboardManager.class);
                cm.setPrimaryClip(ClipData.newPlainText("CircleLens", recognized));
                msg("클립보드에 복사되었습니다");
                close();
            } catch (Exception e) {
                msg("클립보드 복사 실패");
            }
        }

        void translateText() {
            if (!ocrFound) return;
            String tl = HANGUL.matcher(recognized).find() ? "en" : "ko";
            Uri uri = Uri.parse("https://translate.google.com/?sl=auto&tl=" + tl + "&text=" + Uri.encode(recognized));
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, uri);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                close();
            } catch (Exception e) {
                msg("번역을 열 앱이 없습니다");
            }
        }

        /** [검색] — 잘라 둔 영역을 Google Lens로 보낸다. */
        void submit() {
            if (crop == null && !makeCrop()) { msg("영역을 다시 선택하세요"); return; }
            try { share(crop); }
            finally { close(); }
        }

        void release() {
            ocrSeq++;
            ocrRunning = false;
            recycleCrop();
        }

        @Override
        protected void onDetachedFromWindow() {
            recycleCrop();
            super.onDetachedFromWindow();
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
