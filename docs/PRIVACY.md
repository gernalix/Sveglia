# Alarms Everywhere · Informativa sulla privacy

Aggiornata il 31 dicembre 2026

Puoi creare sveglie manuali senza collegare Google. Se colleghi Calendar, ogni dispositivo usa il proprio consenso per scegliere i calendari, applicare le regole e mantenere le sveglie aggiornate anche tra due connessioni. Il progetto non gestisce un servizio centrale per raccogliere i tuoi eventi.

## Cosa autorizzi

| Permesso Google | Dispositivo | Uso |
| --- | --- | --- |
| `calendar.calendarlist.readonly` | Android e Fedora | Presentare i calendari disponibili, con nome, identificativo, fuso orario e livello di accesso |
| `calendar.events.readonly` | Fedora | Leggere eventi e impostazioni delle sveglie |
| `calendar.events` | Android | Leggere gli eventi e salvare, aggiornare o rimuovere l'associazione di una sveglia nelle proprietà private di un evento o di una serie |

Il permesso di Google per gli eventi si estende ai calendari accessibili all'account. È l'applicazione a limitare la sincronizzazione ai calendari che scegli sul singolo dispositivo. Il permesso di scrittura Android è più ampio della modifica di una singola proprietà. Il client lo usa per aggiornare `extendedProperties.private.svegliaV1` su richiesta. Nei calendari in sola lettura salva le associazioni localmente.

## Dati e conservazione

Google può restituire l'intero evento. Per calcolare gli orari, riconoscere ricorrenze, applicare regole e rilevare modifiche, i client conservano identificativi e revisioni, orari, fuso, titolo, descrizione, luogo, organizzatore, tipo di evento, impostazioni delle sveglie e stato di sincronizzazione. La finestra ordinaria delle occorrenze va da otto giorni prima a sessanta giorni dopo l’aggiornamento completo. Le sveglie e lo storico possono conservare titoli, orari ed esiti anche dopo l'uscita dell'evento dalla finestra.

Il dispositivo conserva l'archivio SQLite localmente per poter suonare offline. Il database può contenere testo personale in chiaro. Proteggi la sessione, il disco e le copie di sicurezza. Le notifiche e la schermata di allarme possono mostrare il titolo. Google gestisce l'autorizzazione Android. Il companion conserva il client e il token di rinnovo nel portachiavi di sistema. Le credenziali inserite per le integrazioni Android sono protette con Android Keystore.

## Dove possono arrivare i dati

I client comunicano con Google tramite HTTPS. Alarms Everywhere usa i dati Google per le funzioni richieste e rispetta la [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), incluse le prescrizioni di utilizzo limitato (*Limited Use*). Il progetto non vende questi dati e non li usa per pubblicità, profilazione commerciale o addestramento di modelli.

Le seguenti integrazioni sono facoltative. Attivale solo se accetti la destinazione e i dati coinvolti.

- Il [relay HTTPS](RELAY.md) che configuri riceve identificativi, regole, associazioni locali, sveglie condivise, richieste di arresto, conferme e telemetria. Il suo gestore può leggere i messaggi, inclusi eventuali titoli e criteri testuali. I messaggi rimangono nel registro fino alla rimozione da parte del gestore.
- Gadgetbridge riceve gli orari e un titolo tecnico per programmare il bracciale. Una sveglia può restare sul bracciale anche dopo la disconnessione.
- Se abiliti Telegram, il bot e la chat configurati ricevono gli avvisi di errore, con riferimenti alla sveglia, dispositivo, operazione, tentativi e stato. Verifica prima chi può leggere la chat.

## Interrompere l’accesso ed eliminare i dati

1. Per rimuovere le copie correnti degli eventi deseleziona i calendari in **Eventi** su Android. Su Fedora esegui `sveglia select` senza numeri mentre l'accesso è valido. Se vuoi anche rimuovere le associazioni scritte su Google, modificale prima dal telefono e verifica l'avvenuta sincronizzazione.
2. Scegli **Sospendi sincronizzazione** nelle impostazioni Android e usa `sveglia logout` su Fedora per rimuovere il token di rinnovo locale. Revoca l'autorizzazione nelle [connessioni dell'account Google](https://myaccount.google.com/connections). La revoca può interessare entrambi i client e lascia intatte le copie locali già scaricate.
3. Per cancellare anche storico e impostazioni, verifica prima le sveglie da conservare. Cancella i dati dell'app Android. Su Fedora segui la [procedura di disinstallazione](FEDORA.md#disinstallazione) e rimuovi l'archivio dedicato e le sole credenziali del programma. La cancellazione completa elimina anche le sveglie indipendenti da Google.
4. Verifica separatamente le copie di sicurezza, le credenziali nel gestore di password, il bracciale, le chat e gli eventuali dati sul relay. Per il relay rivolgiti al gestore del server configurato.

Per domande sulla tua installazione usa il contatto di assistenza indicato nella schermata di consenso Google. Per problemi generali usa le [segnalazioni del progetto](https://github.com/gernalix/Sveglia/issues) evitando dati personali, schermate dell'account, credenziali e registri privati.
