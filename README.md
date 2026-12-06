# Sentinella Casa

App Android per un vecchio telefono lasciato sempre in carica nella casa in collina.
Capisce se una caduta di rete è dovuta a un **blackout** o a un **guasto della fibra** e avvisa i cellulari di famiglia su **Telegram** (con SMS di riserva facoltativi). Gli avvisi partono dalla **SIM del telefono**, quindi arrivano anche quando in casa mancano corrente e fibra.

## Come distingue i casi

| Cosa vede il telefono | Diagnosi | Messaggio |
|---|---|---|
| Il caricatore smette di alimentarlo (passa a batteria) per più di 60 s | **Blackout**: frigo e freezer senza corrente | ⚡🔴 BLACKOUT |
| In carica, Wi-Fi connesso ma internet non raggiungibile (3 controlli di fila) | **Guasto linea fibra**: la corrente c'è | 🌐🔴 INTERNET ASSENTE |
| In carica, la rete Wi-Fi di casa sparisce | **Router spento o bloccato** (presa del router, circuito, guasto) | 📶🟠 Wi-Fi non visibile |
| Il caricatore torna ad alimentarlo | Corrente tornata, con durata e indicazioni su frigo e freezer | ⚡🟢 Corrente TORNATA |
| La fibra torna | Internet tornata, con durata | 🌐🟢 |

Altro:
- Durante un blackout invia un **promemoria ogni 3 ore** con la batteria rimasta e gli avvisi sulle soglie 4 h / 24 h / 48 h.
- Avvisa con la **batteria al 20% e al 7%**. Quando il telefono si riaccende avvisa che si era spento.
- Le interruzioni brevi (sotto i 60 s) arrivano come **messaggio silenzioso**.
- Dopo un ritorno della corrente concede 8 minuti al router per riavviarsi prima di segnalare la fibra.
- I messaggi non consegnati vanno in coda e vengono rimandati appena la rete torna.
- **Comandi nel gruppo Telegram**: `/stato`, `/pausa` (quando siete in casa e staccate il telefono), `/riprendi`, `/aiuto`.

## 1. Cosa serve

- Un telefono **Android 7.0 o successivo** (va bene un vecchio telefono; un iPhone non può fare monitoraggio continuo in background).
- Una **SIM con traffico dati**. Il consumo è basso perché finché la fibra funziona l'app usa il Wi-Fi.
- Telegram su tutti i cellulari di famiglia.

**Dove collegarlo:** metti il caricatore **nella stessa presa o ciabatta del freezer**, oppure almeno sullo stesso circuito. Il telefono rileva la corrente della presa a cui è collegato. Se un salvavita di zona stacca solo il circuito del frigo, la sentinella se ne accorge solo se è collegata lì. Il caricatore **non** va collegato a un gruppo di continuità (UPS).

## 2. Creare il bot Telegram (5 minuti)

1. In Telegram apri **@BotFather**, scrivi `/newbot`, scegli nome e username. Ti dà un **token** tipo `123456789:AAH…`.
2. Crea un **gruppo** (es. "Casa collina") con i familiari e **aggiungi il bot** al gruppo.
3. Scrivi nel gruppo un messaggio qualsiasi, ad esempio `/aiuto`.
4. Nell'app premi **Trova Chat ID** e scegli il gruppo (l'ID dei gruppi inizia con `-`).

## 3. Ottenere l'APK

**Opzione A – GitHub (nessun programma da installare):**
1. Crea un repository su GitHub (può essere privato) e carica il contenuto di questa cartella.
2. Il workflow `Compila APK` parte da solo. Vai su **Actions → ultima esecuzione → Artifacts** e scarica `SentinellaCasa-apk`.
3. Copia `app-debug.apk` sul telefono sentinella e installalo (consenti "installa app sconosciute").

**Opzione B – Android Studio:** apri la cartella e scegli *Build → Build APK(s)*.

> Nota: l'APK di debug è firmato con una chiave diversa per ogni macchina di compilazione. Se in futuro aggiorni l'app compilandola altrove, prima disinstalla la versione precedente.

## 4. Configurazione del telefono sentinella (importante)

1. Apri l'app, inserisci nome casa, token e Chat ID, poi premi **Invia test**: deve arrivare il messaggio nel gruppo.
2. Premi **Salva e avvia** e accetta i permessi (notifiche ed eventualmente SMS).
3. Premi **Escludi da risparmio batteria** e conferma.
4. Nelle impostazioni del telefono:
   - **Blocco schermo: Nessuno.** Con un PIN impostato, dopo un riavvio l'app non può partire finché qualcuno non sblocca il telefono.
   - **Dati mobili attivi.** Disattiva l'opzione "passa automaticamente ai dati mobili / Wi-Fi intelligente / Wi-Fi adattivo" se fa scollegare il Wi-Fi: il telefono deve restare connesso al Wi-Fi anche quando la fibra non funziona.
   - **Xiaomi, Huawei, Oppo, Samsung:** abilita *Avvio automatico* e imposta la batteria dell'app su *Nessuna restrizione*. Su Samsung aggiungi l'app alle *App mai in sospensione*.
   - Disattiva gli aggiornamenti automatici di sistema, così il telefono non si riavvia da solo.
5. Verifica che il telefono **si riaccenda da solo** quando lo colleghi spento al caricatore. Molti modelli lo fanno, altri mostrano solo l'icona di ricarica.

## 5. Prove da fare prima di lasciarlo

| Prova | Risultato atteso |
|---|---|
| Stacca il caricatore dalla presa per 2 minuti | ⚡🔴 BLACKOUT, poi ⚡🟢 al ricollegamento |
| Stacca il cavo fibra dal router (router acceso) | Dopo circa 3–4 min: 🌐🔴 INTERNET ASSENTE |
| Spegni il router | 📶🟠 Wi-Fi non visibile |
| Scrivi `/stato` nel gruppo | Risposta entro circa 1 minuto |

## 6. Consigliato: controllo che la sentinella sia viva

Se il telefono si rompe o la SIM perde copertura, non può avvisarvi da solo. Per coprire questo caso:
1. Crea un account gratuito su **healthchecks.io**, aggiungi un check con *Period* 5 minuti e *Grace* 15 minuti, e collega l'integrazione Telegram nel gruppo.
2. Copia l'URL di ping (`https://hc-ping.com/…`) nel campo **Controllo esterno** dell'app.

Se per 20 minuti non riceve ping, healthchecks.io vi avvisa.

Senza healthchecks.io potete comunque scrivere `/stato`: se non arriva risposta entro 10 minuti, la sentinella è spenta o senza segnale.

## Limiti

- Durante un blackout il telefono controlla ogni 5 minuti per risparmiare batteria. Con il risparmio energetico di Android, `/stato` può rispondere con qualche minuto di ritardo.
- L'autonomia in blackout dipende dalla batteria del telefono: con un telefono in buono stato, in genere più di un giorno.
- Le indicazioni su frigo e freezer sono orientative e valgono con le porte rimaste chiuse. Per una misura reale si può aggiungere in futuro un termometro Wi-Fi o Bluetooth nel freezer.

## Struttura del codice

`app/src/main/java/it/casa/sentinella/`
- `MonitorService` – servizio sempre attivo: corrente, rete, promemoria, comandi Telegram
- `NetProbe` – verifica internet passando **solo dal Wi-Fi** di casa
- `Notifier` – invio Telegram (Wi-Fi o SIM), coda dei messaggi, SMS di riserva
- `MainActivity` – configurazione e stato
- `AlarmReceiver`, `BootReceiver` – sveglia periodica e avvio all'accensione
