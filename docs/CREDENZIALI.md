# SecureCredentialField e accessi

Il componente [SecureCredentialField](../app/src/main/java/io/github/gernalix/sveglia/SecureCredentialField.kt) è riutilizzabile in un progetto Jetpack Compose con Material 3, AndroidX Core, AndroidX Credentials, la risorsa `R.id.password` e l'icona Key. Usa un EditText Android dentro AndroidView per indirizzare l'esplicita richiesta Autofill al campo reale. Compose dichiara `ContentType.Password` e la semantica password. Il controllo nativo dichiara `AUTOFILL_HINT_PASSWORD`, priorità Autofill, tipo password, trasformazione oscurata e disattiva salvataggio automatico dello stato e apprendimento personalizzato della tastiera.

```kotlin
var input by remember { mutableStateOf("") }
SecureCredentialField(
    label = "Credenziale dispositivo",
    onValueChange = { input = it }
)
```

Ospita il componente in una finestra protetta con `FLAG_SECURE` o in un Dialog con `SecureFlagPolicy.SecureOn`. Visualizza un solo segreto per finestra. Non usare `rememberSaveable`, SavedStateHandle, log, appunti o anteprime contenenti dati reali. Consegna il valore a storage protetto nel thread di lavoro e chiudi il dialogo. Le stringhe JVM possono restare in memoria fino al garbage collector.

## 1Password

1. Configura 1Password come servizio di compilazione automatica Android e, se desiderato, abilita i suggerimenti sulla tastiera.
2. Crea una voce **Accesso** separata per ogni credenziale. Per token e API key salva il valore nel campo **password** della voce. Usa nomi distinti per identificare ruolo e destinazione.
3. In **Impostazioni → Credenziali** apri un solo campo. Toccalo per i suggerimenti oppure usa la chiave per richiedere esplicitamente Autofill. Se non compaiono, controlla in 1Password la voce **Mostra suggerimenti di compilazione** e la raccolta selezionata.
4. Se l'app non è ancora associata, seleziona **Apri 1Password** e cerca la voce appropriata. Controlla che l'app destinataria sia quella corretta. Per la prova scegli **Consenti una volta** se proposto. Il selettore **Cerca negli accessi associati** può essere vuoto al primo avvio. Il percorso per cercare un elemento non ancora associato parte da Autofill sulla tastiera o nel menu a discesa. Le app di prova con suffisso `.qa` sono distinte dall'app principale per il gestore. Autenticazione e riconoscimento biometrico sono gestiti dal provider.
5. Su Android 14 e successivi premi anche **Cerca negli accessi associati** per aprire il flusso ufficiale Credential Manager. Il provider deve avere una password associata all'identità dell'app. Il sistema può rispondere che non esistono credenziali disponibili senza mostrare alcun pannello. L'ID utente dell'elemento selezionato non viene memorizzato.
6. Il messaggio **Compilato dal gestore** appare quando il campo ha ricevuto un valore tramite Autofill o Credential Manager. Il messaggio non identifica il gestore e scompare se modifichi il testo. Per la sola verifica con una voce sintetica chiudi senza salvare. Per l'uso effettivo verifica che il campo resti oscurato, conferma e prova l'integrazione. Non mostrare valori in screenshot o registrazioni dello schermo.

La chiave è un comando generico dell'app. L'icona di 1Password, il pannello dei suggerimenti, la scelta dell'elemento e la possibilità di riempire un determinato campo dipendono da Android, tastiera, provider e impostazioni. Non esiste una semantica Autofill universale per token Telegram o chiavi API. Una voce generica con un campo arbitrario può non comparire. L'alternativa per i gestori che riconoscono solo i login è il campo password di una voce Accesso dedicata. Usa identificativi distinti se provi anche il package QA. Per il pulsante Credential Manager includi AndroidX Credentials e passa il contesto dell'Activity che ospita la vista. Non sono usati Accessibility Service, lettura degli appunti o API private. Anche un altro provider Autofill compatibile può riempire il campo.

## Storage

Per Android ogni valore viene cifrato separatamente con AES-GCM e IV casuale. Il nome del campo è vincolato come dato autenticato. La chiave a 256 bit rimane in Android Keystore. Le preferenze private conservano i valori cifrati. Il cursore di sincronizzazione Calendar è cifrato prima di entrare in Room. I token OAuth Android sono ottenuti da Google Identity Services e restano in memoria solo durante la sincronizzazione. La chiave del dispositivo non richiede biometria a ogni lettura perché il servizio deve funzionare dopo lo sblocco anche a schermo spento.

Su Fedora il portachiavi può conservare il riferimento autorizzato al lettore oppure, in modalità autonoma, il valore importato tramite la CLI ufficiale. Il token di rinnovo è ottenuto dal flusso OAuth e salvato nello stesso portachiavi. Anche il cursore Calendar del companion resta nel portachiavi. SQLite ne conserva solo il digest, così un aggiornamento interrotto forza una nuova lettura completa. Il database contiene dati personali in uno spazio privato e richiede la protezione del disco e dei backup. Il relay salva soltanto digest ad alta entropia per la verifica dei client.

## Lettore 1Password su Fedora

Il contratto v1 usa l'eseguibile utente `~/.local/bin/op-runtime-read` e riferimenti `NOME/CAMPO`. Configura un lettore in sola lettura per il vault dedicato al progetto e all'host. La mappa dei riferimenti, i profili, il token del lettore e le chiavi di firma restano fuori dal repository. Non collegare un account di servizio al vault personale. Concedi solo i campi necessari alla singola operazione.

Il comando `sveglia provision device_token` chiede il riferimento. Alla prima configurazione convalida la selezione, poi conserva nel portachiavi il solo riferimento. Per l'uso effettivo il client invoca il lettore con argomenti distinti, ambiente minimo, canali separati e timeout di 45 secondi. Attende l'uscita positiva e accetta solo una mappa JSON piatta con i nomi richiesti. Rifiuta campi estranei, vuoti o duplicati. In caso di errore non ripiega su altri gestori, non cambia la selezione e non stampa i valori. Il portachiavi custodisce direttamente i cursori e il token di rinnovo ottenuti da Google.

Il progetto funziona anche senza questo lettore. Nelle installazioni autonome, scegliendo esplicitamente un riferimento `op://...` con la CLI ufficiale, il programma esegue una sola importazione e consegna il valore direttamente a Secret Service. Dopo una rotazione occorre ripetere l'importazione. Nessuna installazione di 1Password è richiesta per le sole sveglie locali.

## Prove

Il test JVM controlla tipo, mascheramento, suggerimento, esclusione dal salvataggio di stato e inserimento di un valore sintetico tramite `AutofillValue`. La suite `DeviceChecks` usa il vero Android Keystore soltanto quando avviata su dispositivo e controlla le semantiche Compose. L'effettiva integrazione con 1Password richiede una verifica manuale su un dispositivo con il provider configurato. La presenza del provider non dimostra l'inserimento.

Fonti ufficiali · [Android Autofill per Compose](https://developer.android.com/develop/ui/compose/text/autofill) · [Android Keystore](https://developer.android.com/privacy-and-security/keystore) · [Compilazione con 1Password su Android](https://support.1password.com/android-autofill/).
