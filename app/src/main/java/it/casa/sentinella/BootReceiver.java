package it.casa.sentinella;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Riavvia la sentinella all'accensione del telefono e dopo un aggiornamento dell'app. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (!Prefs.b(c, Prefs.ENABLED)) return;
        String a = i.getAction();
        String reason = Intent.ACTION_BOOT_COMPLETED.equals(a) ? "boot" : null;
        try {
            MonitorService.start(c, reason);
        } catch (Exception e) {
            EventLog.add(c, "Avvio automatico non riuscito: " + e.getMessage());
        }
    }
}
