# Architettura e comportamento

## Confini

| Percorso | Responsabilità |
| --- | --- |
| `core` | Kotlin puro, orari civili, identità, schema chiuso, Google Calendar v3, regole, finestra Gadgetbridge |
| `app` | Compose Material 3, Room, Keystore, AlarmManager, foreground service, WorkManager, provider locale |
| `companion` | Python standard, OAuth desktop, sincronizzazione, archivio SQLite, audio, CLI e server HTTPS opzionale |
| `sample` | Client Android indipendente del provider v1 |
| `packaging` | Unità utente systemd e installazione del companion |
| `fixtures`, `tests` | Dati sintetici di riferimento e verifiche Python |

Gli identificativi tecnici conservano il nome originario del progetto. Ogni client programma il proprio orologio locale. Google è autorevole per gli eventi e per le proprietà private modificabili. Le sveglie manuali e i trigger non creano eventi fittizi. Il relay scambia configurazioni locali e arresti. L'uso autonomo sul telefono non richiede un account.

## Calendar

Android usa Google Identity Services con un client **Android** configurato per `io.github.gernalix.sveglia` e l'impronta SHA-1 del certificato che firma la build installata. Fedora usa un client **App desktop** separato con PKCE. Abilita Google Calendar API e configura l'eventuale elenco degli utenti di prova nel progetto Google Cloud. Entrambi chiedono `calendar.calendarlist.readonly`. Per gli eventi Fedora usa `calendar.events.readonly`, Android usa `calendar.events` per salvare le associazioni negli eventi modificabili. L'app non chiede di copiare token. Un cambio di firma può richiedere un nuovo client Android. Consulta l’[informativa sulla privacy](PRIVACY.md) prima di collegare i dispositivi.

La prima lettura chiama `calendarList.list` e `events.list` sui soli calendari selezionati. Google espande le ricorrenze con `singleEvents=true`. La finestra temporale comprende otto giorni di margine indietro e sessanta in avanti. Le letture successive usano `syncToken` senza parametri temporali incompatibili. Il codice segue `nextPageToken`, richiede gli elementi cancellati e legge il master di ogni serie interessata. Se il server risponde 410 riparte da una lettura completa. Ogni 24 ore rinnova la finestra, anche se non sono pervenute modifiche. Un download interrotto lascia in vigore la programmazione precedente.

L'identificativo stabile è il digest SHA-256 di parti UTF-8 separate da U+001F. La data originale di una ricorrenza è la data civile ISO per un evento all-day o l'istante UTC in millisecondi per un evento con ora. L'evento spostato conserva il valore originale.

| Tipo | Parti ordinate |
| --- | --- |
| Singolo | `once`, calendarId, eventId |
| Serie | `series`, calendarId, recurringEventId |
| Occorrenza | `instance`, calendarId, recurringEventId, originalStartTime normalizzato |
| Sveglia dell'evento | `alarm`, chiave dell'occorrenza, ID della configurazione |
| Sveglia indipendente | `manual`, ID della configurazione |
| Attivazione | `run`, ID della sveglia, millisecondi previsti |

L'istante corrente di inizio o fine determina la programmazione. Un arresto identifica la singola attivazione, così un messaggio ritardato non prende di mira un orario nuovo. I tempi delle giornate intere sono le mezzanotti civili del calendario. La fine restituita da Google è esclusiva. Una giornata con cambio d'ora può durare 23 o 25 ore.

## Metadati e regole

La proprietà `extendedProperties.private.svegliaV1` contiene una stringa JSON. Si aggiornano soltanto le proprietà private interessate con PATCH condizionale e `If-Match`. Google limita la dimensione di una singola proprietà. Il client verifica preventivamente il limite conservativo di 1024 byte e non tronca i dati. I campi dell'esempio sono sintetici.

```json
{
  "v": 1,
  "key": "0000000000000000000000000000000000000000000000000000000000000000",
  "rev": 1,
  "alarms": [
    {"id":"early","a":"start","m":-120,"d":["android","fedora","band"],"s":"pulse","v":true,"p":90,"x":true},
    {"id":"late","a":"start","m":-30,"d":["android"],"s":"system","v":true,"p":100,"x":false}
  ]
}
```

