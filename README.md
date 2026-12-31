# Alarms Everywhere

[![Verifica Alarms Everywhere](https://github.com/gernalix/Sveglia/actions/workflows/verify.yml/badge.svg?branch=main)](https://github.com/gernalix/Sveglia/actions/workflows/verify.yml) · [Download](https://github.com/gernalix/Sveglia/releases) · [Stato delle verifiche](docs/STATO.md) · [Apache 2.0](LICENSE)

Programma una sveglia sul telefono, collegala a un evento di Google Calendar o attivala da un'altra app Android. L'Agenda mostra separatamente lo stato del telefono, di Fedora e della Band. Lo Storico distingue l'ora impostata dall'attivazione osservata e indica dove è stato chiesto l'arresto.

Una visita alle 10 può avere una sveglia alle 8 su tutti i dispositivi e una seconda alle 9:30 solo sul telefono. Se sposti l'appuntamento, gli orari vengono ricalcolati dopo la sincronizzazione. I dispositivi eseguono in locale gli allarmi che hanno già ricevuto.

<p align="center">
  <img src="docs/images/agenda.png" alt="Agenda e prossima sveglia" width="23%">
  <img src="docs/images/events.png" alt="Eventi con orari delle sveglie" width="23%">
  <img src="docs/images/rules.png" alt="Regole automatiche ed esclusioni" width="23%">
  <img src="docs/images/history-night.png" alt="Storico in tema scuro" width="23%">
</p>

<sub>Anteprime Android generate dalla suite JVM con dati sintetici.</sub>

## Primo avvio

1. Scarica da [Releases](https://github.com/gernalix/Sveglia/releases) il pacchetto di anteprima firmato `AlarmsEverywhere-preview.apk` e `SHA256SUMS`. Verifica i file con `sha256sum --check --ignore-missing SHA256SUMS`. Per installarlo usa un dispositivo Android 9 o successivo e un metodo consentito dalle protezioni attive.
2. Apri **Alarms Everywhere → Impostazioni**. Controlla sveglie esatte, notifiche, accesso a schermo intero, volume sveglie e modalità Non disturbare. L'app mostra gli impedimenti rilevabili e i collegamenti alle impostazioni di Android.
3. In **Agenda** premi **Crea sveglia** o **+**. Scegli giorno, ora e dispositivi. Per la prima prova lascia solo il telefono. Seleziona un suono e salva. Tocca l'allarme per modificarlo o disattivarlo.
4. Fai una prova a schermo spento prima di affidarti a una nuova configurazione. Il pulsante **Arresta** è anche nella notifica. Controlla poi **Storico**.

L'anteprima non consente il debug. La chiave temporanea della CI non è recuperabile e cambia a ogni esecuzione. La variante debug separata è destinata ai test strumentali con soli dati sintetici. Per un'installazione continuativa firma privatamente `AlarmsEverywhere-unsigned.apk` con una chiave dedicata che potrai riutilizzare. Un cambio di firma impedisce l'aggiornamento sul posto. Disinstallare l'app cancella l'archivio locale e le chiavi. Il pacchetto Android è `io.github.gernalix.sveglia`.

## Configurazione facoltativa

| Obiettivo | Dove iniziare | Cosa serve |
| --- | --- | --- |
| Associare più allarmi agli eventi | [Eventi e serie](docs/ARCHITETTURA.md#calendar) | Client OAuth Google Android associato a package e certificato. Seleziona i calendari dopo il consenso |
| Creare automatismi | [Regole](docs/ARCHITETTURA.md#metadati-e-regole) | Combina condizioni, controlla l'anteprima e imposta priorità ed esclusioni. Le eccezioni esplicite precedono le regole |
| Far suonare il computer | [Companion Fedora](docs/FEDORA.md) | Estrai `AlarmsEverywhere-Fedora.tar.gz`, entra in `AlarmsEverywhere` ed esegui `./packaging/install.sh` come utente desktop. Per fermare usa `sveglia stop` |
| Propagare arresti, regole, associazioni locali e sveglie condivise | [Relay HTTPS](docs/RELAY.md) | Una coppia di dispositivi registrati e un endpoint HTTPS autorizzato. Il progetto non include un servizio online |
| Programmare una Band | [Dispositivi → Gadgetbridge](docs/ARCHITETTURA.md#band) | API sveglie attiva, indirizzo del dispositivo e slot liberi riservati. Controlla il risultato direttamente sul bracciale |
| Ricevere avvisi su errori persistenti | [Credenziali](docs/CREDENZIALI.md) e Impostazioni | Bot e chat Telegram propri, soglia e avviso facoltativo di ripristino |
| Chiamare l'app da Kotlin | [API locale v1](docs/API-ANDROID.md) e [client dimostrativo](sample/src/main/java/org/example/alarmclient/) | Consenso esplicito per applicazione e operazione. Nessun evento Google necessario |

Per le sveglie manuali sul telefono non servono account, server o altre applicazioni. Il repository, l'identificativo tecnico e il comando del companion conservano il nome `Sveglia`.

## Prima di collegare Google

Il collegamento è facoltativo. Fedora chiede la sola lettura. Android può anche salvare le impostazioni delle sveglie negli eventi modificabili. Entrambi conservano i dati selezionati per funzionare offline. L’[informativa sulla privacy](docs/PRIVACY.md) descrive i dati, le integrazioni facoltative e come rimuovere l'accesso e le copie locali.

## Limiti da conoscere

- Il telefono deve essere acceso. Revoca delle autorizzazioni, arresto forzato e restrizioni di sistema possono impedire l'esecuzione. Il volume della singola sveglia è relativo allo stream sveglie Android.
- Fedora porta **l'uscita selezionata al 100%** durante la riproduzione, anche se prima era silenziata. Prima della prova scollega le cuffie. Il servizio richiede una sessione utente con PipeWire e non risveglia il computer dalla sospensione.
- Gadgetbridge permette di inviare la programmazione. L'API utilizzata non restituisce la conferma della vibrazione e non garantisce di fermare una vibrazione già iniziata. La finestra sicura esclude gli orari ambigui e quelli oltre la prossima occorrenza locale.
- Con la rete assente l'arresto remoto attende la riconnessione. Con il relay disattivato telefono e Fedora possono ancora leggere separatamente le proprietà private degli eventi Google.
- Il gestore delle credenziali decide quali suggerimenti mostrare. Per un token usa il campo password di una voce Accesso dedicata. Verifica il comportamento con il tuo provider prima di usare dati reali.

## Sviluppo e verifica

Consulta [Architettura](docs/ARCHITETTURA.md), [compilazione e firma](docs/BUILD.md) e [collaudo su hardware](docs/COLLAUDO.md). La [pipeline](.github/workflows/verify.yml) usa runner standard su repository pubblici, dati sintetici, lint, test JVM e Python e scansione dei file e della cronologia Git. Le prove su dispositivi fisici sono separate. Non abilitare Actions su copie private.

Il codice originale è distribuito con [licenza Apache 2.0](LICENSE). Consulta anche [NOTICE](NOTICE). Mantieni credenziali, indirizzi personali, log, esportazioni, identificativi hardware e chiavi di firma fuori dal repository, dalle issue e dagli artifact pubblici.
