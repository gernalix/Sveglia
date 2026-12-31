# Relay HTTPS v1

Il relay è un servizio opzionale per una sola coppia telefono–computer. Non serve per far suonare gli allarmi già presenti. L'installazione di riferimento è isolata. La CI genera un certificato effimero per loopback, verifica lo scambio TLS con controllo dell'autorità, deduplica un arresto e verifica il rifiuto dopo la revoca. Non crea DNS, hosting, tunnel, risorse a pagamento o endpoint pubblici.

## Configurazione per un host autorizzato

Richiede Python 3.11 o successivo, una directory privata e un'origine HTTPS affidabile per i due client. Per un ambiente di produzione usa un utente dedicato senza privilegi, disco cifrato, limite di richieste e dimensioni, gestione del certificato e backup SQLite privati. Il backend conserva regole e allarmi condivisi in chiaro nel database locale dell'host. Non offre cifratura end-to-end. Tieni il database e le chiavi TLS fuori dal checkout. In una nuova installazione scegli identificativi tecnici privi di dati personali. Non usare il medesimo token su due dispositivi.

Crea in 1Password una voce Accesso dedicata per ciascun ruolo con password casuale di almeno 32 caratteri ASCII, preferibilmente 48 o più. Per la CLI usa riferimenti al campo password. Nessun segreto deve essere passato come argomento, variabile di shell o file nel progetto.

```sh
umask 077
db="$HOME/.local/share/alarms-relay/relay.sqlite"
op read 'op://Esempio/Telefono/password' | python3 -m companion.relay --db "$db" enroll telefono android
op read 'op://Esempio/Computer/password' | python3 -m companion.relay --db "$db" enroll computer fedora
```

Per eseguire il processo esclusivamente dietro un reverse proxy HTTPS sullo stesso host:

```sh
python3 -m companion.relay --db "$db" serve --behind-https-proxy --bind 127.0.0.1 --port 9443
```

La modalità proxy rifiuta bind diversi da loopback. Pubblica solo `POST /v1/exchange` quando autorizzato. Escludi intestazioni di autorizzazione, payload e indirizzi personali dai log. Se usi TLS diretto, sostituisci `--behind-https-proxy` con `--cert PERCORSO_CERTIFICATO --key PERCORSO_CHIAVE` e configura solo l'interfaccia autorizzata. I client accettano HTTPS con certificato attendibile e rifiutano i redirect.

In Android apri **Impostazioni → Relay HTTPS** e indica l'URL base senza il suffisso di protocollo e l'ID del telefono. Inserisci il token attraverso **Credenziale dispositivo**. In Fedora usa `sveglia setup` e `sveglia provision device_token`. Seleziona autonomamente gli stessi calendari su entrambi i dispositivi. Le regole, le sveglie manuali condivise e le associazioni in sola lettura sono trasmesse dal telefono. Per ritirare un dispositivo usa `python3 -m companion.relay --db "$db" revoke telefono`. Un nuovo dispositivo deve avere un ID e una credenziale nuovi. L'archivio mantiene i record dei dispositivi revocati per attribuire gli eventi passati.

## Pausa e cambio di relay

La sospensione conserva le operazioni, incluse le cancellazioni. Alla ripresa con lo stesso indirizzo il client prova a consegnarle. Per sostituire l'indirizzo dissocia prima il dispositivo. La dissociazione rimuove localmente credenziale del relay, cursore, revisioni e ricevute. Revoca sul server le vecchie credenziali e verifica gli allarmi che erano già stati distribuiti.

Sul telefono scegli **Sospendi collegamento**. Riapri il pannello per riprendere oppure per confermare **Dissocia relay**. La conferma scarta gli invii pendenti verso il vecchio relay e i conflitti dello stesso canale. I dati Calendar, le sveglie locali e lo storico restano sul telefono. Una nuova associazione trasmette le configurazioni correnti previste per la condivisione.

Su Fedora, termina prima eventuali sveglie attive. Il comando richiede un portachiavi sbloccato e il lock esclusivo del servizio. Una coda non vuota blocca l'operazione. Solo se puoi perdere gli invii pendenti usa `sveglia unpair --discard-pending`.

```sh
sveglia set endpoint ""
systemctl --user stop sveglia.service
sveglia unpair
systemctl --user start sveglia.service
```

## Contratto

Le richieste usano JSON UTF-8 e `Authorization: Bearer …`. Il relay memorizza unicamente il digest SHA-256 di ciascuna chiave ad alta entropia. Il confronto è a tempo costante. Non usare password umane brevi.

```json
{"v":1,"device":"telefono","role":"android","cursor":0,"ops":[]}
```

Ogni operazione contiene `id`, `kind`, `key`, `base`, `data`. Vale il limite di 16 operazioni per invio e 32 KiB per operazione. Lo stesso ID con lo stesso corpo dello stesso mittente restituisce la ricevuta salvata. Dati diversi con lo stesso ID fanno fallire la transazione. Lo scambio restituisce `results`, `entries`, `cursor`, `more` e `presence`. Leggi le pagine di massimo 64 eventi in ordine di sequenza. Applica la pagina e registra il cursore in una sola transazione.

| Tipo | Chiave | Significato |
| --- | --- | --- |
| `config` | `manual:ID`, `rule:ID`, `policy:ID` | Confronta la revisione base con la testa. Un valore nullo cancella. Un conflitto restituisce il valore e la revisione correnti |
| `stop` | ID dell'attivazione | Richiesta di arresto con timestamp. Non può spegnere una futura attivazione spostata |
| `ack` | ID della richiesta | Ricevuta di acquisizione, applicazione o rifiuto della controparte |
| `telemetry` | ID dell'attivazione | Stato osservato, dispositivo, timestamp e codice d'errore eventuale |

Le ricevute del server attestano la persistenza della richiesta. Le conferme del client attestano che l'operazione è stata elaborata. Le prove di riproduzione e di arresto restano record separati. La Band non può inviare prova di vibrazione tramite questa API.

Quando `x` è falso, il companion rifiuta l'arresto automatico e restituisce `failed`. Il comando esplicito **Arresta su Fedora** nello storico aggiunge `direct: true` alla richiesta del telefono. È ammesso solo per un'attivazione in corso, oppure come conferma idempotente di una già arrestata. Non disattiva una sveglia futura.

Il relay è un registro durevole. La v1 non elimina automaticamente le voci già lette. Monitora lo spazio e limita l'accesso a chi è autorizzato a leggere l'intero storico condiviso. La sincronizzazione è a polling. Durante la riproduzione i client provano ogni due secondi, salvo rete, timeout e backoff. Il telefono in background resta soggetto a WorkManager, Doze e restrizioni di sistema. Un nuovo ordine diretto a un dispositivo scollegato non arriva finché non torna raggiungibile.