La chiave effettiva deve corrispondere al destinatario. Questo impedisce che una proprietà del master riportata da Google su un'istanza venga erroneamente letta come eccezione. La versione e la revisione sono interi. Sono ammessi al massimo 32 elementi con identificativi distinti, ancoraggio `start` o `end`, scostamento in minuti tra −10080 e +10080, destinazioni non duplicate, segnali enumerati, vibrazione booleana, intensità dall'1 al 100 e arresto sincronizzato booleano. Il modello non interpreta mai i valori come istruzioni.

L'elenco vuoto esclude l'evento. Un valore nullo ripristina l'ereditarietà. Prima si applica l'eccezione della singola occorrenza, poi il master, infine la prima regola attiva corrispondente in ordine di priorità decrescente e ID crescente. Le configurazioni equivalenti vengono deduplicate. Le condizioni sono combinate in AND o OR e possono essere negate. La fascia include l'inizio ed esclude la fine, ammette il passaggio a mezzanotte e segue il fuso dell'evento. Il lunedì vale 1. L'anteprima elenca le corrispondenze prima di eventuali override. La regola di riferimento è in [fixtures/rule.json](../fixtures/rule.json).

Su Calendar in sola lettura i metadati associati localmente sono scambiati con il relay quando configurato. Una modifica offline entra prima nell'archivio locale e poi nella coda. Se cambia solo una proprietà estranea, l'operazione ritenta con l'ETag corrente. Se è cambiata la stessa configurazione, il telefono chiede di scegliere da **Dispositivi**. Lo storico non viene ricostruito dalle regole correnti.

## Esecuzione Android

`setAlarmClock` riceve PendingIntent immutabili e distinti per ID di attivazione. Un registro minimale disponibile in Direct Boot non contiene titoli, credenziali o dati Google. Il servizio usa `USAGE_ALARM`, volume relativo per stream, ripetizione del segnale, vibrazione opzionale, notifica della categoria sveglia e arresto dedicato. Se la suoneria di sistema non è disponibile prova un segnale PCM locale. Il volume di sistema controllato nelle impostazioni è `STREAM_ALARM`. Il servizio supporta più sveglie contemporanee. Un tocco sull'Agenda o sulla notifica apre la specifica attivazione. **Arresta** ferma la sveglia mostrata e **Mostra la sveglia successiva** permette di scegliere fra quelle ancora attive. La schermata a telefono bloccato nasconde il titolo personale. Il registro conserva separatamente l'avvio del servizio e del player. Se il player non parte, l'allarme rimane arrestabile, l'errore viene registrato e la riproduzione ritentata con un intervallo crescente fino a 30 secondi. Una ripresa conserva l'errore e il primo avvio nello storico. Le interruzioni e le successive riprese osservate hanno tracce separate. Un player avviato non misura il suono nell'ambiente.

La ripianificazione avviene anche per riavvio, cambio di ora o fuso, sostituzione del pacchetto e concessione del permesso sveglie esatte. WorkManager effettua controlli periodici ogni 15 minuti circa. Il momento effettivo dipende da Android. La chiusura dell'interfaccia lascia attive le programmazioni. L'arresto forzato dalle impostazioni, la revoca dei permessi, il telefono spento, una restrizione del produttore o una configurazione audio incompatibile possono impedire l'allarme. Il servizio non disattiva Non disturbare né Protezione avanzata. Una programmazione accettata non è prova di udibilità. Una mancata attivazione viene riconosciuta oltre il margine di 15 minuti alla prima riconciliazione utile.

## Tentativi e avvisi

Ogni problema azionabile ha un contatore locale. Il ritardo iniziale configurato raddoppia fino a un'ora. Il telefono calcola il prossimo controllo tra i canali attivi. Una coda sospesa resta salvata e i conflitti espliciti richiedono una decisione. WorkManager può posticipare i controlli. Le sveglie già armate sono indipendenti dai tentativi di rete.

