# Prove su dispositivi fisici

Le prove strumentali richiedono un dispositivo reale autorizzato. La CI pubblica usa dati sintetici e non interagisce con hardware personale. Gli APK del client dimostrativo, dei test e dell'app da provare devono provenire dalla **stessa esecuzione**. Non disinstallare una versione con dati da conservare per cambiare firma.

## Preparazione

1. Concorda l'orario, libera gli altoparlanti da cuffie e auricolari e prepara il comando di arresto. Interrompi la prova se il dispositivo è in uso per altre attività. Registra solo versione, condizioni, esito e tempi relativi in un verbale privato.
2. Verifica SHA-256 e firma. In Android usa **Impostazioni** dell'app per aprire i pannelli di sistema. Autorizza, se desiderato, sveglie e promemoria, notifiche e schermo intero. Mantieni attive le protezioni del sistema. Se l'installazione è bloccata fermati.
3. Per il test strumentale esegui il runner sotto, selezionando con `ANDROID_SERIAL` il dispositivo fisico autorizzato. I test normali non fanno suonare gli allarmi. La variante separata **Alarms Everywhere QA** usa il suffisso `.qa` nel package e nel provider. Non collegarvi account reali.

```sh
adb install AlarmsEverywhere-debug.apk
adb install -t AlarmsEverywhere-tests.apk
adb install Client-demo.apk
adb shell am instrument -w -e class io.github.gernalix.sveglia.DeviceChecks \
  io.github.gernalix.sveglia.test/androidx.test.runner.AndroidJUnitRunner
```

Per le prove isolate del pacchetto QA, scarica l'artifact **Physical-QA** dello stesso run e verifica le somme interne e installa i quattro APK abbinati. Queste istruzioni riguardano il formato dell'artifact con client QA separato.

```sh
sha256sum --check SHA256SUMS
adb install AlarmsEverywhere-QA.apk
adb install -t AlarmsEverywhere-QA-tests.apk
adb install Client-QA.apk
adb install -t Client-QA-tests.apk
adb shell am instrument -w -e class io.github.gernalix.sveglia.DeviceChecks \
  io.github.gernalix.sveglia.qa.test/androidx.test.runner.AndroidJUnitRunner
```

Verifica i permessi anche per QA. Con la finestra di test aperta puoi eseguire la prova esplicitamente udibile. Imposta il telefono nelle condizioni da verificare prima della scadenza. La prova chiede l'arresto dalla stessa app dopo circa 1,35 secondi. Se qualcosa non funziona, utilizza **Arresta** sul telefono.

```sh
adb shell am instrument -w -e class io.github.gernalix.sveglia.AlarmAcceptance \
  -e audible yes -e delay 30 \
  io.github.gernalix.sveglia.qa.test/androidx.test.runner.AndroidJUnitRunner
```

Prima di scollegare la rete, considera che il debug wireless può interrompersi. Preferisci il cavo per le verifiche di assenza rete. La prova manuale si svolge anche senza ADB. Non disattivare forzatamente reti, Bluetooth o protezioni tramite script.

Il test accetta anche `-e delay 120 -e ringMs 4500` per osservare più cicli. La durata del suono è limitata a cinque secondi prima della richiesta di arresto. Il rapporto indica lo stato interattivo, la disponibilità della rete, il filtro Non disturbare e lo stato Doze osservati prima della scadenza. Controlla separatamente l’apertura di RingActivity e lo stato del player.

### Partenza da Doze profondo

