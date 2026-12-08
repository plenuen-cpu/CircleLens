package com.circlelens.app;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.app.SearchManager;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import androidx.core.content.FileProvider;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;
import java.io.*;
import java.util.*;
import java.util.regex.Pattern;

public class CaptureService extends AccessibilityService {
    static CaptureService instance;
    final Handler h = new Handler(Looper.getMainLooper());
    WindowManager wm;
    View bubble, overlay, searchPanel;
    Bitmap screenshot;
    /** 온디바이스 OCR 인식기. 한국어·일본어·중국어 세 모델을 동시에 돌리고 결과를 고른다. */
    TextRecognizer recognizer, recognizerJa, recognizerZh;
    /** 온디바이스 번역기(ML Kit Translate). 언어쌍마다 하나씩 만들어 두고 재사용한다. */
    Translator trKoEn, trEnKo, trJaKo, trZhKo;
    boolean busy = false, wantBubble = false;
    static final long TTL = 120000;
    final Pattern HANGUL = Pattern.compile("[\\uAC00-\\uD7A3\\u3131-\\u318E]");
    final Pattern KANA = Pattern.compile("[\\u3040-\\u309F\\u30A0-\\u30FF]");
    final Pattern HANZI = Pattern.compile("[\\u4E00-\\u9FFF]");

    /** OCR 결과 전달 콜백. 메인 스레드에서 호출된다. */
    interface TextCallback { void onText(String text); }

    /** 화면 전체에서 읽은 한 줄. box는 스크린샷(비트맵) 좌표. */
    static class TLine {
        final Rect box;
        final String text;
        /** 0=한국어, 1=일본어, 2=중국어, 3=라틴(영어 등) */
        final int lang;
        String translated;
        TLine(Rect box, String text, int lang) { this.box = box; this.text = text; this.lang = lang; }
    }

    /** 여러 줄 OCR 결과 전달 콜백. */
    interface LinesCallback { void onLines(List<TLine> lines); }

    @Override
    protected void onServiceConnected() {
        instance = this;
        wm = getSystemService(WindowManager.class);
        if (recognizer == null) recognizer = makeRecognizer(0);
        if (recognizerJa == null) recognizerJa = makeRecognizer(1);
        if (recognizerZh == null) recognizerZh = makeRecognizer(2);
        clean(this, TTL);
    }

