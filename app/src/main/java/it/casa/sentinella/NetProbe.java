package it.casa.sentinella;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Verifica la connessione in fibra passando SOLO dalla rete Wi-Fi di casa,
 * anche se il telefono ha la SIM dati attiva.
 */
final class NetProbe {
    private NetProbe() {}

    enum Result { OK, WIFI_NO_INTERNET, NO_WIFI, WIFI_DISABLED }

    private static final String[] URLS = {
            "https://www.google.com/generate_204",
            "https://cp.cloudflare.com/generate_204",
            "https://connectivitycheck.gstatic.com/generate_204",
    };

    static Network findWifi(ConnectivityManager cm) {
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        }
        return null;
    }

    static Result check(Context ctx, ConnectivityManager cm) {
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null && !wm.isWifiEnabled()) return Result.WIFI_DISABLED;
        Network w = findWifi(cm);
        if (w == null) return Result.NO_WIFI;
        for (String u : URLS) {
            if (reachable(w, u)) return Result.OK;
        }
        return Result.WIFI_NO_INTERNET;
    }

    private static boolean reachable(Network n, String url) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) n.openConnection(new URL(url));
            con.setConnectTimeout(8000);
            con.setReadTimeout(8000);
            con.setInstanceFollowRedirects(false);
            con.setUseCaches(false);
            int code = con.getResponseCode();
            return code >= 200 && code < 300;
        } catch (Exception e) {
            return false;
        } finally {
            if (con != null) con.disconnect();
        }
    }
}