Android può rinviare l’ingresso in Doze quando c’è una sveglia imminente. La [regola di Android 17](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/apex/jobscheduler/service/java/com/android/server/DeviceIdleController.java#3950) confronta la prima scadenza che interrompe il riposo con `min_time_to_alarm`. Anche il comando di prova rispetta questo controllo. Verifica prima che la scadenza sia oltre la soglia e che non ci sia già una prova forzata in corso. Lascia intatte soglia, orologio, sveglie e protezioni.

Su un dispositivo autorizzato prepara due terminali con lo stesso `ANDROID_SERIAL`. Spegni lo schermo. Nel primo terminale avvia la prova locale separata.

```sh
adb shell am instrument -w -e class io.github.gernalix.sveglia.AlarmAcceptance \
  -e audible yes -e fromDeepIdle yes -e delay 25 \
  io.github.gernalix.sveglia.qa.test/androidx.test.runner.AndroidJUnitRunner
```

Quando compare `WAITING_FOR_DEEP_IDLE`, usa il secondo terminale. Esegui il blocco solo se `mForceIdle=false` e la modalità profonda è abilitata. Tieni disponibile una connessione ADB affidabile per il ripristino.

```sh
(
  set -e
  trap 'adb shell cmd deviceidle unforce' EXIT
  adb shell cmd deviceidle force-idle deep
  adb shell cmd deviceidle get deep
  sleep 35
)
```

In caso di interruzione verifica subito `mForceIdle=false` in `adb shell dumpsys deviceidle`. Se la prova ha lasciato la forzatura attiva esegui `adb shell cmd deviceidle unforce`. Se Android rifiuta il passaggio, la prova attende al massimo 30 secondi e termina senza programmare la sveglia.

La sequenza attesa è `IDLE` sul sistema e, nel primo terminale, `DEEP_IDLE_BEFORE_ARM`, `ARMED`, `AFTER_ARM`, `START`, `ACTIVE_AT_STOP`, `LOCAL_STOPPED` e un test superato. Riporta separatamente lo stato al momento della programmazione e quello osservato prima della scadenza. Android può [uscire da Doze per consegnare una sveglia](https://developer.android.com/training/monitoring-device-state/doze-standby). Lo schermo spento da solo non prova il riposo profondo. Questa prova misura la programmazione da uno stato di riposo già raggiunto. Non misura un’intera notte di inattività naturale.

## Confronto delle revisioni Calendar su hardware

Usa gli APK QA compilati dallo stesso commit dello strumento, senza account, altre prove in corso o sveglie QA programmate. Abilita le sveglie esatte per QA. Con `ANDROID_SERIAL` sul telefono autorizzato, dalla radice del progetto esegui il comando seguente.

```sh
python3 -m tools.calendar_acceptance --physical-qa
```

Le otto pagine sintetiche alimentano i lettori Calendar dei due client. Vengono controllati gli identificativi e gli istanti di ogni attivazione prevista dopo creazione, modifica e cancellazione, poi dopo l’aggiunta di una serie, lo spostamento con eccezione, la modifica generale, il ripristino dell’eredità e la rimozione della serie. Il companion usa un database temporaneo. Android usa Room in memoria e programma davvero sveglie di prova distanti almeno un’ora. Per ciascun passaggio verifica il registro di avvio e i PendingIntent, poi cancella le programmazioni anche in caso di errore. Verifica gli indicatori `FEDORA_CALENDAR_STEPS 8`, `CALENDAR_8_CLEAN` e un test effettivamente riuscito. L’esercizio non copre il consenso OAuth o i server Google.

## Filtri dello storico e campi protetti

Con il telefono sbloccato e disponibile, esegui le due verifiche visive automatiche nella sola variante QA. Lo storico visualizzato contiene esclusivamente tre righe sintetiche. Il test seleziona la data, combina dispositivo, esito e regola, azzera i filtri e cerca per origine e titolo.

```sh
adb shell am instrument -w -e class io.github.gernalix.sveglia.ScreenAcceptance \
  io.github.gernalix.sveglia.qa.test/androidx.test.runner.AndroidJUnitRunner
```

Per ciascuno dei tre campi il test chiama direttamente il metodo Android `autofill` con un marcatore casuale, verifica testo oscurato e conferma della compilazione, quindi cancella il valore. La prova del selettore, della biometria e del riempimento da 1Password resta separata.

## Soglia degli avvisi con guasti HTTPS

Esegui `python3 -m tools.alert_acceptance`. Un server effimero sul solo loopback restituisce quattro errori HTTP 503 e poi una conferma. L’archivio di prova viene chiuso e riaperto a ogni passaggio. Le richieste destinate a Telegram usano un ricevitore HTTPS locale. La sequenza cumulativa prevista è `[0, 0, 1, 1, 1]` con la soglia impostata a tre e l’avviso di ripristino disattivato. Non vengono lette credenziali reali o inviate notifiche esterne.

## Chiamate da un'altra app Android

Il client QA usa un altro UID e punta solo ad **Alarms Everywhere QA**. Prima della concessione e dopo la revoca esegui il controllo di rifiuto. Apri **Client di prova QA → Richiedi accesso**, controlla il package e scegli esplicitamente le autorizzazioni. La modalità `manage` verifica la creazione idempotente, lo stato, la modifica e la cancellazione di una sveglia di prova. Richiede Gestione e le sveglie esatte. La modalità `ring` richiede anche Avvio immediato e Arresto, verifica prima il consenso di arresto e fa suonare il dispositivo. Usala solo nella finestra concordata. Se la prova si interrompe, controlla Agenda e usa Arresta.

```sh
runner=org.example.alarmclient.qa.test/androidx.test.runner.AndroidJUnitRunner
suite=org.example.alarmclient.ApiAcceptance
adb shell am instrument -w -e class "$suite#noAccess" -e mode denied "$runner"
# Dopo il consenso in Client di prova QA
adb shell am instrument -w -e class "$suite#manageOwnAlarm" -e mode manage "$runner"
# Solo con verifica udibile autorizzata
adb shell am instrument -w -e class "$suite#immediateAndStop" -e mode ring -e audible yes "$runner"
# Revoca da Dispositivi e ripeti il controllo noAccess
```

Per ogni comando verifica l'esecuzione di un test effettivo. Un test saltato o un runner privo di test non prova la funzione. Il client non può concedersi accesso da solo.

## Companion e collegamento isolato

Dal checkout sul computer con gli strumenti Fedora, OpenSSL, `pw-dump` e ADB, avvia le prove separatamente. Tutte portano l'uscita al **100%**. Esegui solo con l'utente presente, l'uscita appropriata e nessun altro flusso attivo.

```sh
python3 -m tools.fedora_acceptance --confirm-audible
python3 -m tools.service_acceptance --confirm-audible
python3 -m tools.paired_acceptance --confirm-audible
```

La prima imposta un livello di partenza inferiore al massimo, esegue un ciclo del motore e confronta ogni canale e il mute dopo lo stop. Un blocco finale ripristina lo stato precedente alla prova. La seconda esegue un servizio temporaneo isolato con le sole socket AF_UNIX, verifica il riavvio e due stop tramite CLI, uno selettivo e uno generale. La terza usa il package QA e un relay TLS temporaneo su `127.0.0.1`, collegato al telefono tramite il solo inoltro ADB. Il processo di test accetta il certificato effimero e verifica il nome dell'host. La configurazione di fiducia del sistema non cambia. I token sintetici e l'archivio di prova sono indipendenti dai profili d'uso. Questo controllo non misura la latenza su Internet tra reti diverse. La prova di coppia richiede 3,8 secondi di riproduzione sul telefono, confronta le tracce dello stesso allarme e misura la sovrapposizione degli intervalli di attività. Per superare il controllo, il computer deve essere già attivo al momento della richiesta di arresto e la durata in comune stimata deve superare il tempo di andata e ritorno della misura degli orologi. Per stimare il ritardo separa l'offset fra gli orologi dalla differenza fra i tempi di arresto. Il test esegue cinque letture, riporta quella col percorso più breve e il relativo tempo di andata e ritorno. Il test Android cerca un marcatore sintetico nel database, nei file ausiliari presenti, nelle preferenze e nei log del solo UID QA. I contenuti rimangono sul telefono. Una riga di controllo verifica la disponibilità del log. Il risultato aggregato è identificato da `QA_PRIVATE_SCAN_OK`.

## Matrice di accettazione

Marca come superata una prova soltanto se disponi delle evidenze indicate. Annota separatamente i casi bloccati, non eseguiti o con esito solo parziale.

| N. | Prova | Evidenza da raccogliere |
| --- | --- | --- |
| 1 | Crea una sveglia tra due minuti e spegni lo schermo | Schermo spento prima della scadenza, suono ripetuto e arresto esplicito |
| 2 | Attiva Non disturbare consentendo le sveglie, ripeti e ripristina la modalità iniziale | Filtro attivo, udibilità osservata, arresto e storico |
| 3 | Dopo la programmazione disconnetti i dati e il Wi-Fi, poi ripristinali | Assenza di rete alla scadenza, suono e storico locale |
| 4 | Controlla Protezione avanzata prima e dopo installazione e prove | Stato attivo in entrambi i momenti, nessuna deroga |
| 5 | Usa la prova audio Fedora da un livello ridotto | Tutti i canali a 65536, mute disattivato, flusso attivo e ascolto |
| 6 | Arresta su Fedora, prova anche con due sveglie sovrapposte | Ripristino degli interi originali per canale e mute solo all'ultimo stop |
| 7 | Programma su telefono e computer con un ID comune | Due attivazioni osservate, orari e scarto rispetto alla scadenza |
| 8 | Arresta dal telefono durante la prova doppia | Richiesta del telefono ricevuta dal computer, arresto del processo, volume ripristinato e telemetria di ritorno |
| 9 | Con l'API Gadgetbridge attiva verifica prima gli slot liberi. Crea una singola sveglia a cinque minuti, quindi spostala | Verifica visiva dell'ora sul bracciale e delle sveglie personali intatte, verifica separata della cancellazione |
| 10 | Programma una nuova sveglia nativa, controllala sulla Band e scollega davvero il Bluetooth | Vibrazione osservata con Bluetooth scollegato, arresto sul bracciale, successiva riconnessione |
| 11 | In un calendario dedicato crea, sposta e cancella un evento sintetico | Una sola programmazione aggiornata su ogni client, nessuna attivazione all'ora cancellata |
| 12 | Cambia solo una data di una serie e poi ripristina l'ereditarietà | Variazione limitata alla data originale anche se l'occorrenza è spostata |
| 13 | Cambia tutte le occorrenze della serie | Le occorrenze ereditate seguono il master, le eccezioni restano valide e lo storico non cambia |
| 14 | Usa il [client Android](API-ANDROID.md) prima e dopo aver concesso i permessi, poi revocali | Rifiuto iniziale, creazione, modifica, stato, cancellazione, avvio, stop e rifiuto dopo la revoca |
| 15 | Con un bot e una chat di prova autorizzati imposta soglia 3 e provoca un errore di rete controllato | Nessun invio al primo e secondo errore, un solo messaggio al terzo, eventuale ripristino senza segreti |
| 16 | Confronta Storico con due dispositivi, prova i filtri per data, origine, esito, regola e destinatario | Tempi osservati, richiedente, durata e reazione coerenti. Nessuna vibrazione dedotta dal solo invio alla Band |
| 17 | Tocca i campi protetti con 1Password attivo, poi prova la chiave | Suggerimento o selettore del provider visibile e coerente con il campo |
| 18 | Scegli una voce Accesso dedicata e sintetica | Campo riempito e oscurato senza appunti, autenticazione eseguita dal provider |
| 19 | Con un marcatore sintetico controlla file locali, SQLite, WAL, log del solo processo e Git | Il marcatore non deve comparire in chiaro. Verifica anche il test Keystore e la scansione dell'intera cronologia |

Al termine ripristina i livelli, il Bluetooth, le reti e Non disturbare. Revoca i permessi del client di esempio. Non allegare alla CI pubblica screenshot, backup, dati di login o output diagnostici dei dispositivi.
