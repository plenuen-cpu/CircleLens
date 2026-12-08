package com.circlelens.app;
import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;

public class TriggerActivity extends Activity {
    @Override
    public void onCreate(Bundle b) {
        super.onCreate(b);
        CaptureService s = CaptureService.instance;
        if (s == null) {
            startActivity(new Intent(this, MainActivity.class));
        } else {
            s.request(400);
        }
        finish();
    }
}
