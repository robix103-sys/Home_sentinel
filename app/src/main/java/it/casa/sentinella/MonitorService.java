package it.casa.sentinella;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Servizio sempre attivo sul telefono sentinella.
 *
 * Logica di distinzione:
 *  - caricatore scollegato (il telefono passa a batteria)        → BLACKOUT
 *  - caricatore OK, Wi-Fi connesso ma internet non raggiungibile → GUASTO LINEA FIBRA
 *  - caricatore OK, Wi-Fi di casa sparito                         → ROUTER SPENTO / BLOCCATO
 * Gli avvisi partono dalla SIM del telefono, quindi arrivano anche senza fibra e senza corrente.
 */
public class MonitorService extends Service {

    static volatile MonitorService instance;

    static final String EXTRA_REASON = "reason";
    private static final String CHANNEL = "sentinella_monitor";
    private static final int NOTIF_ID = 1;
    private static final long NET_GRACE_AFTER_POWER = 8 * Util.MIN; // tempo per il riavvio del router
    private static final long HC_EVERY = 5 * Util.MIN;

    private ScheduledExecutorService exec;
    private PowerManager.WakeLock tickLock, powerLock;
    private ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback cellCb;
    private Notifier notifier;
    private ScheduledFuture<?> pendingConfirm;
    private int netFails = 0;
    private long netGraceUntil = 0;
    private long lastHc = 0;