L'avviso Telegram è facoltativo. Si configura con una credenziale bot e una chat in **Impostazioni**. Allo scatto della soglia viene accodato un avviso con codice breve dell'operazione o dell'allarme, dispositivo, operazione, tentativi e codice dell'errore. I titoli dell'agenda e le risposte HTTP non vengono inviati. Le sveglie bloccate dalla stessa autorizzazione Android condividono un solo avviso. Il client limita la consegna a un messaggio al minuto e rimuove un avviso ancora in attesa se il problema si risolve. L'avviso di ripristino è separato e facoltativo. Un timeout dopo la ricezione del messaggio da parte di Telegram può causare una ripetizione, perché `sendMessage` non garantisce idempotenza.

## Band

Attiva in Gadgetbridge l'API di allarme per il dispositivo specifico. In **Dispositivi → Mi Band → Configura** puoi selezionare una Band già collegata o associata ad Android o indicare l'indirizzo mostrato da Gadgetbridge. L'elenco usa Bluetooth Connect solo su richiesta, limita i risultati ai nomi che contengono “Band” e non avvia né scansioni né associazioni. Controlla prima gli slot, assegna titoli a tutte le sveglie personali disattivate che vuoi conservare e indica solo gli slot liberi riservati. Il telefono usa i broadcast ufficiali `SET_ALARM` e `DISMISS_ALARM` indirizzati al package di Gadgetbridge. Assegna un titolo tecnico distinto per installazione e attivazione, e cancella solo per quel titolo. Il titolo comprende il prefisso tecnico e 29 cifre esadecimali, per un totale di 32 caratteri. Così rientra anche nel campo di modifica di Gadgetbridge. Prima di disattivare una voce già registrata dalla RC 1, il pianificatore confronta il titolo completo con quello derivato da installazione ed esecuzione. Solo dopo tale verifica cerca i primi 32 caratteri, presenti anche nella versione di 35 caratteri. Il filtro del provider è per sottostringa e distingue maiuscole e minuscole. Non usare il prefisso tecnico per sveglie personali.

Il protocollo non espone una lista di slot, un esito strutturato, la vibrazione fisica, la conferma di arresto dalla Band o un comando garantito per fermare una vibrazione già iniziata. Gli slot occupati possono causare un rifiuto silenzioso. La programmazione resta **Non verificabile** finché non viene osservata sul dispositivo. L'API conserva i titoli nel database Gadgetbridge anche se il firmware non li mostra.

Poiché l'API accetta solo ora e minuto e giorni settimanali, il programma invia singole occorrenze senza ripetizione. Accetta solo il prossimo minuto locale corrispondente entro 24 ore, con anticipo minimo di 75 secondi, senza ambiguità da ora legale e senza secondi residui. La riconnessione Bluetooth e la riconciliazione manuale ricostruiscono le richieste note. Per una cancellazione con scadenza futura si conserva il titolo, l'indirizzo e il package originario per ripetere la rimozione alla riconnessione. Il riarmo della stessa occorrenza ritira la rimozione pendente. Per ripetizioni future il telefono deve riuscire a comunicare con la Band entro una nuova finestra valida. Un orologio già correttamente programmato può continuare a vibrare offline nei limiti del firmware. Dopo un cambio di fuso o una cancellazione avvenuta durante una disconnessione occorre controllare il dispositivo.

## Riferimenti ufficiali

- [Sincronizzazione Google Calendar](https://developers.google.com/workspace/calendar/api/guides/sync)
- [Ricorrenze e istanze](https://developers.google.com/workspace/calendar/api/guides/recurringevents)
- [Proprietà estese](https://developers.google.com/workspace/calendar/api/guides/extended-properties)
- [OAuth Android](https://developer.android.com/identity/authorization)
- [Allarmi Android](https://developer.android.com/develop/background-work/services/alarms/schedule)
- [Gadgetbridge Alarms Intent API](https://gadgetbridge.org/internals/automations/intents/alarms/)
- [Mi Band 10 in Gadgetbridge](https://gadgetbridge.org/gadgets/wearables/xiaomi/#mi-band-10)
- [Funzioni dei dispositivi Xiaomi protobuf](https://gadgetbridge.org/basics/topics/xiaomi-protobuf/)
