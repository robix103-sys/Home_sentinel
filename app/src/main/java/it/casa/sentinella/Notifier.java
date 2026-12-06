package it.casa.sentinella;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.telephony.SmsManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Invio dei messaggi ai cellulari di famiglia.
 * Canale principale: bot Telegram (gratuito, notifiche push su tutti i telefoni del gruppo).
 * Instradamento: Wi-Fi di casa se la fibra funziona, altrimenti SIM del telefono sentinella.
 * Riserva: SMS per gli allarmi critici se Telegram non è raggiungibile.
 */
final class Notifier {
    private final Context ctx;
    private final ConnectivityManager cm;

    /** Rete cellulare (SIM) tenuta attiva dal servizio, anche quando il Wi-Fi è connesso. */
    volatile Network cellular;
    /** Esito dell'ultimo controllo: se la fibra funziona si usa il Wi-Fi e si risparmia traffico SIM. */
    volatile boolean wifiInternetOk;

    Notifier(Context c) {
        ctx = c.getApplicationContext();
        cm = ctx.getSystemService(ConnectivityManager.class);
    }

    String token() { return Prefs.s(ctx, Prefs.BOT_TOKEN, "").trim(); }

    List<String> chatIds() {
        List<String> out = new ArrayList<>();
        for (String s : Prefs.s(ctx, Prefs.CHAT_IDS, "").split("[,;\\s]+")) {
            if (!s.trim().isEmpty()) out.add(s.trim());
        }
        return out;
    }

    boolean configured() { return !token().isEmpty() && !chatIds().isEmpty(); }

    String api(String methodAndQuery) { return "https://api.telegram.org/bot" + token() + "/" + methodAndQuery; }

    /**
     * Invia un messaggio a tutti i destinatari.
     * @param smsIfFails testo breve da mandare via SMS se Telegram non è raggiungibile (null = nessun SMS)
     */
    boolean send(String text, String smsIfFails, boolean silent) {
        String full = "🏠 " + Prefs.house(ctx) + "\n" + text;
        boolean ok = configured() && sendAll(full, silent);
        if (!ok) {
            Pending.add(ctx, full, silent);
            EventLog.add(ctx, "Telegram non raggiungibile: messaggio in coda");
            if (smsIfFails != null) sendSms(Prefs.house(ctx) + ": " + smsIfFails);
        }
        return ok;
    }

    private boolean sendAll(String text, boolean silent) {
        boolean any = false;
        for (String id : chatIds()) any |= sendTo(id, text, silent);
        return any;
    }

    boolean sendTo(String chatId, String text, boolean silent) {
        try {
            String body = "chat_id=" + enc(chatId) + "&text=" + enc(text)
                    + "&disable_notification=" + (silent ? "true" : "false");
            String r = http("POST", api("sendMessage"), body, 20000);
            return r != null && r.contains("\"ok\":true");
        } catch (Exception e) {
            return false;
        }
    }

    /** Ritenta i messaggi rimasti in coda (es. mandati quando nessuna rete era disponibile). */
    void flushPending() {
        if (!configured()) return;
        JSONArray q = Pending.load(ctx);
        if (q.length() == 0) return;
        JSONArray keep = new JSONArray();
        boolean failing = false;
        long now = System.currentTimeMillis();
        for (int i = 0; i < q.length(); i++) {
            JSONObject o = q.optJSONObject(i);
            if (o == null) continue;
            long t = o.optLong("t");
            if (now - t > 72 * Util.HOUR) continue; // troppo vecchio
            if (!failing) {
                String msg = "⏱ Messaggio ritardato (generato " + Util.dateTime(t) + ")\n" + o.optString("m");
                if (sendAll(msg, o.optBoolean("s"))) continue;
                failing = true;
            }
            keep.put(o);
        }
        Pending.save(ctx, keep);
    }

    void sendSms(String text) {
        if (!Prefs.b(ctx, Prefs.SMS_FALLBACK)) return;
        String nums = Prefs.s(ctx, Prefs.SMS_NUMBERS, "").trim();
        if (nums.isEmpty()) return;
        if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            EventLog.add(ctx, "SMS non inviato: permesso SMS non concesso");
            return;
        }
        try {
            SmsManager sm = Build.VERSION.SDK_INT >= 31 ? ctx.getSystemService(SmsManager.class) : SmsManager.getDefault();
            for (String n : nums.split("[,;\\s]+")) {
                if (n.trim().isEmpty()) continue;
                sm.sendMultipartTextMessage(n.trim(), null, sm.divideMessage(text), null, null);
                EventLog.add(ctx, "SMS inviato a " + n.trim());
            }
        } catch (Exception e) {
            EventLog.add(ctx, "Errore invio SMS: " + e.getMessage());
        }
    }

    /** GET/POST provando in ordine: Wi-Fi (se la fibra va), SIM, rete predefinita. */
    String http(String method, String url, String formBody, int timeoutMs) {
        List<Network> order = new ArrayList<>();
        Network wifi = NetProbe.findWifi(cm);
        if (wifiInternetOk && wifi != null) order.add(wifi);
        Network cell = cellular;
        if (cell != null) order.add(cell);
        order.add(null);
        for (Network n : order) {
            try {
                return once(n, method, url, formBody, timeoutMs);
            } catch (HttpStatusException e) {
                EventLog.add(ctx, "Risposta HTTP " + e.code + " da " + host(url));
                return null; // il server ha risposto: inutile riprovare su un'altra rete
            } catch (Exception ignored) {
                // prova la rete successiva
            }
        }
        return null;
    }

    private static String once(Network n, String method, String url, String formBody, int timeoutMs) throws IOException {
        URL u = new URL(url);
        HttpURLConnection con = (HttpURLConnection) (n != null ? n.openConnection(u) : u.openConnection());
        try {
            con.setConnectTimeout(timeoutMs);
            con.setReadTimeout(timeoutMs);
            con.setUseCaches(false);
            con.setRequestMethod(method);
            if (formBody != null) {
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
                OutputStream os = con.getOutputStream();
                os.write(formBody.getBytes(StandardCharsets.UTF_8));
                os.close();
            }
            int code = con.getResponseCode();
            if (code < 200 || code >= 300) throw new HttpStatusException(code);
            return readAll(con.getInputStream());
        } finally {
            con.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
        in.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String host(String url) {
        try { return new URL(url).getHost(); } catch (Exception e) { return "?"; }
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    static final class HttpStatusException extends IOException {
        final int code;
        HttpStatusException(int code) { super("HTTP " + code); this.code = code; }
    }

    /** Coda persistente dei messaggi non consegnati. */
    static final class Pending {
        static synchronized void add(Context c, String msg, boolean silent) {
            try {
                JSONArray q = load(c);
                JSONObject o = new JSONObject();
                o.put("t", System.currentTimeMillis());
                o.put("m", msg);
                o.put("s", silent);
                q.put(o);
                while (q.length() > 30) q.remove(0);
                save(c, q);
            } catch (Exception ignored) { }
        }

        static synchronized JSONArray load(Context c) {
            try { return new JSONArray(Prefs.s(c, Prefs.ST_PENDING, "[]")); } catch (Exception e) { return new JSONArray(); }
        }

        static synchronized void save(Context c, JSONArray q) {
            Prefs.put(c, Prefs.ST_PENDING, q.toString());
        }
    }
}