    private final BroadcastReceiver powerRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            final long ts = System.currentTimeMillis();
            if (Intent.ACTION_POWER_DISCONNECTED.equals(i.getAction())) exec.execute(() -> onUnplugged(ts));
            else if (Intent.ACTION_POWER_CONNECTED.equals(i.getAction())) exec.execute(MonitorService.this::onPlugged);
        }
    };

    // ------------------------------------------------------------------ avvio / arresto

    static void start(Context c, String reason) {
        Intent i = new Intent(c, MonitorService.class);
        if (reason != null) i.putExtra(EXTRA_REASON, reason);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static void stop(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        if (am != null) am.cancel(alarmIntent(c));
        c.stopService(new Intent(c, MonitorService.class));
    }

    static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, AlarmReceiver.class);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        createChannel();
        goForeground("Avvio monitoraggio…");

        PowerManager pm = getSystemService(PowerManager.class);
        tickLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sentinella:tick");
        tickLock.setReferenceCounted(false);
        powerLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sentinella:power");
        powerLock.setReferenceCounted(false);

        cm = getSystemService(ConnectivityManager.class);
        notifier = new Notifier(this);
        notifier.wifiInternetOk = NetProbe.Result.OK.name().equals(Prefs.s(this, Prefs.ST_LAST_NET, ""));
        exec = Executors.newSingleThreadScheduledExecutor();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(powerRx, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(powerRx, f);

        requestCellular();
        EventLog.add(this, "Servizio avviato");
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        goForeground(shortStatus());
        final String reason = intent != null ? intent.getStringExtra(EXTRA_REASON) : null;
        if (reason != null) exec.execute(() -> announce(reason));
        exec.execute(this::tick);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        instance = null;
        try { unregisterReceiver(powerRx); } catch (Exception ignored) { }
        try { if (cellCb != null) cm.unregisterNetworkCallback(cellCb); } catch (Exception ignored) { }
        exec.shutdownNow();
        if (tickLock.isHeld()) tickLock.release();
        if (powerLock.isHeld()) powerLock.release();
        EventLog.add(this, "Servizio fermato");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    void requestTick() { exec.execute(this::tick); }

    /** Mantiene attiva la connessione dati della SIM anche con il Wi-Fi connesso. */
    private void requestCellular() {
        NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        cellCb = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { notifier.cellular = n; }
            @Override public void onLost(Network n) { if (n.equals(notifier.cellular)) notifier.cellular = null; }
        };
        try {
            cm.requestNetwork(req, cellCb);
        } catch (Exception e) {
            EventLog.add(this, "Impossibile riservare la rete SIM: " + e.getMessage());
        }
    }

    private void announce(String reason) {
        long lost = Prefs.l(this, Prefs.ST_POWER_LOST_AT);
        if ("ui".equals(reason)) {
            alert("▶️ Sentinella attivata.\n" + statusText(this), null, true, true);
        } else if ("boot".equals(reason)) {
            String t = "🔄 Il telefono sentinella si è riacceso.";
            if (lost > 0) t += "\nEra in corso un blackout iniziato " + Util.dateTime(lost)
                    + ": probabilmente la batteria si è esaurita durante l'interruzione.";
            alert(t, null, false, true);
        }
    }

    // ------------------------------------------------------------------ corrente

    private void onUnplugged(long ts) {
        if (Prefs.l(this, Prefs.ST_UNPLUG_AT) == 0) Prefs.put(this, Prefs.ST_UNPLUG_AT, ts);
        int deb = Prefs.debounceSec(this);
        powerLock.acquire((deb + 120) * 1000L);
        if (pendingConfirm != null) pendingConfirm.cancel(false);
        pendingConfirm = exec.schedule(this::confirmPowerLoss, deb, TimeUnit.SECONDS);
        EventLog.add(this, "Caricatore senza alimentazione: verifica in corso (" + deb + " s)");
        updateNotif();
    }

    private void confirmPowerLoss() {
        try {
            if (Util.isPlugged(this)) return;
            if (Prefs.l(this, Prefs.ST_POWER_LOST_AT) > 0) return;
            long now = System.currentTimeMillis();
            long since = Prefs.l(this, Prefs.ST_UNPLUG_AT);
            if (since == 0) since = now;
            Prefs.put(this, Prefs.ST_POWER_LOST_AT, since);
            Prefs.put(this, Prefs.ST_LAST_REMINDER, now);
            Prefs.put(this, Prefs.ST_LOW20, false);
            Prefs.put(this, Prefs.ST_LOW7, false);
            int b = Util.battery(this);
            EventLog.add(this, "BLACKOUT confermato");
            alert("⚡🔴 BLACKOUT – manca la corrente dalle " + Util.time(since) + ".\n"
                            + "❄️ Frigo e freezer NON sono alimentati.\n"
                            + "🔋 Telefono sentinella a batteria: " + b + "%.\n"
                            + "Vi avviserò quando la corrente torna.",
                    "BLACKOUT dalle " + Util.time(since) + ", frigo/freezer non alimentati. Batteria sentinella " + b + "%",
                    false, false);
            updateNotif();
            scheduleNext();
        } finally {
            if (powerLock.isHeld()) powerLock.release();
        }
    }

    private void onPlugged() {
        if (pendingConfirm != null) pendingConfirm.cancel(false);
        long now = System.currentTimeMillis();
        long lost = Prefs.l(this, Prefs.ST_POWER_LOST_AT);
        long unplug = Prefs.l(this, Prefs.ST_UNPLUG_AT);
        if (lost > 0) {
            long d = now - lost;
            EventLog.add(this, "Corrente tornata dopo " + Util.dur(d));
            alert("⚡🟢 Corrente TORNATA dopo " + Util.dur(d) + " (blackout iniziato " + Util.dateTime(lost) + ").\n"
                            + Util.foodAdvice(d) + "\n"
                            + "🌐 Il router si sta riavviando: tra qualche minuto controllo anche la fibra.",
                    "corrente tornata dopo " + Util.dur(d), false, false);
            netGraceUntil = now + NET_GRACE_AFTER_POWER;
        } else if (unplug > 0) {
            long d = now - unplug;
            EventLog.add(this, "Breve interruzione di " + Util.dur(d) + " (sotto soglia)");
            if (d >= 3000) {
                alert("⚡ Breve interruzione di corrente di " + Util.dur(d) + " (sotto la soglia di allarme).",
                        null, true, false);
            }
            netGraceUntil = now + NET_GRACE_AFTER_POWER;
        }
        Prefs.put(this, Prefs.ST_POWER_LOST_AT, 0L);
        Prefs.put(this, Prefs.ST_UNPLUG_AT, 0L);
        Prefs.put(this, Prefs.ST_NET_DOWN_AT, 0L);
        Prefs.put(this, Prefs.ST_NET_ALERTED, "");
        netFails = 0;
        if (powerLock.isHeld()) powerLock.release();
        updateNotif();
        scheduleNext();
    }

    private void duringBlackout(long now, int batt) {
        long lost = Prefs.l(this, Prefs.ST_POWER_LOST_AT);
        int rh = Prefs.reminderHours(this);
        long last = Prefs.l(this, Prefs.ST_LAST_REMINDER);
        if (rh > 0 && now - last >= rh * Util.HOUR) {
            Prefs.put(this, Prefs.ST_LAST_REMINDER, now);
            long d = now - lost;
            String extra = "";
            if (d >= 48 * Util.HOUR) extra = "\n❗ Oltre 48 h: probabile scongelamento anche del freezer pieno.";
            else if (d >= 24 * Util.HOUR) extra = "\n⚠️ Oltre 24 h: freezer non pieno a rischio.";
            else if (d >= 4 * Util.HOUR) extra = "\n⚠️ Oltre 4 h: alimenti deperibili del frigo a rischio.";
            alert("⏳ Blackout ancora in corso da " + Util.dur(d) + ". Batteria sentinella: " + batt + "%." + extra,
                    null, false, false);
        }
        if (batt > 0 && batt <= 20 && !Prefs.b(this, Prefs.ST_LOW20)) {
            Prefs.put(this, Prefs.ST_LOW20, true);
            alert("🔋 Batteria della sentinella al " + batt + "%: il monitoraggio durerà ancora poche ore.", null, false, false);
        }
        if (batt > 0 && batt <= 7 && !Prefs.b(this, Prefs.ST_LOW7)) {
            Prefs.put(this, Prefs.ST_LOW7, true);
            alert("🔋❗ Batteria al " + batt + "%: la sentinella sta per spegnersi. Il blackout (dalle "
                            + Util.time(lost) + ") è ancora in corso. Se il telefono si riaccende col ritorno della corrente riceverete un messaggio.",
                    "batteria sentinella esaurita, blackout ancora in corso", false, false);
        }
    }

    // ------------------------------------------------------------------ rete

    private void checkNetwork(long now) {
        NetProbe.Result r = NetProbe.check(this, cm);
        notifier.wifiInternetOk = r == NetProbe.Result.OK;
        Prefs.put(this, Prefs.ST_LAST_NET, r.name());
        long downAt = Prefs.l(this, Prefs.ST_NET_DOWN_AT);
        String alerted = Prefs.s(this, Prefs.ST_NET_ALERTED, "");

        if (r == NetProbe.Result.OK) {
            if (downAt > 0 && !alerted.isEmpty()) {
                alert("🌐🟢 Internet di casa TORNATA dopo " + Util.dur(now - downAt) + ".", null, false, false);
            } else if (downAt > 0) {
                EventLog.add(this, "Rete tornata dopo " + Util.dur(now - downAt) + " (sotto soglia)");
            }
            netFails = 0;
            Prefs.put(this, Prefs.ST_NET_DOWN_AT, 0L);
            Prefs.put(this, Prefs.ST_NET_ALERTED, "");
            return;
        }

        netFails++;
        if (downAt == 0) {
            downAt = now;
            Prefs.put(this, Prefs.ST_NET_DOWN_AT, now);
            EventLog.add(this, "Problema di rete rilevato: " + r.name());
        }
        if (now < netGraceUntil) return; // il router si sta ancora riavviando dopo un'interruzione di corrente
        if (netFails >= Prefs.netFails(this) && !r.name().equals(alerted)) {
            Prefs.put(this, Prefs.ST_NET_ALERTED, r.name());
            alert(netAlertText(r, now - downAt), null, false, false);
        }
    }

    private static String netAlertText(NetProbe.Result r, long d) {
        switch (r) {
            case WIFI_NO_INTERNET:
                return "🌐🔴 INTERNET ASSENTE (fibra) da circa " + Util.dur(d) + ".\n"
                        + "✅ La corrente c'è: il telefono è in carica e il router è acceso.\n"
                        + "➡️ Probabile guasto della linea: frigo e freezer sono alimentati. "
                        + "Telecamere e cronotermostato non sono raggiungibili finché la linea non torna.";
            case NO_WIFI:
                return "📶🟠 Wi-Fi di casa NON visibile da circa " + Util.dur(d) + ".\n"
                        + "✅ La corrente c'è (il telefono è in carica).\n"
                        + "➡️ Il router sembra spento o bloccato: presa/ciabatta del router senza corrente, "
                        + "interruttore di un singolo circuito scattato, oppure guasto del router.";
            case WIFI_DISABLED:
            default:
                return "📶 Il Wi-Fi del telefono sentinella è disattivato: non posso controllare la fibra. "
                        + "La sorveglianza della corrente continua a funzionare.";
        }
    }

    // ------------------------------------------------------------------ ciclo periodico

    private void tick() {
        tickLock.acquire(120_000L);
        try {
            long now = System.currentTimeMillis();
            boolean plugged = Util.isPlugged(this);
            int batt = Util.battery(this);
            long unplugAt = Prefs.l(this, Prefs.ST_UNPLUG_AT);
            long lost = Prefs.l(this, Prefs.ST_POWER_LOST_AT);

            // Eventi persi (es. riavvio del telefono o servizio ricreato)
            if (!plugged && unplugAt == 0 && lost == 0) {
                onUnplugged(now);
            } else if (!plugged && lost == 0 && now - unplugAt >= Prefs.debounceSec(this) * 1000L
                    && (pendingConfirm == null || pendingConfirm.isDone())) {
                confirmPowerLoss();
            } else if (plugged && (unplugAt > 0 || lost > 0)) {
                onPlugged();
            }

            lost = Prefs.l(this, Prefs.ST_POWER_LOST_AT);
            if (lost > 0) {
                notifier.wifiInternetOk = false;
                duringBlackout(now, batt);
            } else if (plugged) {
                checkNetwork(now);
            }

            heartbeat(now);
            pollCommands();
            notifier.flushPending();
            Prefs.put(this, Prefs.ST_LAST_TICK, now);
            updateNotif();
        } catch (Throwable t) {
            EventLog.add(this, "Errore nel controllo: " + t);
        } finally {
            scheduleNext();
            if (tickLock.isHeld()) tickLock.release();
        }
    }

    private void scheduleNext() {
        int sec = Util.isPlugged(this) ? Prefs.checkSec(this) : Prefs.outageSec(this);
        AlarmManager am = getSystemService(AlarmManager.class);
        if (am == null) return;
        long at = SystemClock.elapsedRealtime() + sec * 1000L;
        PendingIntent pi = alarmIntent(this);
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        }
    }

    /** Ping verso healthchecks.io (o simili): se il telefono muore, è il servizio esterno ad avvisarvi. */
    private void heartbeat(long now) {
        String url = Prefs.s(this, Prefs.HC_URL, "").trim();
        if (url.isEmpty() || now - lastHc < HC_EVERY - 30_000) return;
        if (notifier.http("GET", url, null, 15000) != null) lastHc = now;
    }

    /** Comandi dal gruppo Telegram: /stato, /pausa, /riprendi, /aiuto */
    private void pollCommands() {
        if (!notifier.configured()) return;
        long offset = Prefs.l(this, Prefs.ST_TG_OFFSET);
        String resp = notifier.http("GET", notifier.api("getUpdates?timeout=0&offset=" + offset
                + "&allowed_updates=" + Notifier.enc("[\"message\"]")), null, 15000);
        if (resp == null) return;
        try {
            JSONObject o = new JSONObject(resp);
            JSONArray res = o.optJSONArray("result");
            if (res == null) return;
            List<String> ids = notifier.chatIds();
            for (int i = 0; i < res.length(); i++) {
                JSONObject u = res.getJSONObject(i);
                offset = Math.max(offset, u.getLong("update_id") + 1);
                JSONObject m = u.optJSONObject("message");
                if (m == null) continue;
                String chat = String.valueOf(m.getJSONObject("chat").getLong("id"));
                if (!ids.contains(chat)) continue;
                String text = m.optString("text", "").trim();
                if (!text.startsWith("/")) continue;
                String cmd = text.split("[\\s@]")[0].toLowerCase();
                String head = "🏠 " + Prefs.house(this) + "\n";
                switch (cmd) {
                    case "/stato":
                        notifier.sendTo(chat, head + statusText(this), false);
                        break;
                    case "/pausa":
                        Prefs.put(this, Prefs.PAUSED, true);
                        EventLog.add(this, "Allarmi in pausa (da Telegram)");
                        notifier.sendTo(chat, head + "⏸ Allarmi in pausa (es. siete in casa). Scrivete /riprendi per riattivarli.", false);
                        break;
                    case "/riprendi":
                        Prefs.put(this, Prefs.PAUSED, false);
                        EventLog.add(this, "Allarmi riattivati (da Telegram)");
                        notifier.sendTo(chat, head + "▶️ Allarmi riattivati.\n" + statusText(this), false);
                        break;
                    case "/aiuto":
                    case "/start":
                    case "/help":
                        notifier.sendTo(chat, head + "Comandi:\n/stato – situazione attuale\n/pausa – sospende gli allarmi\n/riprendi – riattiva gli allarmi\n\n"
                                + "Nessuna risposta a /stato entro 10 minuti = telefono sentinella spento o senza segnale.", false);
                        break;
                    default:
                        break;
                }
            }
            Prefs.put(this, Prefs.ST_TG_OFFSET, offset);
        } catch (Exception e) {
            EventLog.add(this, "Errore lettura comandi: " + e.getMessage());
        }
    }

    /** Invia un avviso rispettando la pausa. */
    private void alert(String text, String sms, boolean silent, boolean evenIfPaused) {
        if (Prefs.b(this, Prefs.PAUSED) && !evenIfPaused) {
            EventLog.add(this, "(pausa) " + text.split("\n")[0]);
            return;
        }
        boolean ok = notifier.send(text, sms, silent);
        EventLog.add(this, (ok ? "Inviato: " : "In coda: ") + text.split("\n")[0]);
    }

    // ------------------------------------------------------------------ stato

    static String statusText(Context c) {
        long now = System.currentTimeMillis();
        long lost = Prefs.l(c, Prefs.ST_POWER_LOST_AT);
        long unplug = Prefs.l(c, Prefs.ST_UNPLUG_AT);
        boolean plugged = Util.isPlugged(c);
        StringBuilder sb = new StringBuilder("📋 Stato");
        sb.append("\n⚡ Corrente: ");
        if (lost > 0) sb.append("ASSENTE dalle ").append(Util.time(lost)).append(" (").append(Util.dur(now - lost)).append(")");
        else if (!plugged) sb.append("caricatore senza alimentazione da ").append(Util.dur(now - (unplug > 0 ? unplug : now))).append(", verifica in corso");
        else sb.append("presente");
        sb.append("\n🌐 Internet fibra: ");
        if (lost > 0 || !plugged) sb.append("non verificabile (router senza corrente)");
        else {
            String n = Prefs.s(c, Prefs.ST_LAST_NET, "");
            long downAt = Prefs.l(c, Prefs.ST_NET_DOWN_AT);
            String since = downAt > 0 ? " da " + Util.dur(now - downAt) : "";
            if (NetProbe.Result.OK.name().equals(n)) sb.append("OK");
            else if (NetProbe.Result.WIFI_NO_INTERNET.name().equals(n)) sb.append("ASSENTE (router acceso, linea giù)").append(since);
            else if (NetProbe.Result.NO_WIFI.name().equals(n)) sb.append("Wi-Fi di casa non visibile").append(since);
            else if (NetProbe.Result.WIFI_DISABLED.name().equals(n)) sb.append("Wi-Fi del telefono disattivato");
            else sb.append("in verifica");
        }
        sb.append("\n🔋 Batteria sentinella: ").append(Util.battery(c)).append("%");
        if (Prefs.b(c, Prefs.PAUSED)) sb.append("\n⏸ Allarmi IN PAUSA");
        long lt = Prefs.l(c, Prefs.ST_LAST_TICK);
        if (lt > 0) sb.append("\n🕒 Ultimo controllo: ").append(Util.time(lt));
        return sb.toString();
    }

    private String shortStatus() {
        long lost = Prefs.l(this, Prefs.ST_POWER_LOST_AT);
        int b = Util.battery(this);
        if (lost > 0) return "BLACKOUT da " + Util.dur(System.currentTimeMillis() - lost) + " · batteria " + b + "%";
        if (!Util.isPlugged(this)) return "Caricatore senza corrente: verifica… · " + b + "%";
        String n = Prefs.s(this, Prefs.ST_LAST_NET, "");
        String net = NetProbe.Result.OK.name().equals(n) ? "Internet OK"
                : NetProbe.Result.WIFI_NO_INTERNET.name().equals(n) ? "Fibra GIÙ"
                : NetProbe.Result.NO_WIFI.name().equals(n) ? "Wi-Fi assente" : "Internet ?";
        return "Corrente OK · " + net + " · " + b + "%" + (Prefs.b(this, Prefs.PAUSED) ? " · PAUSA" : "");
    }

    // ------------------------------------------------------------------ notifica fissa

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Monitoraggio", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Stato della sentinella (notifica fissa)");
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotif(String text) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return b.setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle("Sentinella " + Prefs.house(this))
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(open)
                .build();
    }

    private void goForeground(String text) {
        Notification n = buildNotif(text);
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIF_ID, n);
    }

    private void updateNotif() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_ID, buildNotif(shortStatus()));
    }
}
