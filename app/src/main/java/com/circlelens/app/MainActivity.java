package com.circlelens.app;

import android.app.*;
import android.os.*;
import android.content.*;
import android.provider.Settings;
import android.widget.*;
import android.graphics.Color;

public class MainActivity extends Activity {
    @Override
    public void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (24 * getResources().getDisplayMetrics().density);
        l.setPadding(p, p, p, p);
        l.setBackgroundColor(0xff17191d);

        TextView t = new TextView(this);
        t.setText("CircleLens");
        t.setTextSize(32);
        t.setTextColor(Color.WHITE);
        l.addView(t);

        TextView d = new TextView(this);
        d.setText("화면에서 원하는 영역을 그려 Google Lens로 검색하세요.\n\n"
                + "아무것도 그리지 않은 상태에서는 화면 아래 [Google 검색] 창과 [전체 번역] 버튼이 보입니다. 검색어를 바로 넣어 구글에서 찾거나, 화면 전체를 기기 안에서 번역해 원문 위에 덮어 볼 수 있습니다.\n\n"
                + "영역을 그리면 그 영역만 밝게 남긴 화면 전체가 Google Lens로 전달됩니다.\n\n"
                + "접근성 서비스는 실행했을 때만 화면을 캡처합니다. 인식·번역은 기기 안에서 하고, 인터넷은 번역 모델을 처음 내려받을 때만 씁니다.\n\n"
                + "• 빠른 실행: 기본 디지털 어시스턴트 앱을 CircleLens로 설정하면 어느 화면에서나 홈 버튼을 길게 눌러 바로 실행할 수 있습니다.\n"
                + "• 빠른 설정 타일이나 플로팅 버튼으로도 실행할 수 있습니다.");
        d.setTextSize(16);
        d.setTextColor(0xffdddddd);
        d.setPadding(0, p / 2, 0, p / 2);
        l.addView(d);

        Button a = new Button(this);
        a.setText("1. 접근성 설정 열기");
        a.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        l.addView(a);

        Button assist = new Button(this);
        assist.setText("2. 홈 버튼 길게 누르기 설정 (기본 어시스턴트)");
        assist.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS));
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
                } catch (Exception e2) {
                    Toast.makeText(this, "설정 > 애플리케이션 > 기본 앱에서 디지털 어시스턴트 앱을 변경하세요", Toast.LENGTH_LONG).show();
                }
            }
        });
        l.addView(assist);

        Button c = new Button(this);
        c.setText("플로팅 검색 버튼 켜기 / 끄기");
        c.setOnClickListener(v -> {
            CaptureService s = CaptureService.instance;
            if (s == null) Toast.makeText(this, "접근성 서비스를 먼저 켜세요", Toast.LENGTH_SHORT).show();
            else s.toggleBubble();
        });
        l.addView(c);

        SharedPreferences prefs = getSharedPreferences("prefs", MODE_PRIVATE);
        Button autoBtn = new Button(this);
        Runnable updateAutoLabel = () -> {
            boolean on = prefs.getBoolean("auto_search", true);
            autoBtn.setText("그린 후 자동 검색: " + (on ? "켜짐 (바로 검색)" : "꺼짐 (버튼 눌러 검색)"));
        };
        updateAutoLabel.run();
        autoBtn.setOnClickListener(v -> {
            boolean next = !prefs.getBoolean("auto_search", true);
            prefs.edit().putBoolean("auto_search", next).apply();
            updateAutoLabel.run();
        });
        l.addView(autoBtn);

        Button clean = new Button(this);
        clean.setText("임시 이미지 모두 삭제");
        clean.setOnClickListener(v -> {
            CaptureService.clean(this, 0);
            Toast.makeText(this, "정리 요청 완료", Toast.LENGTH_SHORT).show();
        });
        l.addView(clean);

        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        setContentView(sv);
    }
}
