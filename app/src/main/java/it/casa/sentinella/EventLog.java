package it.casa.sentinella;

import android.content.Context;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Registro eventi locale (ultime 120 righe), visibile nell'app. */
final class EventLog {
    private EventLog() {}

    private static final int MAX = 120;

    static synchronized void add(Context c, String msg) {
        Log.i("Sentinella", msg);
        String line = new SimpleDateFormat("dd/MM HH:mm:ss", Locale.ITALY).format(new Date()) + "  " + msg;
        String old = Prefs.s(c, Prefs.ST_LOG, "");
        String[] lines = old.isEmpty() ? new String[0] : old.split("\n");
        StringBuilder sb = new StringBuilder(line);
        for (int i = 0; i < lines.length && i < MAX - 1; i++) sb.append('\n').append(lines[i]);
        Prefs.put(c, Prefs.ST_LOG, sb.toString());
    }

    static String get(Context c) {
        return Prefs.s(c, Prefs.ST_LOG, "");
    }
}
