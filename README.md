# Luma Gallery

Galleria Android in italiano con classificazione delle foto, OCR, rilevamento di volti e scontorno di persone eseguiti sul telefono. I modelli ML Kit sono inclusi nell’APK e il manifest dell’app esclude il permesso Internet.

## Uso

- Alla prima apertura, concedi l’accesso alle foto e ai video. Android permette anche di autorizzare solo alcuni elementi.
- La barra di ricerca confronta descrizioni in linguaggio naturale con le foto e con un massimo di tre fotogrammi dei video. Puoi cercare «un cane nero sulla neve», «una tazza bianca sul piattino», «persone» o «foto di ieri». Sono disponibili anche OCR, ricerca per nome e filtri per data.
- La prima ricerca prepara il modello e analizza i file accessibili in primo piano. I risultati arrivano progressivamente. L’indice visuale resta memorizzato per le ricerche successive.
- Per estrarre il testo di una singola foto, aprila e tocca **Analisi IA**.
- **Modalità ricalco**: apri un disegno e tocca **✎ Ricalco** in alto a destra, prima del menu ⋯. La luminosità va al massimo, lo schermo resta acceso e il disegno si blocca (niente swipe, zoom, rotazione o tasto Indietro; restano nascosti gli altri comandi). Per uscire tocca lo stesso pulsante **3 volte**: il pulsante mostra il conteggio `✎ 1/3`, `✎ 2/3` e al terzo tocco luminosità e comandi tornano normali.
- In **Comandi**, prova «trova foto di cani», «seleziona screenshot» o «condividi video». Le operazioni sui file richiedono un’azione esplicita dopo la selezione.
- Tieni premuta una miniatura per selezionare più file. Dal menu **Azioni** puoi condividere, aggiungere ai preferiti, copiare, spostare o cestinare. Il menu del singolo file include anche rinomina e dettagli.
- **Trova duplicati esatti** verifica il contenuto con SHA-256. **Cerca foto simili**, nel menu della singola foto, confronta l’aspetto delle immagini già indicizzate. La corrispondenza visiva è indicativa.
- L’editor fotografico salva copie in **Luma Edits**. Supporta ritagli centrati, rotazione, specchio, colore, regolazioni, JPEG senza metadati e PNG con sfondo trasparente per le persone rilevate.
- L’editor video esporta una copia MP4 per codec compatibili con Android MediaMuxer. Il taglio veloce parte dal fotogramma chiave precedente al punto scelto. È disponibile l’esportazione senza audio.

## Compilazione

Installa JDK 17 o successivo, Android SDK 35 e Python 3.11 o successivo. I pesi SigLIP 2 non sono nel repository Git: lo script li scarica dalle revisioni fissate verificandone lo SHA-256, e fa lo stesso per i modelli PP-OCRv6 se mancano. L’APK distribuito li include già. Il workflow GitHub Actions **Android APK** scarica i pesi, si assicura che modelli OCR e jar del Gradle wrapper siano committati nel repository, compila e carica l’APK come artifact a ogni push su `main`.

```sh
python3 tools/fetch_semantic_assets.py
```

Apri il progetto in Android Studio oppure esegui:

```sh
./gradlew :app:assembleDebug :app:lintDebug
```

L’APK di debug è in `app/build/outputs/apk/debug/`. La build release usa R8, rimuove le risorse inutilizzate e include le sole librerie ARM64 per contenere la dimensione del download. La firma di rilascio va configurata con una chiave propria.

## Implementazione

Interfaccia Android nativa, MediaStore con richieste di consenso del sistema, miniature su thread dedicati con cache LRU, indice SQLite aggiornato in base alla revisione dei file e distanze tra impronte visive. Per limitare memoria e latenza l’analisi e le anteprime usano immagini ridimensionate. I comandi sono interpretati localmente da regole in italiano. Le categorie di ML Kit sono in inglese e le più comuni hanno sinonimi italiani nella ricerca.

## Ricerca visiva

SigLIP 2 INT8 e ONNX Runtime confrontano le descrizioni con i contenuti sul dispositivo. L’indice salva vettori compressi in SQLite e li riutilizza fino alla modifica del file. Foto e video sono ordinati per pertinenza a meno che l’utente scelga un ordinamento esplicito.

La ricerca visiva verifica anche quanto il risultato assomiglia a contenuti generici prima di mostrarlo. Le ricerche mirate di fatture, ricevute, scontrini e moduli usano il testo OCR e i campi del documento.

Le ricerche documentali ripetono l’OCR a una risoluzione più alta e, quando individuano una zona di carta, possono elaborare un ritaglio. Per gli scontrini stretti o con indizi di cassa, PP-OCRv6 Small esegue una seconda lettura locale. L’indice conserva il testo già estratto e aggiorna separatamente l’esito dell’analisi documentale. I due modelli ONNX PP-OCRv6 sono scaricati dallo script di preparazione alle revisioni fissate, con licenza e riferimenti alla versione in `app/src/main/assets/document_ocr/NOTICE.txt`.
