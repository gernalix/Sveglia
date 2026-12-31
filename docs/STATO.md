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
