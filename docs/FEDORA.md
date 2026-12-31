# Alarms Everywhere su Fedora

Il companion funziona nella sessione systemd dell'utente. Non ha un'interfaccia grafica da mantenere aperta. Sono sufficienti Python 3.11 o successivo, PipeWire con compatibilità PulseAudio, `pw-play`, `pactl`, Secret Service e `secret-tool`. Per le azioni desktop usa `notify-send`. Per il provisioning usa il lettore di 1Password configurato sul tuo host oppure, nelle installazioni autonome, la CLI ufficiale `op`.

## Installazione

Controlla il digest dell'archivio della release con `sha256sum`. Esegui i comandi come utente desktop, senza sudo.

```sh
tar -xzf AlarmsEverywhere-Fedora.tar.gz
cd AlarmsEverywhere
./packaging/install.sh
systemctl --user status sveglia.service
"$HOME/.local/bin/sveglia" doctor
```

Dal checkout basta `./packaging/install.sh`. L'installer prepara una versione in `~/.local/lib/sveglia`, registra il comando `~/.local/bin/sveglia` e abilita l'unità utente. Per aggiornare, esegui lo script della nuova versione. Le versioni precedenti del codice rimangono separate dai dati. Se un aggiornamento fallisce durante l'avvio, lo script ripristina collegamento, comando e unità precedenti e riavvia il servizio se era attivo. Questo ripristino riguarda il programma. Prima di una migrazione di versione proteggi anche l'archivio privato e il portachiavi. Se la directory dei programmi utente non è nel PATH, usa il percorso completo del comando.

## Impostazioni

Avvia `sveglia setup` per l'interfaccia testuale. È possibile cambiare un campo alla volta.

| Comando | Significato |
| --- | --- |
| `sveglia set sink NOME` | Uscita scelta da `pactl list short sinks`. Una stringa vuota seleziona quella predefinita all'attivazione |
| `sveglia set poll 300` | Intervallo Calendar in secondi, da 60 a 86400 |
| `sveglia set retry 5` | Primo intervallo di retry, da 1 a 600 secondi |
| `sveglia set threshold 3` | Soglia consecutiva per gli avvisi, da 1 a 100 |
| `sveglia set telegram 1` | Attiva gli avvisi dopo il provisioning |
| `sveglia set recovery 1` | Aggiunge un avviso al ripristino |
| `sveglia set device ID` | Identificativo registrato sul relay per il ruolo fedora |
| `sveglia set endpoint https://relay.example.invalid` | Esempio non operativo, sostituire con l'URL HTTPS del proprio relay |

