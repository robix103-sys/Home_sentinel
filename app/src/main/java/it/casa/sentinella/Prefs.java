package it.casa.sentinella;

import android.content.Context;
import android.content.SharedPreferences;

/** Configurazione e stato persistente (sopravvive a riavvii del telefono). */
final class Prefs {
    private Prefs() {}

    // --- configurazione (impostata dall'utente) ---
    static final String ENABLED = "enabled";
    static final String HOUSE = "house_name";
    static final String BOT_TOKEN = "bot_token";
    static final String CHAT_IDS = "chat_ids";
    static final String CHECK_SEC = "check_sec";            // intervallo controlli con corrente presente
    static final String OUTAGE_SEC = "outage_sec";          // intervallo controlli durante blackout (a batteria)
    static final String POWER_DEBOUNCE_SEC = "power_debounce_sec";
    static final String NET_FAIL_COUNT = "net_fail_count";
    static final String REMINDER_HOURS = "reminder_hours";
    static final String HC_URL = "hc_url";
    static final String SMS_FALLBACK = "sms_fallback";
    static final String SMS_NUMBERS = "sms_numbers";
    static final String PAUSED = "paused";

    // --- stato interno ---
    static final String ST_UNPLUG_AT = "st_unplug_at";      // alimentatore scollegato (non ancora confermato)
    static final String ST_POWER_LOST_AT = "st_power_lost_at"; // blackout confermato
    static final String ST_LAST_REMINDER = "st_last_reminder";
    static final String ST_LOW20 = "st_low20";
    static final String ST_LOW7 = "st_low7";
    static final String ST_NET_DOWN_AT = "st_net_down_at";
    static final String ST_NET_ALERTED = "st_net_alerted";
    static final String ST_LAST_NET = "st_last_net";
    static final String ST_LAST_TICK = "st_last_tick";
    static final String ST_TG_OFFSET = "st_tg_offset";
    static final String ST_PENDING = "st_pending";
    static final String ST_LOG = "st_log";

    static final int DEF_CHECK_SEC = 60;
    static final int DEF_OUTAGE_SEC = 300;
    static final int DEF_POWER_DEBOUNCE_SEC = 60;
    static final int DEF_NET_FAIL_COUNT = 3;
    static final int DEF_REMINDER_HOURS = 3;

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("sentinella", Context.MODE_PRIVATE);
    }

    static String s(Context c, String k, String def) { return sp(c).getString(k, def); }
    static int i(Context c, String k, int def) { return sp(c).getInt(k, def); }
    static long l(Context c, String k) { return sp(c).getLong(k, 0L); }
    static boolean b(Context c, String k) { return sp(c).getBoolean(k, false); }

    static void put(Context c, String k, String v) { sp(c).edit().putString(k, v).apply(); }
    static void put(Context c, String k, int v) { sp(c).edit().putInt(k, v).apply(); }
    static void put(Context c, String k, long v) { sp(c).edit().putLong(k, v).apply(); }
    static void put(Context c, String k, boolean v) { sp(c).edit().putBoolean(k, v).apply(); }

    static String house(Context c) {
        String h = s(c, HOUSE, "").trim();
        return h.isEmpty() ? "Casa in collina" : h;
    }

    static int checkSec(Context c) { return Math.max(30, i(c, CHECK_SEC, DEF_CHECK_SEC)); }
    static int outageSec(Context c) { return Math.max(60, i(c, OUTAGE_SEC, DEF_OUTAGE_SEC)); }
    static int debounceSec(Context c) { return Math.max(5, i(c, POWER_DEBOUNCE_SEC, DEF_POWER_DEBOUNCE_SEC)); }
    static int netFails(Context c) { return Math.max(1, i(c, NET_FAIL_COUNT, DEF_NET_FAIL_COUNT)); }
    static int reminderHours(Context c) { return Math.max(0, i(c, REMINDER_HOURS, DEF_REMINDER_HOURS)); }
}
