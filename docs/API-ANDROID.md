# API Android v1

Alarms Everywhere espone un `ContentProvider` locale. Il client non ha bisogno di Internet, di un evento Google o di una libreria privata. Il modulo [sample](../sample/src/main/java/org/example/alarmclient/) è un'app separata che puoi compilare con `./gradlew :sample:assembleDebug`.

## Visibilità e consenso

Aggiungi il seguente blocco sotto `<manifest>` nell'app chiamante.

```xml
<queries>
    <package android:name="io.github.gernalix.sveglia" />
    <provider android:authorities="io.github.gernalix.sveglia.api" />
</queries>
```

Copia [AlarmClient.kt](../sample/src/main/java/org/example/alarmclient/AlarmClient.kt) aggiornando il package. Avvia la schermata di consenso da una Activity con un risultato. Android fornisce l'identità di chi chiama. Un semplice `startActivity` privo di chiamante verificabile non concede accesso.

```kotlin
private val client by lazy { AlarmClient(this) }
private val access = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
) { result ->
    if (result.resultCode == Activity.RESULT_OK) {
        // L'utente ha scelto uno o più permessi. Verifica lo stato di ogni chiamata.
    }
}

fun richiediAccesso() = access.launch(client.authorization())
```

La schermata presenta nome, package, impronta di firma e tre autorizzazioni indipendenti. La gestione copre creazione futura, aggiornamento e cancellazione. L'avvio immediato e l'arresto richiedono ciascuno il proprio consenso. Lo stato è consultabile se resta almeno un'autorizzazione. Da **Dispositivi → App autorizzate** puoi revocarle anche singolarmente.

Il provider verifica UID Binder, package e impronta SHA-256 dei certificati di firma a ogni operazione. Rifiuta UID condivisi e firme diverse. L'identità non viene letta dagli extra. Una rotazione della firma richiede un nuovo consenso. L'identificativo è separato per applicazione e firma. Un'app non può indirizzare una sveglia manuale o creata da un altro chiamante.

Per il collaudo con pacchetti paralleli usa la [procedura della coppia QA](COLLAUDO.md#chiamate-da-unaltra-app-android). Il client di prova e il provider conservano UID separati. La variante QA indirizza l'autorità `io.github.gernalix.sveglia.qa.api` e la stessa classe di consenso dell'app principale, nel package QA. Per un'integrazione normale lascia il valore predefinito del parametro `isolatedQa`.

## Operazioni

Usa `ContentResolver.call` in un thread di lavoro. URI `content://io.github.gernalix.sveglia.api/v1`. Il metodo è `v1.` seguito dall'azione. L'argomento è una chiave stabile della richiesta, composta da 1–80 lettere ASCII, cifre, punti, trattini o underscore. Salvala nel client prima della prima chiamata. Usa una nuova chiave per un allarme diverso. Ripetere una creazione con una chiave già attiva consulta l'allarme esistente. Dopo una cancellazione puoi riutilizzare la chiave, ma le chiavi di allarmi scattati identificano lo storico.

| Azione | Valori nel Bundle | Effetto |
| --- | --- | --- |
| `create` | `at: Long`, titolo facoltativo | Programma su questo telefono, almeno 5 secondi nel futuro |
| `fire` | titolo facoltativo | Richiede l'attivazione immediata tramite una sveglia esatta |
| `update` | nuovo `at` e opzioni da aggiornare | Cambia la propria sveglia futura |
| `status` | nessuno | Restituisce stato e timestamp disponibili |
| `cancel` | nessuno | Cancella la propria programmazione futura |
| `stop` | nessuno | Ferma la propria sveglia in corso |

Gli orari sono millisecondi Unix UTC. Opzioni ammesse per creazione e modifica: `title` (1–180 caratteri), `volume` (1–100), `vibrate` (booleano), `sound` (`system`, `pulse`, `steady`). Il servizio non esegue script, URL di suoni o intent forniti dal chiamante.

```kotlin
// Esempio in una Activity con lifecycle-runtime-ktx
lifecycleScope.launch(Dispatchers.IO) {
    val id = "sessione-42"
    val futura = System.currentTimeMillis() + 30 * 60_000L
    val creata = client.call("create", id, "Fine sessione", futura)
    if (creata.getString("state") == "scheduled") {
        client.call("update", id, at = futura + 5 * 60_000L)
        val ora = client.call("status", id).getLong("at")
        if (ora > 0) client.call("cancel", id)
    }
}
```

```kotlin
// Richieste distinte, da inviare nel punto in cui si verifica la condizione
suspend fun avvisa(client: AlarmClient, tag: String, sessione: String) =
    withContext(Dispatchers.IO) {
        if (tag == "visita medica") client.call("fire", sessione, "Visita medica")
    }

suspend fun arresta(client: AlarmClient, sessione: String) =
    withContext(Dispatchers.IO) { client.call("stop", sessione) }
```

Lo stesso modello vale per check-in, superamento di una durata o altre condizioni determinate dal client. Il nome dell'app chiamante nell'archivio è il suo package, verificabile e indipendente dall'etichetta.

Ogni risposta contiene `v = 1` e `state`. Valori operativi: `scheduled`, `pending`, `ringing`, `stopped`, `cancelled`, `disabled`, `finished`, `missed`, `failed`. Possibili rifiuti: `denied`, `not_found`, `exact_alarm_required`, `invalid`. Una disattivazione eseguita dalla persona nell’Agenda restituisce `disabled`. Il client non può annullarla con un aggiornamento. I campi `at`, `started` e `stopped` sono opzionali. Una risposta `scheduled` attesta l'accettazione della programmazione da Android, senza provare l'emissione fisica del suono. Intercetta gli errori di risoluzione e IPC quando l'app è assente o non disponibile.

## Verifica riproducibile

1. Installa entrambi gli APK generati dallo stesso run su un dispositivo fisico autorizzato. Apri Alarms Everywhere e concedi le sveglie esatte.
2. In **Client di prova** tenta la creazione senza permessi. Attendi `denied`.
3. Concedi solo gestione. Programma, consulta, sposta, consulta e cancella. L'avvio immediato deve essere negato.
4. Concedi avvio e arresto. In una finestra di prova concordata fai suonare, leggi lo stato e arresta. Verifica origine e tempi nello storico.
5. Revoca l'accesso, ripeti la consultazione e verifica il rifiuto.
