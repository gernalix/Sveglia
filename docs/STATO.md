# Alarms Everywhere · Stato delle verifiche

Consulta [l'ultima esecuzione su main](https://github.com/gernalix/Sveglia/actions/workflows/verify.yml?query=branch%3Amain) e le [release](https://github.com/gernalix/Sveglia/releases) per associare un pacchetto al commit e ai risultati effettivi. Le build precedenti danno evidenza per il loro codice. Un APK di collaudo installato non viene aggiornato automaticamente.

## Versione candidata 1.0.0 RC 1

La base del progetto autonomo è `108d6a1`. Il ramo di sviluppo `codex/sveglia` è affidato a Codex per gernalix e copre esclusivamente app Android, client di esempio, companion Fedora, relay, build, prove e documentazione di questo repository. L'obiettivo è la continuità degli allarmi locali anche senza rete. Nessun servizio esterno viene attivato. In CI si usano solo dati sintetici e runner pubblici standard.

Il candidato aggiunge la scelta fra sveglie Android contemporanee e conserva il primo avvio in caso di interruzione e ripresa del suono. La pubblicazione è subordinata a quattro job riusciti sullo stesso commit integrato in `main`. Il passo successivo per la verifica sul campo è eseguire il [collaudo](COLLAUDO.md) sulla versione pubblicata in una sessione concordata.

## Componenti disponibili

| Componente | Include | Verifica ulteriore per l'uso personale |
| --- | --- | --- |
| Android | Agenda, creazione manuale, regole ed eccezioni, storico e telemetria, servizio audio, ripristino Direct Boot, integrazione con altre app | Permessi, impostazioni di sistema, firma stabile e prove a telefono bloccato |
| Calendar | Consenso Google, selezione, paginazione e delta, lettura delle serie, PATCH con ETag, archivio in sola lettura e risoluzione dei conflitti | Client OAuth corrispondenti alle installazioni e calendario di prova |
| Fedora | Servizio utente systemd, archivio SQLite, selezione uscita PipeWire, arresto locale e remoto, installer e rimozione | Installazione esplicita nella sessione desktop, configurazione dei servizi desiderati |
| Relay | Server HTTPS, autenticazione, revoca, revisioni, ricevute, code, backoff e arresto | Ambiente isolato. Nessun servizio raggiungibile da Internet viene attivato dal progetto |
| Band | API allarmi di Gadgetbridge, titoli riservati, orizzonte civile e riconciliazione | Abilitazione, verifica degli slot e conferma fisica sul modello e firmware effettivi |
| Credenziali e avvisi | SecureCredentialField, Keystore, portachiavi, lettore 1Password, Telegram con soglia e deduplicazione | Accesso di test associato, bot e destinazione autorizzata |

## Evidenze automatiche

La [build 1758655](https://github.com/gernalix/Sveglia/actions/runs/52933820183) ha superato tutti e quattro i job su runner pubblici standard Ubuntu 24.04. Sono passati 28 test JVM dell'app, 10 del nucleo Kotlin e 34 test Python. La stessa suite Python è passata anche in Fedora 44 con Python 3.14.11 e PipeWire 1.6.12. La prova separata su uscita virtuale ha confermato il ripristino dopo interruzione forzata e la gestione delle sovrapposizioni. Lint Android ha restituito zero errori e 21 avvisi, descritti nella [guida alle build](BUILD.md). I conteggi per le revisioni successive sono riportati nelle rispettive esecuzioni.

- I test Android coprono le migrazioni Room, la logica di pianificazione, le autorizzazioni per chiamante, gli intent Gadgetbridge, i dati sensibili e le transizioni fra coda, telemetria e storico. Le immagini del README sono quattro dei nove rendering sintetici della [build fb6133a](https://github.com/gernalix/Sveglia/actions/runs/52931585035).
- I test Python coprono l'archivio e le migrazioni, Calendar, audio, coda e notifiche, un relay TLS su loopback, revoca e idempotenza, provisioning, installazione, aggiornamento e ritorno alla versione precedente. Le prove unitarie usano dipendenze simulate. Su push il job esegue anche la suite in un contenitore Fedora 44 isolato e controlla riavvio e ripristino con un server PipeWire e un'uscita virtuale.
- La pipeline verifica wrapper e privilegi, analizza i sorgenti, cerca segreti nei file e nella storia raggiungibile e verifica pacchetti, destinazioni delle suite e certificati. La chiave temporanea di anteprima non viene pubblicata né conservata.
- La generazione degli APK per dispositivi fisici non avvia un emulatore, non esegue le prove sul dispositivo e non attesta alcun comportamento del firmware.

## Evidenze fisiche e limiti

Le prove hardware hanno utilizzato le build [f65c3d4](https://github.com/gernalix/Sveglia/actions/runs/52922769629) e [35ef8d3](https://github.com/gernalix/Sveglia/actions/runs/52925484219), con configurazioni e dati di prova. Sono stati osservati avvio del player Android a schermo spento, filtro Solo sveglie, rete esclusa per l'app, Keystore, semantica dei campi, rifiuto delle chiamate prive di consenso e comparsa del gestore di credenziali. Sul desktop sono stati verificati riproduzione, passaggio al volume nominale, ripristino dei singoli canali, allarmi sovrapposti e riavvio del servizio senza rete. Nella prova in coppia entrambi i client hanno eseguito lo stesso allarme e il telefono ha fermato la riproduzione sul computer tramite un relay TLS temporaneo. Orologi diversi producono scarti anche con una scadenza identica.

Restano da verificare su hardware l'installazione della versione finale con una firma mantenuta nel tempo, schermo intero bloccato, riavvio completo, Doze forzato, il percorso positivo del client esterno, la compilazione di una credenziale effettivamente associata, le scritture su Calendar e la consegna Telegram. Non è stato programmato un bracciale in assenza di uno slot identificabile con certezza. La vibrazione e l'arresto sul dispositivo non si possono dedurre dall'invio di un broadcast.

Il [protocollo di collaudo](COLLAUDO.md) descrive come raccogliere le evidenze mancanti senza confondere una richiesta, la programmazione e l'attivazione osservata.
