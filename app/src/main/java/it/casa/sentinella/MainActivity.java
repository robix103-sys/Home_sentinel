package it.casa.sentinella;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Schermata di configurazione e stato (interfaccia costruita da codice, senza dipendenze esterne). */
public class MainActivity extends Activity {

    private LinearLayout root;
    private EditText house, token, chats, checkSec, outageSec, debounce, netFails, reminder, hcUrl, smsNums;
    private CheckBox smsFallback;
    private TextView status, log, sysInfo;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override public void run() { refresh(); handler.postDelayed(this, 2000); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        root.setPadding(p, p, p, p * 2);
        sv.addView(root);
        setContentView(sv);

        title("Stato");
        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(dp(12), dp(12), dp(12), dp(12));
        status.setBackgroundColor(Color.parseColor("#EEF3F8"));
        root.addView(status);

        LinearLayout row = hrow();
        button(row, "Salva e avvia", v -> startMonitor());
        button(row, "Ferma", v -> stopMonitor());
        button(row, "Invia test", v -> sendTest());

        title("Telegram");
        house = field("Nome della casa (compare nei messaggi)", "Casa in collina", Prefs.s(this, Prefs.HOUSE, ""), InputType.TYPE_CLASS_TEXT);
        token = field("Token del bot (da @BotFather)", "123456789:AA…", Prefs.s(this, Prefs.BOT_TOKEN, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        chats = field("Chat ID del gruppo (più ID separati da virgola)", "-1001234567890", Prefs.s(this, Prefs.CHAT_IDS, ""), InputType.TYPE_CLASS_TEXT);
        LinearLayout row2 = hrow();
        button(row2, "Trova Chat ID", v -> findChatIds());

        title("Tempi");
        checkSec = num("Controllo con corrente presente (secondi)", Prefs.checkSec(this));
        outageSec = num("Controllo durante blackout, a batteria (secondi)", Prefs.outageSec(this));
        debounce = num("Conferma blackout dopo (secondi senza corrente)", Prefs.debounceSec(this));
        netFails = num("Allarme fibra dopo N controlli falliti consecutivi", Prefs.netFails(this));
        reminder = num("Promemoria durante blackout ogni (ore, 0 = mai)", Prefs.reminderHours(this));

        title("SMS di riserva (facoltativo)");
        smsFallback = new CheckBox(this);
        smsFallback.setText("Se Telegram non è raggiungibile, invia gli allarmi critici via SMS");
        smsFallback.setChecked(Prefs.b(this, Prefs.SMS_FALLBACK));
        root.addView(smsFallback);
        smsNums = field("Numeri (con prefisso, separati da virgola)", "+393331234567, +393471234567", Prefs.s(this, Prefs.SMS_NUMBERS, ""), InputType.TYPE_CLASS_PHONE);

        title("Controllo esterno (facoltativo)");
        hcUrl = field("URL ping healthchecks.io: avvisa se la sentinella si spegne", "https://hc-ping.com/…", Prefs.s(this, Prefs.HC_URL, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        title("Sistema");
        sysInfo = new TextView(this);
        root.addView(sysInfo);
        LinearLayout row3 = hrow();
        button(row3, "Escludi da risparmio batteria", v -> askBatteryExemption());
        button(row3, "Permessi", v -> askPermissions());

        title("Registro eventi");
        log = new TextView(this);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(11);
        root.addView(log);
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(refresher);
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }

    // ------------------------------------------------------------------ azioni

    private void save() {
        Prefs.put(this, Prefs.HOUSE, house.getText().toString().trim());
        Prefs.put(this, Prefs.BOT_TOKEN, token.getText().toString().trim());
        Prefs.put(this, Prefs.CHAT_IDS, chats.getText().toString().trim());
        Prefs.put(this, Prefs.CHECK_SEC, parse(checkSec, Prefs.DEF_CHECK_SEC));
        Prefs.put(this, Prefs.OUTAGE_SEC, parse(outageSec, Prefs.DEF_OUTAGE_SEC));
        Prefs.put(this, Prefs.POWER_DEBOUNCE_SEC, parse(debounce, Prefs.DEF_POWER_DEBOUNCE_SEC));
        Prefs.put(this, Prefs.NET_FAIL_COUNT, parse(netFails, Prefs.DEF_NET_FAIL_COUNT));
        Prefs.put(this, Prefs.REMINDER_HOURS, parse(reminder, Prefs.DEF_REMINDER_HOURS));
        Prefs.put(this, Prefs.SMS_FALLBACK, smsFallback.isChecked());
        Prefs.put(this, Prefs.SMS_NUMBERS, smsNums.getText().toString().trim());
        Prefs.put(this, Prefs.HC_URL, hcUrl.getText().toString().trim());
    }

    private void startMonitor() {
        save();
        if (!new Notifier(this).configured()) {
            toast("Inserisci token del bot e Chat ID");
            return;
        }
        askPermissions();
        Prefs.put(this, Prefs.ENABLED, true);
        Prefs.put(this, Prefs.PAUSED, false);
        MonitorService.start(this, "ui");
        toast("Sentinella avviata");
    }

    private void stopMonitor() {
        Prefs.put(this, Prefs.ENABLED, false);
        final Notifier n = new Notifier(this);
        new Thread(() -> n.send("⏹ Sentinella fermata manualmente dal telefono.", null, true)).start();
        MonitorService.stop(this);
        toast("Sentinella fermata");
    }

    private void sendTest() {
        save();
        final Notifier n = new Notifier(this);
        if (!n.configured()) { toast("Inserisci token del bot e Chat ID"); return; }
        toast("Invio in corso…");
        new Thread(() -> {
            boolean ok = n.send("✅ Messaggio di prova.\n" + MonitorService.statusText(this), null, false);
            runOnUiThread(() -> toast(ok ? "Messaggio inviato" : "Invio NON riuscito: controlla token, Chat ID e connessione"));
        }).start();
    }

    /** Legge gli ultimi messaggi ricevuti dal bot e propone le chat trovate. */
    private void findChatIds() {
        save();
        final Notifier n = new Notifier(this);
        if (n.token().isEmpty()) { toast("Inserisci prima il token del bot"); return; }
        toast("Ricerca chat…");
        new Thread(() -> {
            String r = n.http("GET", n.api("getUpdates?timeout=0"), null, 15000);
            final Map<String, String> found = new LinkedHashMap<>();
            try {
                JSONArray res = new JSONObject(r).getJSONArray("result");
                for (int i = 0; i < res.length(); i++) {
                    JSONObject u = res.getJSONObject(i);
                    JSONObject m = u.optJSONObject("message");
                    if (m == null) m = u.optJSONObject("my_chat_member");
                    if (m == null) continue;
                    JSONObject c = m.getJSONObject("chat");
                    String id = String.valueOf(c.getLong("id"));
                    String name = c.optString("title", c.optString("first_name", "chat"));
                    found.put(id, name + "  (" + id + ")");
                }
            } catch (Exception ignored) { }
            runOnUiThread(() -> {
                if (found.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle("Nessuna chat trovata")
                            .setMessage("Aggiungi il bot al gruppo di famiglia, scrivi un messaggio qualsiasi nel gruppo (es. /aiuto) e riprova.")
                            .setPositiveButton("OK", null).show();
                    return;
                }
                final List<String> ids = new ArrayList<>(found.keySet());
                final String[] labels = found.values().toArray(new String[0]);
                new AlertDialog.Builder(this).setTitle("Scegli la chat")
                        .setItems(labels, (d, which) -> chats.setText(ids.get(which)))
                        .show();
            });
        }).start();
    }

    private void askBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            toast("Già escluso dall'ottimizzazione batteria");
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void askPermissions() {
        List<String> req = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            req.add(Manifest.permission.POST_NOTIFICATIONS);
        if (smsFallback.isChecked() && checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED)
            req.add(Manifest.permission.SEND_SMS);
        if (!req.isEmpty()) requestPermissions(req.toArray(new String[0]), 7);
    }

    private void refresh() {
        boolean on = Prefs.b(this, Prefs.ENABLED) && MonitorService.instance != null;
        status.setText((on ? "🟢 Sentinella ATTIVA\n" : "⚪ Sentinella FERMA\n") + MonitorService.statusText(this));
        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        sysInfo.setText((exempt ? "✅" : "❌") + " Esclusa dall'ottimizzazione batteria\n"
                + (Util.isPlugged(this) ? "✅" : "⚠️") + " Telefono in carica");
        log.setText(EventLog.get(this));
    }

    // ------------------------------------------------------------------ helper UI

    private void title(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(18);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(20), 0, dp(6));
        root.addView(tv);
    }

    private EditText field(String label, String hint, String value, int type) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setPadding(0, dp(8), 0, 0);
        root.addView(l);
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        root.addView(e);
        return e;
    }

    private EditText num(String label, int value) {
        return field(label, "", String.valueOf(value), InputType.TYPE_CLASS_NUMBER);
    }

    private LinearLayout hrow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(8), 0, 0);
        root.addView(r);
        return r;
    }

    private void button(LinearLayout row, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
    }

    private int parse(EditText e, int def) {
        try { return Integer.parseInt(e.getText().toString().trim()); } catch (Exception x) { return def; }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
