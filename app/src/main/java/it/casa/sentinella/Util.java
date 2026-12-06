package it.casa.sentinella;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class Util {
    private Util() {}

    static final long MIN = 60_000L;
    static final long HOUR = 60 * MIN;

    static String time(long ts) {
        return new SimpleDateFormat("HH:mm", Locale.ITALY).format(new Date(ts));
    }

    static String dateTime(long ts) {
        return new SimpleDateFormat("EEE dd/MM 'alle' HH:mm", Locale.ITALY).format(new Date(ts));
    }

    static String dur(long ms) {
        if (ms < MIN) return Math.max(0, ms / 1000) + " s";
        long m = ms / MIN;
        long d = m / 1440, h = (m % 1440) / 60, mm = m % 60;
        StringBuilder sb = new StringBuilder();
        if (d > 0) sb.append(d).append(" g ");
        if (h > 0) sb.append(h).append(" h ");
        if (d == 0) sb.append(mm).append(" min");
        return sb.toString().trim();
    }

    /** true se il telefono riceve alimentazione dal caricatore (= c'è corrente sulla presa). */
    static boolean isPlugged(Context c) {
        Intent b = c.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return b != null && b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    static int battery(Context c) {
        BatteryManager bm = c.getSystemService(BatteryManager.class);
        int v = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
        if (v <= 0 || v > 100) {
            Intent b = c.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) {
                int lvl = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (lvl >= 0 && sc > 0) v = lvl * 100 / sc;
            }
        }
        return v;
    }

    /** Indicazioni orientative sulla conservazione dei cibi in base alla durata del blackout. */
    static String foodAdvice(long d) {
        if (d < 30 * MIN) return "Interruzione breve: nessun problema atteso per frigo e freezer.";
        StringBuilder s = new StringBuilder(
                "🧊 Indicazioni orientative (porte rimaste chiuse): frigorifero ~4 h, freezer pieno ~48 h, mezzo pieno ~24 h.");
        if (d >= 4 * HOUR) s.append("\n⚠️ Superate le 4 h: verificare gli alimenti deperibili del frigo (carne, pesce, latticini, cibi cotti).");
        if (d >= 24 * HOUR) s.append("\n⚠️ Superate le 24 h: controllare anche il freezer, soprattutto se non era pieno.");
        if (d >= 48 * HOUR) s.append("\n❗ Superate le 48 h: probabile scongelamento anche del freezer pieno.");
        return s.toString();
    }
}
