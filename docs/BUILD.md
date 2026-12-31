# Build, distribuzione e verifica

## Requisiti

Servono Git, JDK 17, Android SDK Platform 36 e Build Tools compatibili con AGP 8.13.2. Usa il wrapper Gradle 8.13 incluso, verificato con SHA-256. Per companion e relay usa Python 3.11 o successivo e OpenSSL per le prove TLS. L'esecuzione di riferimento è la [pipeline pubblica](../.github/workflows/verify.yml). I quattro job usano runner GitHub standard Ubuntu 24.04 e accesso in lettura. Non attivare Actions su fork o mirror privati.

## Riproduzione

Parti da un checkout pulito del commit o tag desiderato. Mantieni credenziali, chiavi di firma, dump e file personali fuori dalla directory del progetto.

```sh
sha256sum --check ci/wrapper.sha256
export ROBOLECTRIC_JARS="$HOME/.cache/alarms-everywhere/robolectric"
bash ci/robolectric.sh
./gradlew --no-daemon --continue :core:test :app:testDebugUnitTest \
  :app:assembleDebugAndroidTest :app:lintDebug :app:assembleDebug \
  :app:assembleRelease :sample:assembleDebug :sample:lintDebug
git diff --exit-code -- app/schemas
python3 -m unittest discover -s tests -v
python3 ci/guard.py
python3 ci/companion_archive.py
```

Per ricostruire le varianti Android isolate, esegui separatamente `./gradlew --no-daemon -PisolatedDeviceChecks=true :app:assembleDebug :app:assembleDebugAndroidTest :sample:assembleDebug :sample:assembleDebugAndroidTest`. L'output finisce in `app/build/isolated/outputs/apk` e `sample/build/isolated/outputs/apk`. La CI esegue anche Ruff con wheel Linux vincolata da hash, verifica delle unità systemd, analisi degli script di installazione, Gitleaks sull'albero e su tutta la cronologia raggiungibile, e verifica delle firme di prova con apksigner.

Per ogni coppia app–test, [android_pair.py](../ci/android_pair.py) verifica con `apksigner` un solo certificato e la stessa impronta per entrambi i file. Con `aapt2` controlla package, AndroidJUnitRunner e destinatario della strumentazione. Le coppie riguardano il pacchetto debug ordinario, la variante QA e il suo client di esempio. Per l'anteprima viene verificata l'assenza del flag di debug. Il controllo di allineamento copre l'APK senza firma e quello di anteprima. Le verifiche sui pacchetti non eseguono i test strumentali.

| Artifact della CI | Contenuto |
| --- | --- |
| AlarmsEverywhere | Anteprima firmata senza debug e digest dei cinque APK principali |
| Debug | APK per i test strumentali |
| Test-client | Test strumentali per l'APK debug e client indipendente dell'API |
| Release-unsigned | Build release senza firma privata |
| Physical-QA | App e client di prova con ID separati, due suite strumentali e digest dei quattro APK |
| Fedora | Archivio con sorgenti Python, unità, installer e istruzioni |
| Prove | Report XML dei test JVM, output lint, schema Room e immagini sintetiche delle sezioni |

