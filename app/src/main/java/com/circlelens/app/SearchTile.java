package com.circlelens.app;
import android.app.PendingIntent;import android.content.Intent;import android.os.Build;import android.service.quicksettings.TileService;
public class SearchTile extends TileService {
 @Override public void onClick(){super.onClick();Intent i=new Intent(this,TriggerActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);if(Build.VERSION.SDK_INT>=34)startActivityAndCollapse(PendingIntent.getActivity(this,1,i,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));else startActivityAndCollapse(i);}
}