    /** kind: 0=한국어, 1=일본어, 2=중국어 번들 모델. */
    TextRecognizer makeRecognizer(int kind) {
        try {
            switch (kind) {
                case 1: return TextRecognition.getClient(new JapaneseTextRecognizerOptions.Builder().build());
                case 2: return TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
                default: return TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build());
            }
        } catch (Exception e) {
            return null;
        }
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
        if (recognizerJa != null) {
            try { recognizerJa.close(); } catch (Exception ignored) {}
            recognizerJa = null;
        }
        if (recognizerZh != null) {
            try { recognizerZh.close(); } catch (Exception ignored) {}
            recognizerZh = null;
        }
        closeTranslator(trKoEn);
        closeTranslator(trEnKo);
        closeTranslator(trJaKo);
        closeTranslator(trZhKo);
        trKoEn = trEnKo = trJaKo = trZhKo = null;
        super.onDestroy();
    }

    void closeTranslator(Translator t) {
        if (t != null) {
            try { t.close(); } catch (Exception ignored) {}
        }
    }

    Translator makeTranslator(String source, String target) {
        try {
            return Translation.getClient(new TranslatorOptions.Builder()
                    .setSourceLanguage(source)
                    .setTargetLanguage(target)
                    .build());
        } catch (Exception e) {
            return null;
        }
    }

    /** 언어별 번역기. 0=한→영, 1=일→한, 2=중→한, 3(라틴)=영→한 */
    Translator translatorFor(int lang) {
        switch (lang) {
            case 0:
                if (trKoEn == null) trKoEn = makeTranslator(TranslateLanguage.KOREAN, TranslateLanguage.ENGLISH);
                return trKoEn;
            case 1:
                if (trJaKo == null) trJaKo = makeTranslator(TranslateLanguage.JAPANESE, TranslateLanguage.KOREAN);
                return trJaKo;
            case 2:
                if (trZhKo == null) trZhKo = makeTranslator(TranslateLanguage.CHINESE, TranslateLanguage.KOREAN);
                return trZhKo;
            default:
                if (trEnKo == null) trEnKo = makeTranslator(TranslateLanguage.ENGLISH, TranslateLanguage.KOREAN);
                return trEnKo;
        }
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

    /**
     * 한국어·일본어·중국어 모델을 동시에 돌려 가장 알맞은 텍스트를 고른다.
     * 넘긴 bitmap은 이 메서드 안에서 복사본을 만들어 쓰므로, 호출 뒤 바로 recycle해도 된다.
     */
    void recognizeAll(Bitmap bitmap, TextCallback cb) {
        final TextRecognizer[] rs = {recognizer, recognizerJa, recognizerZh};
        final List<Task<Text>> tasks = new ArrayList<>();
        final List<Integer> kinds = new ArrayList<>();
        final List<Bitmap> owned = new ArrayList<>();
        for (int i = 0; i < rs.length; i++) {
            if (rs[i] == null) continue;
            Bitmap input;
            try {
                input = bitmap.copy(Bitmap.Config.ARGB_8888, false);
            } catch (Exception e) {
                input = null;
            }
            if (input == null) input = bitmap;
            else owned.add(input);
            try {
                tasks.add(rs[i].process(InputImage.fromBitmap(input, 0)));
                kinds.add(i);
            } catch (Exception ignored) {}
        }
        if (tasks.isEmpty()) {
            cb.onText("");
            return;
        }
        Tasks.whenAllComplete(tasks).addOnCompleteListener(done -> {
            String[] results = {"", "", ""};
            List<Task<?>> all = done.getResult();
            for (int k = 0; k < all.size() && k < kinds.size(); k++) {
                Task<?> t = all.get(k);
                if (t == null || !t.isSuccessful()) continue;
                Object r = t.getResult();
                if (r instanceof Text) results[kinds.get(k)] = ((Text) r).getText();
            }
            for (Bitmap b : owned) {
                try { b.recycle(); } catch (Exception ignored) {}
            }
            cb.onText(pickBest(results[0], results[1], results[2]));
        });
    }

    /** 한글 > 가나 > 한자 순으로 해당 문자가 잡힌 결과를 쓰고, 그것도 없으면 가장 긴 결과를 쓴다. */
    String pickBest(String ko, String ja, String zh) {
        if (ko != null && HANGUL.matcher(ko).find()) return ko.trim();
        if (ja != null && KANA.matcher(ja).find()) return ja.trim();
        if (zh != null && HANZI.matcher(zh).find()) return zh.trim();
        String best = "";
        for (String s : new String[]{ko, ja, zh}) {
            if (s == null) continue;
            if (validChars(s) > validChars(best)) best = s;
        }
        return best.trim();
    }

    /** 공백을 뺀 문자 수. 영어·숫자만 있는 영역에서 결과를 고르는 기준. */
    int validChars(String s) {
        if (s == null) return 0;
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (!Character.isWhitespace(s.charAt(i))) n++;
        return n;
    }

    /*
     * ── 화면 전체 일괄 번역용 OCR ─────────────────────────────────────────────
     * 세 모델의 줄(Line)과 boundingBox를 모두 모아, 글자 종류에 맞는 모델의 줄만 남기고
     * 겹치는 줄은 하나로 합친다. 결과의 box는 스크린샷(비트맵) 좌표다.
     */
    void recognizeLinesAll(Bitmap bitmap, LinesCallback cb) {
        final TextRecognizer[] rs = {recognizer, recognizerJa, recognizerZh};
        final List<Task<Text>> tasks = new ArrayList<>();
        final List<Integer> kinds = new ArrayList<>();
        final List<Bitmap> owned = new ArrayList<>();
        for (int i = 0; i < rs.length; i++) {
            if (rs[i] == null) continue;
            Bitmap input;
            try {
                input = bitmap.copy(Bitmap.Config.ARGB_8888, false);
            } catch (Exception e) {
                input = null;
            }
            if (input == null) input = bitmap;
            else owned.add(input);
            try {
                tasks.add(rs[i].process(InputImage.fromBitmap(input, 0)));
                kinds.add(i);
            } catch (Exception ignored) {}
        }
        if (tasks.isEmpty()) {
            cb.onLines(new ArrayList<>());
            return;
        }
        Tasks.whenAllComplete(tasks).addOnCompleteListener(done -> {
            Text[] res = new Text[3];
            List<Task<?>> all = done.getResult();
            for (int k = 0; k < all.size() && k < kinds.size(); k++) {
                Task<?> t = all.get(k);
                if (t == null || !t.isSuccessful()) continue;
                Object r = t.getResult();
                if (r instanceof Text) res[kinds.get(k)] = (Text) r;
            }
            for (Bitmap b : owned) {
                try { b.recycle(); } catch (Exception ignored) {}
            }
            cb.onLines(mergeLines(res[0], res[1], res[2]));
        });
    }

    /**
     * 스크립트가 맞는 모델의 줄을 우선 채택한다: 한자→중국어 모델, 가나→일본어 모델,
     * 한글→한국어 모델, 라틴·숫자만 있는 줄은 먼저 나온 모델 하나.
     * 같은 자리를 두 모델이 읽었으면 먼저 채택된(정확한) 줄을 남긴다.
     */
    List<TLine> mergeLines(Text ko, Text ja, Text zh) {
        List<TLine> cands = new ArrayList<>();
        collectLines(cands, zh, 2);   // 한자만 있는 줄
        collectLines(cands, ja, 1);   // 가나가 있는 줄
        collectLines(cands, ko, 0);   // 한글이 있는 줄
        collectLatin(cands, ko);      // 라틴·숫자만 있는 줄 (한국어 모델 우선)
        collectLatin(cands, ja);
        collectLatin(cands, zh);

        List<TLine> out = new ArrayList<>();
        for (TLine c : cands) {
            boolean dup = false;
            for (TLine o : out) {
                if (boxOverlap(c.box, o.box) > 0.55f) { dup = true; break; }
            }
            if (!dup) out.add(c);
        }
        Collections.sort(out, (a, b) -> a.box.top != b.box.top
                ? Integer.compare(a.box.top, b.box.top)
                : Integer.compare(a.box.left, b.box.left));
        return out;
    }

    /** 한자만 있는 줄. 가나·한글이 섞인 줄은 각각의 모델이 맡는다. */
    void collectLines(List<TLine> out, Text t, int model) {
        if (t == null) return;
        for (Text.TextBlock block : t.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                String s = cleanLine(line.getText());
                if (s.isEmpty()) continue;
                Rect box = line.getBoundingBox();
                if (box == null || box.width() < 2 || box.height() < 2) continue;
                int hg = count(HANGUL, s), kn = count(KANA, s), hz = count(HANZI, s);
                int lang;
                if (hg > 0) {
                    if (model != 0) continue;
                    lang = 0;
                } else if (kn > 0) {
                    if (model != 1) continue;
                    lang = 1;
                } else if (hz > 0) {
                    if (model != 2) continue;
                    lang = 2;
                } else {
                    continue; // 라틴·숫자만 있는 줄은 collectLatin이 맡는다.
                }
                out.add(new TLine(new Rect(box), s, lang));
            }
        }
    }

    /** 한글·가나·한자가 하나도 없는 줄(영어·숫자 등). 모델마다 같은 줄이 나오므로 겹치면 하나만 남는다. */
    void collectLatin(List<TLine> out, Text t) {
        if (t == null) return;
        for (Text.TextBlock block : t.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                String s = cleanLine(line.getText());
                if (s.isEmpty()) continue;
                if (HANGUL.matcher(s).find() || KANA.matcher(s).find() || HANZI.matcher(s).find()) continue;
                Rect box = line.getBoundingBox();
                if (box == null || box.width() < 2 || box.height() < 2) continue;
                out.add(new TLine(new Rect(box), s, 3));
            }
        }
    }

    String cleanLine(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\s+", " ").trim();
        if (s.length() > 400) s = s.substring(0, 400);
        return hasReadable(s) ? s : "";
    }

    /** 글자나 숫자가 하나라도 있어야 번역할 값이 있다. */
    boolean hasReadable(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) return true;
        }
        return false;
    }

    int count(Pattern p, String s) {
        int n = 0;
        java.util.regex.Matcher m = p.matcher(s);
        while (m.find()) n++;
        return n;
    }

    /** 두 상자의 겹침 / 작은 상자 넓이. 같은 자리를 두 모델이 읽었는지 판단한다. */
    float boxOverlap(Rect a, Rect b) {
        int l = Math.max(a.left, b.left), t = Math.max(a.top, b.top);
        int r = Math.min(a.right, b.right), bo = Math.min(a.bottom, b.bottom);
        if (r <= l || bo <= t) return 0f;
        long inter = (long) (r - l) * (bo - t);
        long min = (long) Math.min((long) a.width() * a.height(), (long) b.width() * b.height());
        return min <= 0 ? 0f : (float) inter / min;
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
        removeSearchInput();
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

    /*
     * ── 검색어·질문 입력 ────────────────────────────────────────────────────
     * 선택 화면 위에 포커스를 받는 오버레이 창을 하나 더 띄워 EditText에 키보드를 올린다.
     *   · Google 검색: Enter/검색을 누르면 google.com 검색 결과로 넘어가고 오버레이는 닫힌다.
     *   · Gemini 질문(v0.4.1): Enter/보내기를 누르면 입력한 질문 그대로 제미나이로 보낸다.
     */
    void openSearchInput() { openInputPanel(false); }

    /** 대기 화면 2줄 [✨ Gemini에게 물어보기…] — 질문 입력 패널을 연다. */
    void openGeminiInput() { openInputPanel(true); }

    void openInputPanel(boolean gemini) {
        if (wm == null) return;
        removeSearchInput();
        // gem=true면 제미나이 질문 모드(힌트·보내기 버튼·SEND 아이엠이 액션).
        final boolean gem = gemini;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0x88000000);
        root.setOnClickListener(v -> removeSearchInput());

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFFF1F3F4);
        bg.setCornerRadius(dp(28));
        card.setBackground(bg);
        card.setPadding(dp(16), dp(4), dp(6), dp(4));

        TextView g = new TextView(this);
        g.setText(gem ? "✨" : "G");
        g.setTextSize(gem ? 18 : 20);
        g.setTypeface(Typeface.DEFAULT_BOLD);
        g.setTextColor(0xFF4285F4);
        card.addView(g, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        EditText et = new EditText(this);
        et.setHint(gem ? "Gemini에게 질문 입력…" : "Google 검색");
        et.setHintTextColor(0xFF5F6368);
        et.setTextColor(0xFF1F1F1F);
        et.setTextSize(17);
        et.setSingleLine(true);
        et.setBackground(null);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setImeOptions(gem ? EditorInfo.IME_ACTION_SEND : EditorInfo.IME_ACTION_SEARCH);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, dp(52), 1f);
        elp.leftMargin = dp(10);
        card.addView(et, elp);

        if (gem) {
            // [보내기] — 키보드의 전송 키와 같은 동작.
            TextView send = new TextView(this);
            send.setText("보내기");
            send.setTextSize(15);
            send.setTypeface(Typeface.DEFAULT_BOLD);
            send.setTextColor(0xFF1F1F1F);
            send.setGravity(Gravity.CENTER);
            android.graphics.drawable.GradientDrawable sbg = new android.graphics.drawable.GradientDrawable();
            sbg.setColor(0xFFC5DBFF);
            sbg.setCornerRadius(dp(20));
            send.setBackground(sbg);
            send.setOnClickListener(v -> runGemini(et.getText().toString()));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(76), dp(42));
            slp.leftMargin = dp(6);
            card.addView(send, slp);
        }

        TextView closeBtn = new TextView(this);
        closeBtn.setText("✕");
        closeBtn.setTextSize(18);
        closeBtn.setTextColor(0xFF5F6368);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setOnClickListener(v -> removeSearchInput());
        card.addView(closeBtn, new LinearLayout.LayoutParams(dp(44), dp(48)));

        // 키보드가 화면 아래를 가려도 입력창이 보이도록 화면 위쪽에 둔다.
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(60), Gravity.TOP);
        clp.leftMargin = dp(14);
        clp.rightMargin = dp(14);
        clp.topMargin = dp(96);
        root.addView(card, clp);

        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        try {
            wm.addView(root, p);
            searchPanel = root;
        } catch (Exception e) {
            msg("검색창을 열 수 없습니다");
            return;
        }

        et.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            int wanted = gem ? EditorInfo.IME_ACTION_SEND : EditorInfo.IME_ACTION_SEARCH;
            if (actionId == wanted || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                if (gem) runGemini(et.getText().toString());
                else runSearch(et.getText().toString());
                return true;
            }
            return false;
        });
        et.requestFocus();
        et.postDelayed(() -> {
            if (searchPanel == null) return;
            try {
                InputMethodManager imm = getSystemService(InputMethodManager.class);
                if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
            } catch (Exception ignored) {}
        }, 150);
    }

    void removeSearchInput() {
        if (searchPanel != null) {
            try {
                InputMethodManager imm = getSystemService(InputMethodManager.class);
                if (imm != null) imm.hideSoftInputFromWindow(searchPanel.getWindowToken(), 0);
            } catch (Exception ignored) {}
            try { wm.removeView(searchPanel); } catch (Exception ignored) {}
            searchPanel = null;
        }
    }

    /** 검색어를 구글 검색으로 넘기고 CircleLens 오버레이를 모두 닫는다. */
    void runSearch(String raw) {
        String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) { msg("검색어를 입력하세요"); return; }
        removeSearchInput();
        Uri uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(q));
        boolean opened = false;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            opened = true;
        } catch (Exception ignored) {}
        if (!opened) {
            try {
                Intent w = new Intent(Intent.ACTION_WEB_SEARCH);
                w.putExtra(SearchManager.QUERY, q);
                w.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(w);
                opened = true;
            } catch (Exception ignored) {}
        }
        if (!opened) { msg("검색을 열 앱이 없습니다"); return; }
        close();
    }

    /**
     * v0.4.1: 입력한 질문을 그대로 Gemini로 보낸다.
     *   1순위 — 공식 Gemini 앱(com.google.android.apps.bard)이 있으면 ACTION_SEND로 질문을 넘긴다.
     *   2순위 — 앱이 없거나 실패하면 클립보드에 복사하고 gemini.google.com/app을 열어 붙여넣게 한다.
     */
    void runGemini(String raw) {
        String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) { msg("질문을 입력하세요"); return; }
        if (launchGemini(q)) return;

        boolean copied = false;
        try {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Gemini 질문", q));
                copied = true;
            }
        } catch (Exception ignored) {}
        if (copied) msg("질문을 복사했습니다. Gemini에 붙여넣어 주세요");

        removeSearchInput();
        boolean opened = false;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://gemini.google.com/app"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            opened = true;
        } catch (Exception ignored) {}
        if (!opened) { msg("Gemini를 열 앱이 없습니다"); return; }
        close();
    }

    /** Gemini 앱에 질문을 넘겼으면 true, 앱이 없거나 실행에 실패했으면 false(폴백으로 넘어간다). */
    boolean launchGemini(String q) {
        final String pkg = "com.google.android.apps.bard";
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, q);
            i.setPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.resolveActivity(getPackageManager()) == null) return false;
            removeSearchInput();
            startActivity(i);
            close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    class Selection extends View {
        final Paint paint = new Paint(3);
        final Path path = new Path();
        final RectF bounds = new RectF();
        boolean drawing = false, ready = false, loop = false;
        float sx, sy, startX, startY;
        final RectF cancel = new RectF(), search = new RectF(), copy = new RectF(), translate = new RectF();
        // v0.4.0: 대기 화면 하단 바 / 번역 결과 하단 바 / 번역 중 취소
        // v0.4.1: 대기 화면 2줄째 제미나이 질문 입력 바
        final RectF gSearch = new RectF(), gTranslate = new RectF(), gClose = new RectF(), gGemini = new RectF();
        final RectF tToggle = new RectF(), tClose = new RectF(), tCancel = new RectF();
        final boolean autoSearch = isAutoSearch();

        /** 현재 선택 영역을 잘라 둔 비트맵. 수동 모드의 OCR에만 쓴다. 선택이 바뀌거나 닫힐 때 반드시 recycle. */
        Bitmap crop;
        /** OCR 요청 번호. 값이 바뀌면 이전 요청의 결과는 버린다. */
        int ocrSeq = 0;
        boolean ocrRunning = false, ocrDone = false, ocrFound = false;
        String recognized = "";

        // v0.4.0:화면 전체 일괄 번역 상태
        final List<TLine> tLines = new ArrayList<>();
        int tSeq = 0;
        boolean translating = false, translated = false, showTranslated = true;
        String translateStatus = "";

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
            paint.setStyle(Paint.Style.FILL);
            paint.setAntiAlias(true);
            paint.setColor(Color.WHITE);
            c.drawBitmap(screenshot, null, new RectF(sx, sy, sx + w, sy + hh), paint);

            if (ready || drawing) {
                // 그린 영역(path 또는 외접 사각형) 안은 원본 밝기, 바깥만 어둡게.
                c.save();
                c.clipOutPath(selectionClip());
                c.drawColor(0x88000000);
                c.restore();
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(0xffc5dbff);
                paint.setStrokeWidth(dp(3));
                c.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
            } else if (translated) {
                if (showTranslated) drawTranslation(c);
            } else if (translating) {
                c.drawColor(0x55000000);
            } else {
                c.drawColor(0x44000000);
            }

            drawHeader(c);

            if (translated) drawTranslateBar(c);
            else if (translating) drawCancelBar(c);
            else if (ready) drawOcrBar(c);
            else if (!drawing) drawIdleBar(c);
        }

        /** 화면에서 밝게 남길 영역. 손으로 닫힌 고리를 그렸으면 그 경로, 아니면 외접 사각형. */
        Path selectionClip() {
            Path p = new Path();
            if (loop && !path.isEmpty()) p.set(path);
            else p.addRoundRect(bounds, dp(12), dp(12), Path.Direction.CW);
            return p;
        }

        void drawHeader(Canvas c) {
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(Color.WHITE);
            tp.setTextSize(dp(15));
            tp.setTextAlign(Paint.Align.CENTER);
            CharSequence el = TextUtils.ellipsize(header(), tp,
                    Math.max(dp(80), getWidth() - dp(56)), TextUtils.TruncateAt.END);
            float tw = tp.measureText(el.toString());
            float cx = getWidth() / 2f, cy = dp(40);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xCC17212E);
            c.drawRoundRect(cx - tw / 2f - dp(14), cy - dp(17), cx + tw / 2f + dp(14), cy + dp(10),
                    dp(14), dp(14), paint);
            c.drawText(el, 0, el.length(), cx, cy, tp);
        }

        String header() {
            if (translating) return translateStatus.isEmpty() ? "번역 준비 중…" : translateStatus;
            if (translated) return showTranslated ? "번역 결과" : "원문";
            if (ocrRunning) return "텍스트를 인식하는 중…";
            if (ocrFound) return "인식: " + recognized.replaceAll("\\s+", " ");
            if (ocrDone) return autoSearch ? "텍스트가 없습니다" : "텍스트가 없습니다 · 검색을 누르세요";
            return autoSearch ? "영역을 그리면 바로 Lens로 검색됩니다" : "검색할 영역을 그리세요";
        }

        /** 화면 아래 시스템 내비게이션 영역 높이(px). 이 영역을 비워 두고 바를 올린다. */
        float navBottomInset() {
            float inset = dp(48); // 내비 인셋을 못 읽어도 3버튼 내비 높이만큼은 비워 둔다.
            try {
                WindowInsets wi = getRootWindowInsets();
                if (wi != null) {
                    int b = wi.getInsets(WindowInsets.Type.navigationBars()).bottom;
                    if (b > inset) inset = b + dp(8);
                }
            } catch (Throwable ignored) {}
            return inset;
        }

        /**
         * 대기 화면 2줄:
         *   1줄 [ G Google 검색… ] [ 🌐 전체 번역 ] [ ✕ ]
         *   2줄 [ ✨ Gemini에게 물어보기… ]
         * 두 줄 모두 내비게이션 바 위에 오도록 아래에서 위로 쌓는다.
         */
        void layoutIdleBar() {
            float pad = dp(14), gap = dp(8), bh = dp(54);
            float bottom = getHeight() - navBottomInset();
            float y2 = bottom - bh;            // 2줄(제미나이) 윗변
            float y1 = y2 - dp(10) - bh;       // 1줄(구글 검색) 윗변
            float closeW = dp(50), transW = dp(110);
            float searchW = Math.max(dp(96), getWidth() - 2 * pad - closeW - transW - 2 * gap);
            gSearch.set(pad, y1, pad + searchW, y1 + bh);
            gTranslate.set(gSearch.right + gap, y1, gSearch.right + gap + transW, y1 + bh);
            gClose.set(gTranslate.right + gap, y1, gTranslate.right + gap + closeW, y1 + bh);
            gGemini.set(pad, y2, getWidth() - pad, y2 + bh);
        }

        void drawIdleBar(Canvas c) {
            layoutIdleBar();
            // 구글 검색창
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFF8F9FA);
            float r = gSearch.height() / 2f;
            c.drawRoundRect(gSearch, r, r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(0xFFDADCE0);
            c.drawRoundRect(gSearch, r, r, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setColor(0xFF4285F4);
            paint.setTextSize(dp(20));
            c.drawText("G", gSearch.left + dp(18), gSearch.centerY() + dp(7), paint);
            paint.setTypeface(Typeface.DEFAULT);
            paint.setColor(0xFF5F6368);
            paint.setTextSize(dp(16));
            c.drawText("Google 검색", gSearch.left + dp(46), gSearch.centerY() + dp(6), paint);

            // 전체 번역
            paint.setColor(0xffc5dbff);
            float tr = gTranslate.height() / 2f;
            c.drawRoundRect(gTranslate, tr, tr, paint);
            paint.setColor(0xff17212e);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(dp(15));
            c.drawText("🌐 전체 번역", gTranslate.centerX(), gTranslate.centerY() + dp(6), paint);

            // 닫기
            paint.setColor(0xE617212E);
            c.drawCircle(gClose.centerX(), gClose.centerY(), gClose.width() / 2f, paint);
            paint.setColor(Color.WHITE);
            paint.setTextSize(dp(18));
            c.drawText("✕", gClose.centerX(), gClose.centerY() + dp(6), paint);

            // 제미나이 질문 입력창 (2줄째)
            float gr = gGemini.height() / 2f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF17212E);
            c.drawRoundRect(gGemini, gr, gr, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(0xFF3C4A63);
            c.drawRoundRect(gGemini, gr, gr, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setColor(0xFF8AB4F8);
            paint.setTextSize(dp(18));
            c.drawText("✨", gGemini.left + dp(18), gGemini.centerY() + dp(6), paint);
            paint.setColor(0xFFD2E3FC);
            paint.setTextSize(dp(16));
            c.drawText("Gemini에게 물어보기…", gGemini.left + dp(46), gGemini.centerY() + dp(6), paint);
        }

        /** 수동 모드 선택 후: [취소] [복사] [번역] [검색] */
        void drawOcrBar(Canvas c) {
            float y = getHeight() - dp(76);
            float pad = dp(16), gap = dp(8);
            if (ocrFound) {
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
                search.set(getWidth() - dp(132), y, getWidth() - pad, y + dp(48));
                button(c, search, "검색", true);
            }
        }

        void button(Canvas c, RectF r, String t, boolean enabled) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(enabled ? 0xffc5dbff : 0xff777777);
            c.drawRoundRect(r, dp(24), dp(24), paint);
            paint.setColor(0xff17212e);
            paint.setTextSize(dp(17));
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(t, r.centerX(), r.centerY() + dp(6), paint);
        }

        /** 번역 중 하단 [취소] */
        void layoutCancelBar() {
            float bh = dp(46), bw = dp(100);
            float y = getHeight() - dp(104);
            tCancel.set((getWidth() - bw) / 2f, y, (getWidth() + bw) / 2f, y + bh);
        }

        void drawCancelBar(Canvas c) {
            layoutCancelBar();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xE617212E);
            c.drawRoundRect(tCancel, tCancel.height() / 2f, tCancel.height() / 2f, paint);
            paint.setColor(Color.WHITE);
            paint.setTextSize(dp(16));
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText("취소", tCancel.centerX(), tCancel.centerY() + dp(6), paint);
        }

        /** 번역 결과 하단: [원문 보기 / 번역 보기] [닫기] */
        void layoutTranslateBar() {
            float pad = dp(14), gap = dp(8), bh = dp(52);
            float y = getHeight() - dp(106);
            tToggle.set(pad, y, pad + dp(136), y + bh);
            tClose.set(tToggle.right + gap, y, tToggle.right + gap + dp(92), y + bh);
        }

        void drawTranslateBar(Canvas c) {
            layoutTranslateBar();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xffc5dbff);
            c.drawRoundRect(tToggle, tToggle.height() / 2f, tToggle.height() / 2f, paint);
            paint.setColor(0xff17212e);
            paint.setTextSize(dp(16));
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(showTranslated ? "원문 보기" : "번역 보기", tToggle.centerX(), tToggle.centerY() + dp(6), paint);
            paint.setColor(0xE617212E);
            c.drawRoundRect(tClose, tClose.height() / 2f, tClose.height() / 2f, paint);
            paint.setColor(Color.WHITE);
            c.drawText("닫기", tClose.centerX(), tClose.centerY() + dp(6), paint);
        }

        /** 스크린샷 좌표의 boundingBox마다 번역문을 어두운 둥근 배경 + 흰 글씨로 덮어 그린다. */
        void drawTranslation(Canvas c) {
            if (screenshot == null) return;
            float scale = Math.min((float) getWidth() / screenshot.getWidth(), (float) getHeight() / screenshot.getHeight());
            for (TLine ln : tLines) {
                String text = ln.translated;
                if (text == null) continue;
                text = text.trim();
                if (text.isEmpty()) continue;
                RectF r = new RectF(
                        sx + ln.box.left * scale, sy + ln.box.top * scale,
                        sx + ln.box.right * scale, sy + ln.box.bottom * scale);
                drawBoxLabel(c, text, r);
            }
        }

        void drawBoxLabel(Canvas c, String text, RectF box) {
            float bw = Math.max(dp(6), box.width());
            float bh = Math.max(dp(6), box.height());
            RectF r = new RectF(box.left, box.top, box.left + bw, box.top + bh);
            paint.setStyle(Paint.Style.FILL);
            paint.setAntiAlias(true);
            paint.setColor(0xD917212E);
            float rad = Math.min(dp(5), bh / 3f);
            c.drawRoundRect(r, rad, rad, paint);

            float maxW = Math.max(dp(8), bw - dp(6));
            float maxH = Math.max(dp(6), bh - dp(2));
            StaticLayout sl = fitLayout(text, maxW, maxH, bh);
            if (sl == null) return;
            c.save();
            c.clipRect(r);
            c.translate(r.left + (bw - maxW) / 2f, r.centerY() - sl.getHeight() / 2f);
            sl.draw(c);
            c.restore();
        }

        /** 상자 높이에 맞춰 글자 크기를 줄여 가며, 상자 안에 들어가는 레이아웃을 고른다. */
        StaticLayout fitLayout(String text, float maxW, float maxH, float boxH) {
            float size = Math.max(dp(10), Math.min(boxH * 0.62f, dp(28)));
            StaticLayout last = null;
            for (; size >= dp(8); size -= dp(0.5f)) {
                TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
                tp.setColor(Color.WHITE);
                tp.setTextSize(size);
                StaticLayout sl = buildLayout(text, tp, maxW, dp(6));
                if (sl == null) return null;
                last = sl;
                if (sl.getHeight() <= maxH) return sl;
            }
            return last;
        }

        StaticLayout buildLayout(String text, TextPaint tp, float width, int maxLines) {
            try {
                return StaticLayout.Builder.obtain(text, 0, text.length(), tp, Math.max(1, (int) width))
                        .setAlignment(Layout.Alignment.ALIGN_CENTER)
                        .setIncludePad(false)
                        .setLineSpacing(0f, 1f)
                        .setMaxLines(maxLines)
                        .build();
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (translating) {
                        layoutCancelBar();
                        if (tCancel.contains(x, y)) cancelTranslate();
                        return true;
                    }
                    if (translated) {
                        layoutTranslateBar();
                        if (tClose.contains(x, y)) { close(); return true; }
                        if (tToggle.contains(x, y)) { showTranslated = !showTranslated; invalidate(); return true; }
                        return true;
                    }
                    if (!ready) {
                        layoutIdleBar();
                        if (gSearch.contains(x, y)) { openSearchInput(); return true; }
                        if (gTranslate.contains(x, y)) { startFullTranslate(); return true; }
                        if (gClose.contains(x, y)) { close(); return true; }
                        if (gGemini.contains(x, y)) { openGeminiInput(); return true; }
                    } else {
                        if (cancel.contains(x, y)) { close(); return true; }
                        if (ocrFound && copy.contains(x, y)) { copyText(); return true; }
                        if (ocrFound && translate.contains(x, y)) { translateText(); return true; }
                        if (!search.isEmpty() && search.contains(x, y)) { submit(); return true; }
                    }
                    // 새로운 선택을 시작하면 진행 중인 OCR 결과와 이전 크롭은 버린다.
                    ocrSeq++;
                    ocrRunning = false;
                    ocrDone = false;
                    ocrFound = false;
                    recognized = "";
                    recycleCrop();
                    drawing = true;
                    ready = false;
                    loop = false;
                    startX = x;
                    startY = y;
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
                        // 손으로 시작점 근처까지 닫힌 고리를 그렸으면 그 path 내부를 선택 영역으로 쓴다.
                        loop = ready && Math.hypot(x - startX, y - startY) <= dp(36)
                                && bounds.width() > dp(24) && bounds.height() > dp(24);
                        invalidate();
                        if (ready) {
                            if (autoSearch) autoSubmit();
                            else beginOcr();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    drawing = false;
                    ready = false;
                    loop = false;
                    ocrSeq++;
                    ocrRunning = false;
                    ocrFound = false;
                    recycleCrop();
                    invalidate();
                    return true;
            }
            return true;
        }

        /**
         * 자동 검색(auto_search) 경로: 손을 떼는 즉시 Lens로 보내고 선택 화면을 닫는다.
         * 보내는 이미지는 잘라 확대한 조각이 아니라 화면 전체이며, 고른 영역만 밝고 바깥은 어둡다.
         */
        void autoSubmit() {
            Bitmap full = dimmedFull();
            if (full == null) { msg("영역을 다시 선택하세요"); return; }
            try { share(full); }
            finally { full.recycle(); close(); }
        }

        /** [검색] — 선택 영역만 밝게 남긴 화면 전체 이미지를 Google Lens로 보낸다. */
        void submit() {
            Bitmap full = dimmedFull();
            if (full == null) { msg("영역을 다시 선택하세요"); return; }
            try { share(full); }
            finally { full.recycle(); close(); }
        }

        /**
         * 스크린샷 전체 크기의 새 비트맵을 만들어, 선택 영역(path 또는 외접 사각형) 바깥만
         * 반투명 검정(0x99000000)으로 덮는다. 잘라내기·확대는 하지 않는다.
         */
        Bitmap dimmedFull() {
            if (screenshot == null || getWidth() == 0 || getHeight() == 0) return null;
            float scale = Math.min((float) getWidth() / screenshot.getWidth(), (float) getHeight() / screenshot.getHeight());
            if (scale <= 0) return null;
            Path bp = new Path();
            if (loop && !path.isEmpty()) {
                Matrix m = new Matrix();
                m.setScale(1f / scale, 1f / scale);
                m.postTranslate(-sx / scale, -sy / scale);
                bp.set(path);
                bp.transform(m);
            } else {
                RectF r = new RectF(
                        (bounds.left - sx) / scale, (bounds.top - sy) / scale,
                        (bounds.right - sx) / scale, (bounds.bottom - sy) / scale);
                if (!r.intersect(0, 0, screenshot.getWidth(), screenshot.getHeight())) return null;
                if (r.width() < 2 || r.height() < 2) return null;
                bp.addRoundRect(r, dp(12) / scale, dp(12) / scale, Path.Direction.CW);
            }
            Bitmap out;
            try {
                out = screenshot.copy(Bitmap.Config.ARGB_8888, true);
            } catch (Exception e) {
                return null;
            }
            if (out == null) return null;
            Canvas c = new Canvas(out);
            c.save();
            c.clipOutPath(bp);
            c.drawColor(0x99000000);
            c.restore();
            return out;
        }

        /** 현재 선택 영역을 crop 비트맵으로 만든다(수동 모드 OCR용). 실패하면 false. */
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

        /** 선택이 끝나면 온디바이스 OCR을 비동기로 돌린다(수동 모드). */
        void beginOcr() {
            if (!makeCrop()) { msg("영역을 다시 선택하세요"); return; }
            if (recognizer == null && recognizerJa == null && recognizerZh == null) {
                // 인식기를 못 만들면 예전 동작(검색 버튼)으로 그대로 간다.
                ocrDone = true;
                invalidate();
                return;
            }
            ocrRunning = true;
            ocrFound = false;
            ocrDone = false;
            recognized = "";
            final int mySeq = ++ocrSeq;
            invalidate();
            recognizeAll(crop, text -> onOcr(mySeq, text));
        }

        void onOcr(int seq, String raw) {
            if (seq != ocrSeq || overlay != this || getParent() == null) return;
            ocrRunning = false;
            ocrDone = true;
            recognized = raw == null ? "" : raw.trim();
            ocrFound = !recognized.isEmpty();
            invalidate();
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

        /*
         * ── 전체 화면 일괄 번역 ──────────────────────────────────────────────
         * 화면을 그대로 둔 채 스크린샷 전체를 읽고, 줄마다 언어를 판별해 기기 안에서 번역한 뒤
         * 각 줄의 boundingBox 자리에 번역문을 덮어 그린다.
         */
        void startFullTranslate() {
            if (translating || translated) return;
            if (screenshot == null) { msg("화면 캡처가 없습니다"); return; }
            if (recognizer == null && recognizerJa == null && recognizerZh == null) {
                msg("OCR 모델을 사용할 수 없습니다");
                return;
            }
            translating = true;
            translated = false;
            showTranslated = true;
            tLines.clear();
            translateStatus = "텍스트를 인식하는 중…";
            invalidate();
            final int mySeq = ++tSeq;
            recognizeLinesAll(screenshot, lines -> onScreenLines(mySeq, lines));
        }

        void onScreenLines(int seq, List<TLine> lines) {
            if (seq != tSeq || overlay != this || getParent() == null) return;
            tLines.clear();
            if (lines != null) tLines.addAll(lines);
            if (tLines.isEmpty()) {
                translating = false;
                translateStatus = "";
                msg("인식된 텍스트가 없습니다");
                invalidate();
                return;
            }
            translateStatus = "번역 모델 준비 중…";
            invalidate();
            translateAll(seq);
        }

        void translateAll(int seq) {
            final Map<Integer, List<TLine>> groups = new LinkedHashMap<>();
            for (TLine ln : tLines) {
                List<TLine> g = groups.get(ln.lang);
                if (g == null) { g = new ArrayList<>(); groups.put(ln.lang, g); }
                g.add(ln);
            }
            final Map<Integer, Translator> clients = new HashMap<>();
            final List<Task<Void>> downloads = new ArrayList<>();
            for (Integer lang : new ArrayList<>(groups.keySet())) {
                Translator t = translatorFor(lang);
                if (t == null) { groups.remove(lang); continue; }
                clients.put(lang, t);
                try {
                    downloads.add(t.downloadModelIfNeeded(new DownloadConditions.Builder().build()));
                } catch (Exception e) {
                    groups.remove(lang);
                }
            }
            if (groups.isEmpty()) { failTranslate(seq, "번역 엔진을 준비하지 못했습니다"); return; }
            Tasks.whenAllComplete(downloads).addOnCompleteListener(d -> {
                if (seq != tSeq) return;
                List<Task<?>> all = d.getResult();
                for (Task<?> t : all) {
                    if (t != null && !t.isSuccessful()) {
                        failTranslate(seq, "번역 모델을 내려받지 못했습니다. 인터넷 연결을 확인하세요");
                        return;
                    }
                }
                if (overlay != this) return;
                translateStatus = "번역 중…";
                invalidate();
                final int[] pending = {groups.size()};
                for (Map.Entry<Integer, List<TLine>> e : groups.entrySet()) {
                    translateGroup(clients.get(e.getKey()), e.getValue(), 0, seq, () -> {
                        if (--pending[0] == 0) finishTranslate(seq);
                    });
                }
            });
        }

        /** 한 언어씩 차례대로 번역한다. 한 줄이 실패해도 나머지는 계속 간다. */
        void translateGroup(Translator tr, List<TLine> group, int i, int seq, Runnable done) {
            if (seq != tSeq) { done.run(); return; }
            if (i >= group.size()) { done.run(); return; }
            final TLine ln = group.get(i);
            try {
                tr.translate(ln.text).addOnCompleteListener(t -> {
                    if (t.isSuccessful()) {
                        try { ln.translated = t.getResult(); } catch (Exception ignored) {}
                    }
                    translateGroup(tr, group, i + 1, seq, done);
                });
            } catch (Exception e) {
                translateGroup(tr, group, i + 1, seq, done);
            }
        }

        void finishTranslate(int seq) {
            if (seq != tSeq) return;
            translating = false;
            translated = true;
            showTranslated = true;
            translateStatus = "";
            invalidate();
        }

        void failTranslate(int seq, String m) {
            if (seq != tSeq) return;
            translating = false;
            translated = false;
            translateStatus = "";
            msg(m);
            invalidate();
        }

        void cancelTranslate() {
            tSeq++;
            translating = false;
            translated = false;
            tLines.clear();
            translateStatus = "";
            invalidate();
        }

        void release() {
            tSeq++;
            translating = false;
            ocrSeq++;
            ocrRunning = false;
            recycleCrop();
        }

        @Override
        protected void onDetachedFromWindow() {
            tSeq++;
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