Gli artifact sono temporanei. Gli asset delle [release](https://github.com/gernalix/Sveglia/releases) restano associati al tag. Le immagini sono rendering offscreen in JVM su dati sintetici. Nessun emulatore o dispositivo personale è impiegato nella CI.

## Prova Fedora 44 con PipeWire

Su push e avvio manuale il job companion usa anche il contenitore Fedora 44 per x86-64. La base è vincolata al digest del registro Fedora. La build installa dai repository della distribuzione i pacchetti firmati disponibili al momento. Le versioni effettive di Python e PipeWire sono nel log. Per ripetere la prova con Docker su Linux, dalla radice del progetto usa

```sh
docker build --tag ae-fedora-qa:44 - < ci/fedora.Dockerfile
python3 ci/fedora_check.py
```

Durante il test il contenitore non ha connettività esterna, privilegi, dispositivi audio fisici o socket della sessione desktop. Riceve una copia in sola lettura dei file necessari. Riesegue i test Python con le stesse fixture, poi crea un'uscita virtuale sul proprio server PipeWire. Avvia il servizio con due sveglie sovrapposte, termina bruscamente i processi di prova, richiama il recupero del mixer e riavvia il servizio. Controlla la ripetizione del segnale, l'arresto selettivo e quello generale, due volumi distinti e il mute, i timestamp, le chiavi esterne e la telemetria. Il risultato atteso include `CRASH_RECOVERY_OK` e `CHANNELS_AND_MUTE_RESTORED`. Solo l'ascolto su hardware può confermare l'udibilità.

## Lettura del report lint

Il job Android fallisce sugli errori lint. Il file `app/build/reports/lint-results-debug.txt` dell'artifact Prove elenca anche gli avvisi. Sono visibili le segnalazioni di aggiornamento di SDK e dipendenze. Prima di Android 14 il percorso delle password è Autofill, senza il pulsante Credential Manager. Il provider è esportato per contratto e controlla UID, package, firma, autorizzazione e proprietario con test dedicati. Il repository usa il contesto dell'applicazione. Le scritture sincrone del registro Direct Boot e delle credenziali verificano l'esito di `commit()` prima di proseguire.

## Verifica e firma privata

Per confrontare una ricompilazione usa il file release non firmato dello stesso commit. Android Gradle Plugin include lo SHA Git in `META-INF/version-control-info.textproto`, quindi anche un commit di sola documentazione può cambiare il digest. [verify_release.py](../ci/verify_release.py) esige che la revisione inclusa corrisponda esattamente a quella della CI e confronta ogni file del pacchetto sorgente con il corrispondente nell'anteprima. Consente solo i tre eventuali file di firma JAR aggiuntivi. Per ripetere il controllo passando i file pubblicati, dal checkout del tag usa `python3 ci/verify_release.py "$(git rev-parse HEAD)" AlarmsEverywhere-unsigned.apk AlarmsEverywhere-preview.apk`. Verifica anche la firma con `apksigner`.

La CI crea una nuova chiave effimera per firmare l'anteprima a partire dalla release non firmata e confronta l'impronta risultante. Non salva il keystore. Le build debug hanno certificati temporanei diversi tra job o esecuzioni. L'archivio Fedora viene scritto in ordine deterministico, con timestamp, modalità e proprietari normalizzati. Una catena di compilazione diversa può cambiare i byte degli APK. Confronta gli hash prima di dichiarare riproducibilità binaria.

Per un rilascio privato duraturo conserva in modo sicuro una chiave dedicata e il materiale per il ripristino. Gestisci le password con 1Password. Non passarle come argomenti o variabili d'ambiente. Usa i prompt interattivi del firmatario in un terminale privato.

```sh
sha256sum --check --ignore-missing SHA256SUMS
apksigner verify --print-certs AlarmsEverywhere-preview.apk
zipalign -c -P 16 -v 4 AlarmsEverywhere-unsigned.apk
apksigner sign --ks /percorso/privato/release.jks \
  --out AlarmsEverywhere.apk AlarmsEverywhere-unsigned.apk
apksigner verify --verbose --print-certs AlarmsEverywhere.apk
sha256sum AlarmsEverywhere.apk
```

Associa al client Google OAuth il package e il certificato effettivo della versione che verrà installata. Non caricare chiavi, store, segreti o configurazioni personali su GitHub. Una firma valida attesta l'integrità rispetto alla chiave usata. Non implica approvazione Play Store o idoneità a installazioni bloccate dalle policy del dispositivo.

### Firma con il lettore 1Password

Su un host con il lettore locale v1 descritto nella [guida alle credenziali](CREDENZIALI.md) è disponibile una seconda modalità. Serve un keystore privato, esterno al checkout, di proprietà dell'utente con modalità 0600. Usa la stessa password per il file e la chiave. Fissa l'impronta del certificato pubblico preventivamente verificata e il digest del pacchetto sorgente. Fornisci un percorso assoluto attendibile per il firmatario dell'SDK.

```sh
python3 -m tools.sign_android \
  --apksigner /percorso/sdk/build-tools/VERSIONE/apksigner \
  --keystore /percorso/privato/release.p12 --alias release \
  --ref RIFERIMENTO --field CAMPO \
  --certificate-sha256 IMPRONTA_CERTIFICATO --input-sha256 DIGEST_APK \
  AlarmsEverywhere-unsigned.apk AlarmsEverywhere.apk
```

La password passa per una pipe e non compare nella riga di comando. Il programma rifiuta output già esistenti, archivi con modalità insicura e firme con impronta diversa da quella prevista. La firma resta locale. Una firma valida non pubblica automaticamente l'APK.

Vedi il [protocollo di collaudo](COLLAUDO.md) per le verifiche di sistema, i limiti hardware e le osservazioni da tenere separate dalla CI.
