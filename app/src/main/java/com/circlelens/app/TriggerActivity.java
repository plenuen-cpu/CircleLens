package com.circlelens.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;

/**
 * 어시스턴트(홈 버튼 길게 누르기)로만 호출되는 투명 액티비티.
 *
 * 화면에 아무것도 그리지 않고 곧바로 사라지며, MainActivity 와는 다른 태스크에 있어
 * (매니페스트의 taskAffinity="" + launchMode="singleInstance") 호출 시 CircleLens 메인/설정
 * 화면이 백그라운드에서 앞으로 끌려 올라오지 않는다.
 */
public class TriggerActivity extends Activity {
    @Override
    public void onCreate(Bundle b) {
        super.onCreate(b);
        // 투명 창 + 전환 애니메이션 없음: 이 액티비티가 뜨고 닫히는 사이에도
        // 아래에 있던 원래 화면이 그대로 보이도록 한다.
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        getWindow().setWindowAnimations(0);

        CaptureService s = CaptureService.instance;
        if (s == null) {
            // 접근성 서비스가 꺼져 있으면 설정 안내 화면을 별도 태스크로 연다.
            // (같은 태스크에 들어가면 이 투명 액티비티의 태스크가 오염되므로 NEW_TASK)
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else {
            // 창이 완전히 사라진 뒤에 캡처하도록 짧게 기다린다.
            s.request(350);
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