Per ogni credenziale usa `sveglia provision CAMPO`. Alla richiesta inserisci il riferimento autorizzato `NOME/CAMPO` del [lettore 1Password](CREDENZIALI.md#lettore-1password-su-fedora). Per installazioni autonome puoi scegliere un riferimento `op://...` a un singolo campo. Non inserire il valore in chiaro nella shell. I campi ammessi sono `client_id`, `client_secret`, `device_token`, `bot_token`, `chat_id`. Il servizio audio opera anche se il gestore non è raggiungibile. Il portachiavi può richiedere lo sblocco dopo il login.

### Collegamento diretto a Google Calendar

1. In un progetto dedicato di [Google Cloud](https://console.cloud.google.com/) abilita [Google Calendar API](https://console.cloud.google.com/apis/library/calendar-json.googleapis.com). Configura il nome dell’app, l’assistenza e il contatto in Google Auth Platform. Per una prova personale esterna aggiungi il solo account autorizzato tra gli utenti di prova.
2. Nella sezione di accesso ai dati dichiara `https://www.googleapis.com/auth/calendar.calendarlist.readonly` per l'elenco dei calendari e `https://www.googleapis.com/auth/calendar.events.readonly` per gli eventi su Fedora. Se usi anche Android aggiungi al progetto `https://www.googleapis.com/auth/calendar.events`. Solo il client Android lo chiede per salvare le proprietà private degli allarmi. Leggi l’[informativa sulla privacy](PRIVACY.md).
3. Nei [client OAuth](https://console.cloud.google.com/auth/clients) crea **App desktop** per Fedora. Custodisci l’ID e il segreto del client in due campi protetti in 1Password. Tieni i file personali fuori dal progetto e dagli artifact. Non usare il client Web, un account di servizio Google o le credenziali di un’altra applicazione.
4. Per il telefono crea nello stesso progetto un secondo client di tipo **Android**. Usa il package `io.github.gernalix.sveglia` e la SHA-1 del certificato della build effettivamente installata. La mostra `apksigner verify --print-certs` sull’APK verificato. L’impronta dell’APK e quella del certificato sono diverse. La [firma di anteprima](https://github.com/gernalix/Sveglia/blob/main/docs/BUILD.md) cambia con la compilazione. In **Impostazioni → Google Calendar → Collega Google** scegli l’account e consenti i due ambiti. Non inserire il segreto del client desktop sul telefono.
5. Su Fedora, nella sessione grafica dell’utente che esegue il servizio, completa il consenso separato di sola lettura. Inserisci i soli riferimenti ai campi di 1Password quando il programma li richiede.

```sh
sveglia provision client_id
sveglia provision client_secret
sveglia oauth
sveglia oauth-check
sveglia calendars
sveglia select 1 3
systemctl --user restart sveglia.service
```

Il browser di sistema completa OAuth con PKCE e ritorno su loopback. Il companion verifica la risposta di Google e chiama Calendar API prima di sostituire il token di rinnovo in Secret Service. `sveglia oauth-check` verifica il rinnovo senza aprire il browser. Richiede solo il tipo di risposta a `calendarList.list`, senza nomi, indirizzi o eventi. Non modifica la selezione e non dimostra l’accesso in scrittura a un calendario specifico. In modalità esterna **Testing** Google [limita normalmente a sette giorni](https://developers.google.com/identity/protocols/oauth2#expiration) la durata dei token di rinnovo per questi ambiti. Se il consenso scade esegui di nuovo `sveglia oauth`.

Gli indici nell'esempio sono fittizi. Leggi l'elenco privato prima di scegliere. `select` sostituisce la selezione, senza numeri svuota l'elenco. Scegli su Fedora gli stessi calendari del telefono. Il companion legge autonomamente la finestra degli eventi e le proprietà private. Per regole automatiche personalizzate, configurazioni locali e sveglie manuali condivise occorre anche il relay. `sveglia logout` rimuove il token di rinnovo locale. Per revocare il consenso remoto usa la pagina di sicurezza dell'account Google.

Se passi da una versione che chiedeva la scrittura anche su Fedora, l'aggiornamento del software da solo lascia in vigore il vecchio consenso. Per ridurlo revoca il collegamento ad Alarms Everywhere nelle [connessioni Google](https://myaccount.google.com/connections), esegui `sveglia logout`, poi `sveglia oauth` e `sveglia oauth-check`. Una revoca può coinvolgere anche il telefono associato allo stesso progetto. Verifica di nuovo entrambi i dispositivi. Il companion rifiuta i permessi diversi da quelli richiesti quando Google restituisce l'elenco degli ambiti.

### Se Google blocca il consenso

Se nel browser compare **Access blocked** con un riferimento ad **Advanced Protection**, il [programma di protezione di Google](https://landing.google.com/advancedprotection/) consente l'accesso ai dati solo alle app Google e alle app di terzi verificate. L'aggiunta agli utenti di prova, l'attivazione di Calendar API e la firma dell'APK non equivalgono a questa verifica. Anche la sola lettura degli eventi è un [ambito sensibile](https://developers.google.com/identity/protocols/oauth2/production-readiness/sensitive-scope-verification).

Lascia attiva la protezione. Puoi interrompere l'attesa nel terminale con **Ctrl+C**. Se Google mostra il rifiuto senza tornare all'indirizzo locale, dopo tre minuti la CLI segnala l'assenza di risposta. Solo il browser conosce il motivo. Quando riceve un diniego esplicito, la CLI termina subito. In entrambi i casi conserva l'eventuale token precedente. Non copiare l'indirizzo di ritorno, codici o schermate dell'account nella diagnostica.

Il titolare del progetto può controllare lo stato nel [centro di verifica](https://console.cloud.google.com/auth/verification). In modalità **Testing** l'esenzione dalla verifica ordinaria per le app di prova lascia in vigore i requisiti dell'account. Il passaggio in produzione da solo non dà l'approvazione. Ripeti il consenso soltanto dopo aver risolto il blocco e verifica il rinnovo con `sveglia oauth-check`.

## Arresto e diagnostica

- `sveglia status` elenca sveglie e identificativi brevi. `sveglia history` mostra gli ultimi 100 record. Questi due output possono contenere dati personali.
- `sveglia stop` ferma tutte le sveglie attive sul computer. `sveglia stop PREFISSO` ne ferma una sola. L'azione **Arresta** della notifica desktop richiede un server di notifiche compatibile.
- `sveglia doctor` mostra solo disponibilità, contatori e codici di errore. Verifica anche `systemctl --user is-active sveglia.service pipewire.service pipewire-pulse.service`.
- `sveglia test --after 30` genera una prova locale udibile. **L'uscita passa al 100%.** Scollega cuffie e auricolari e prepara il comando di arresto prima del test.
- `sveglia recover` effettua il ripristino a servizio fermo. Se un'uscita è assente, ricollegala. Non si applica il volume salvato a un'altra uscita.

Prima della riproduzione il servizio salva nome dell'uscita, livelli interi per canale e mute in una transazione SQLite. Usa il livello nominale 65536 e riproduce con `pw-play`. L'intensità configurata riduce il flusso della singola sveglia. Al termine dell'ultima sveglia ripristina i livelli originali e verifica la rilettura. Il ripristino riguarda anche eventuali livelli iniziali amplificati. Un intervento manuale sul mixer durante la sveglia può essere sostituito dal ripristino. Il servizio non modifica la scelta dell'uscita predefinita. Il suono Sistema su Fedora è un segnale integrato.

Se la riproduzione fallisce, il servizio conserva la sveglia attiva e riprova con attesa crescente fino a 30 secondi. Lo storico conserva il primo avvio riuscito e segnala eventuali interruzioni e riprese. La coda Telegram ha un proprio ciclo di invio, così un problema persistente può essere segnalato anche durante l'allarme. L'arresto esplicito senza ripresa annulla l'avviso pendente e non genera un falso messaggio di ripristino.

Il database e i file audio risiedono sotto `$XDG_DATA_HOME/sveglia` (predefinito `~/.local/share/sveglia`). Usa cifratura del disco e backup privati. Il database SQLite contiene informazioni sugli eventi e dati sul funzionamento, non le credenziali. Il riavvio del servizio recupera gli stati pendenti. Un arresto improvviso del computer può rimandare il ripristino al login successivo. Non è previsto il risveglio da sospensione o ibernazione. Un computer spento o privo di sessione audio non può suonare. Al rientro, entro 15 minuti una sveglia pendente può ancora scattare, oltre questa soglia viene registrata come mancata.

## Disinstallazione

```sh
"$HOME/.local/lib/sveglia/current/uninstall.sh"
```

Lo script arresta il servizio, verifica il ripristino e rimuove unità, comando e versioni installate. Conserva archivio privato e credenziali. Per un ritiro definitivo revoca il dispositivo sul relay, revoca l'accesso Google ed elimina dal portachiavi le sole voci dell'app dopo aver verificato i dati da conservare.
