# Stato della consegna

- Responsabile del lavoro su `codex/sveglia` · Codex per gernalix
- Base · repository nuovo, privo di ref preesistenti
- Ambito · Android, companion, protocollo, backend, CI, test e documentazione in questo repository
- Obiettivo · allarmi offline con propagazione verificabile e comandi circoscritti
- Vincoli · runner pubblici standard gratuiti, dati sintetici, nessuna chiave di produzione in CI, nessun emulatore
- Verificato · repository pubblico vuoto, nessuna release, PR o esecuzione pregressa
- Completato · base della distribuzione e licenza
- Da verificare · implementazione, pipeline, APK, installazioni e hardware

Prossimo passo · costruire il primo candidato eseguibile e verificare la pipeline pubblica.

## Contratti condivisi

Base iniziale `108d6a1`. Il primo controllo su [b177732](https://github.com/gernalix/Sveglia/actions/runs/52917729487) ha completato compilazione, test iniziali, lint, controlli Python e ricerca di segreti. La distribuzione APK era intenzionalmente esclusa in assenza della schermata iniziale.

Sono stati aggiunti regole, identità, gestione delle pagine Calendar, OAuth desktop e relay HTTPS. Prossimo passo · collegare gli archivi locali e i servizi di attivazione, poi verificare le prove complete.

## Companion

Il controllo [c0a0381](https://github.com/gernalix/Sveglia/actions/runs/52918598301) ha convalidato il nucleo Android e rilevato una fixture Python con un tipo errato. Corretto il test senza allargare lo schema di rete. Aggiunti archivio XDG, sincronizzazione, audio, CLI e unità utente. Prossimo passo · verificare il companion e collegare l'interfaccia Android ai servizi.

## Alarms Everywhere

Nome pubblico aggiornato. Identificativo Android, remote e comando del companion restano stabili. La CI [c76f0e8](https://github.com/gernalix/Sveglia/actions/runs/52919609032) ha superato i tre job per il primo archivio Room. I controlli successivi hanno evidenziato una conversione Kotlin tra moduli e un'ipotesi sul numero di suggerimenti Autofill, entrambe corrette. Il candidato ora include UI, servizi, API, sincronizzazione e controlli su dispositivo separati. Prossimo passo · convalidare l'intero APK e la distribuzione.

## Verifiche dell'interfaccia

Il primo tentativo completo [b99bfbc](https://github.com/gernalix/Sveglia/actions/runs/52922129579) ha individuato l'inizializzazione mancante di WorkManager nel test JVM. Il client ora evita di richiedere un lavoro di rete quando la coda è vuota. Aggiunti test HTTPS isolati, client di esempio, archivio Fedora e rendering JVM sintetico. Prossimo passo · ispezionare risultati e pacchetti generati.

## Primo APK completo

La [build f65c3d4](https://github.com/gernalix/Sveglia/actions/runs/52922769629) ha completato i tre job, 17 test JVM e 18 Python. Verificati i digest degli artifact, la firma dei tre APK di prova e i rendering delle sei sezioni. La prima esecuzione fisica ha evidenziato la necessità di Espresso 3.7 su Android 17 e un caso senza suggerimenti Autofill. Prossimo passo · convalidare gli aggiornamenti su un pacchetto QA isolato e verificare la propagazione degli arresti con dati effimeri.

Il run [7f2afb2](https://github.com/gernalix/Sveglia/actions/runs/52924795263) ha ricevuto HTTP 429 dal mirror Maven scaricando Android 11 per Robolectric. Configurata l’origine Maven Central e separata la produzione degli APK QA dalle verifiche JVM. Prossimo passo · convalidare entrambe le build e i test su hardware con consenso.

## Verifica su hardware

I quattro job della [build 35ef8d3](https://github.com/gernalix/Sveglia/actions/runs/52925484219) hanno completato 21 test JVM e 19 Python. Il pacchetto QA ha superato i test strumentali Keystore e Compose. Provati sul sistema reale schermo spento, filtro Solo sveglie, rete esclusa per l'app, due processi collegati tramite relay locale effimero e ripristino audio dopo stop remoto. La prova in coppia distingue lo scarto degli orologi dalla latenza. Aggiunto controllo del servizio senza rete con due sveglie sovrapposte.

La comparsa del gestore delle credenziali è stata osservata. Restano da verificare la compilazione di una voce associata, i permessi positivi del client con interazione reale, la programmazione e la vibrazione sul bracciale, Calendar con account e Telegram con destinazione autorizzata. Prossimo passo · verificare percorso di provisioning, firma, pacchetti e regressioni.

## Anteprima firmata e migrazione

La pipeline ha registrato un limite di Maven Central e una lettura concorrente di uno schema in generazione. Le piattaforme di test JVM ora usano impronte SHA-512 verificate e il generatore Room è serializzato tra le varianti. La [build 03a9621](https://github.com/gernalix/Sveglia/actions/runs/52929599844) ha superato i quattro job, 27 test JVM e 25 Python e ha firmato l'anteprima senza debug con un certificato temporaneo. Lo schema 3 conserva lo storico, la regola di origine e le sveglie disattivate. Il servizio riconosce separatamente una mancata riproduzione e una successiva ripresa.
