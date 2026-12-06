package it.casa.sentinella;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Sveglia periodica (funziona anche in modalità risparmio/Doze). */
public class AlarmReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        MonitorService s = MonitorService.instance;
        if (s != null) {
            s.requestTick();
        } else if (Prefs.b(c, Prefs.ENABLED)) {
            try {
                MonitorService.start(c, null);
            } catch (Exception e) {
                EventLog.add(c, "Riavvio servizio non riuscito: " + e.getMessage());
            }
        }
    }
}
