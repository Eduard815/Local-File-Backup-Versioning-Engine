# Local File Backup & Versioning Engine

Motor Java pentru backup incremental și restaurare verificată. Aplicația Spring Boot pornește din codul sursă, cu o interfață locală în browser.

## Descrierea produsului și utilizatorul

Problema: copiile manuale sau arhivele succesive consumă spațiu, nu oferă un istoric verificabil și sunt dificil de restaurat selectiv. Utilizatorul dorește să revină la o versiune anterioară a unui document, proiect sau director fără a duplica toate datele.

### Fluxul utilizatorului

- Pornești aplicația cu Java 21, deschizi adresa locală și introduci codul unic din consolă. Alegi un director de test gol pentru depozit și stabilești separat parola acestuia.

- Configurează un plan de backup cu un director sursă, reguli de excludere, interval de rulare și politică de retenție. Pornește manual primul backup.

- Vizualizează progresul, erorile, cantitatea de date citită, blocurile reutilizate și spațiul ocupat. Modifică fișierele și creează alte snapshoturi.

- Navighează istoricul, compară două versiuni după căi și hashuri, selectează un fișier sau un subdirector și îl restaurează într-o destinație nouă.

- Rulează verificarea integrală a depozitului; previzualizează expirarea snapshoturilor și curățarea blocurilor nereferențiate, apoi confirmă.

- Dacă baza H2 este pierdută, importă vault-ul existent cu parola sa și reconstruiește catalogul snapshoturilor.

### Diferențiere și independență

Restic și Borg sunt exemple de produse mature care rezolvă o problemă similară. Proiectul nu încearcă să le depășească și nu le folosește ca motor, CLI sau backend. Implementăm scanarea, chunking-ul, depozitul de blocuri, manifestele, restaurarea, validarea și GC. Bibliotecile oferă doar primitive: Java NIO, algoritmi criptografici standard, compresie Zstandard și persistență H2.

### Ce nu este

Nu este sincronizare bidirecțională, recuperare a fișierelor șterse înainte de primul backup, imagine completă de disc, backup VSS, backup tranzacțional al bazelor de date active, protecție anti-ransomware sau soluție enterprise certificată. Aplicația rulează local, fără servicii cloud sau broker de mesaje.

## Cerințe funcționale și limite

| ID / etapă | Funcționalitate și criteriu minim |
| --- | --- |
| F01 · M1 | Vault nou (import și rebuild în M3); parolă; formate versionate; identificare unică; refuz destinație nesigură. |
| F02 · M1 | Plan: o rădăcină locală, excluderi relative, backup manual, scanare fără urmărirea symlinkurilor. |
| F03 · M1 | Chunking fix de referință, SHA-256, deduplicare, stocare, manifest complet; fișiere goale și directoare goale. |
| F04 · M2 | Content-defined chunking; snapshoturi incrementale; compresie; restaurare verificată integral sau selectivă. |
| F05 · M2 | Istoric, diff de snapshoturi, browse paginat, progres, anulare, raport de erori, backup incomplet vizibil. |
| F06 · M3 | Crash recovery; catalog refăcut din manifeste; testarea închiderii forțate; verificare completă cu Spring Batch. |
| F07 · M3 | Retenție și garbage collection cu dry-run, confirmare, mark-and-sweep, reluare sigură. |
| F08 · M4 | Backupuri periodice, WatchService ca indiciu de schimbare, coalescing, limitarea resurselor, interfață completă. |
| F09 · M4 | Securitate locală Spring Security, autentificare, audit, teste negative, protecție a conținutului. |
| F10 · M5 | Proiect reproductibil din surse, teste, benchmarkuri documentate și demonstrație locală. |

### Contractul v1.0

Un utilizator OS, un proces activ, un vault per instanță și mai multe planuri cu surse distincte (fără suprapuneri). Fișiere regulate, directoare, căi Unicode și mtime dacă platforma suportă. Backupul include toate fișierele accesibile din domeniul configurat; excluderile sunt deliberate, vizibile. ACL, permisiuni POSIX, hardlinkuri ca relații, sparse files, alternate data streams, symlinkuri și fișiere speciale nu sunt păstrate ca atare; hardlinkurile obișnuite sunt salvate drept conținut de fișier separat.

Formatul persistent v1 folosește criptare de la primul backup. Etapa finală verifică proiectul din surse, cu teste automate, măsurători reproductibile și o demonstrație locală.

## Stack și responsabilități

| Tehnologie | Utilizare concretă |
| --- | --- |
| Java 21 LTS | Motor, NIO.2, FileChannel, hashing, concurență limitată, I/O streaming; API-uri standard. |
| Spring Boot / Maven | Aplicație modulară, dependency injection, configurare, REST, build reproductibil cu Maven Wrapper. |
| Spring Data JPA și JDBC | Hibernate gestionează planurile cu @Version. JdbcTemplate lucrează cu indexurile, operațiile, auditul și loturile de date. |
| H2 embedded file mode + Flyway | Catalog local și stare operațională; migrații explicite; fără server DB; H2 nu este sursa autoritativă a backupului. |
| Spring Security + Validation | Sesiune locală, CSRF, validare request și autorizarea operațiunilor. |
| Spring Scheduling + SSE | Planificare, progres unidirecțional în browser; fără WebSocket inutil. |
| Spring Batch | Verificarea masivă a blocurilor, checkpointuri și reluare controlată; nu orchestrează backupul. |
| Java JCA/JCE + Bouncy Castle | AES-GCM, SHA-256, HMAC, SecureRandom; HKDF prin bibliotecă, PBKDF2 prin JCA. |
| zstd-jni | Compresie pe blocuri cu limite; păstrează datele brute dacă nu se comprimă avantajos. |
| React + TypeScript + Vite | UI compilat static, servit de Spring Boot; fără server Node la rulare. |
| JUnit 5, Playwright, JMH | Teste pe sistemul de fișiere, H2 și browser. JMH măsoară fragmentarea separat. |
| Actuator, Micrometer, GitHub Actions | Metrici locale și verificări automate din surse pe Windows și Ubuntu. |

### Ce eliminăm și de ce

Motorul rulează într-un singur proces. H2 păstrează catalogul local, iar testele folosesc directoare temporare. Java 21 și Maven Wrapper sunt suficiente pentru testarea motorului. Node.js și npm construiesc interfața. Aplicația rulează fără servicii externe.

## Arhitectură și structură de cod

```text
Browser localhost (React build inclus în JAR)
         | REST + SSE, aceeași origine
Spring Boot: api / security / plans / jobs / scheduler
         | porturi Java, apeluri locale
backup-core: scan -> chunk -> digest -> compress -> encrypt
         |                               |
H2: index / job / audit         Vault: blocuri + manifeste
         ^                               |
         +--------- rebuild catalog -----+
Restore / Verify / Retention / GC folosesc același vault
```

### Module Maven și contracte

```text
local-backup-engine/
  backup-core/       domain, scan, chunk, store, crypto, manifest,
                     backup, restore, verify, retention
  backup-app/        api, security, jobs, persistence, batch, config
  backup-bench/      JMH, comparații FIXED și CDC, memorie
  web/               React, TypeScript, Vite, Playwright
  .github/workflows/ verificare pe Windows și Ubuntu
  docs/              format, decizii, recuperare, rezultate
  lab/               Demo.java pentru date sintetice
  pom.xml  mvnw  mvnw.cmd  README.md  SPEC.md  TEST_MATRIX.md
```

| Port Java | Contract |
| --- | --- |
| Chunker | chunk(InputStream, Sink) emite blocurile în ordine, în flux. |
| Vault | put și readVerified scriu și verifică blocurile. Blocurile existente se reutilizează după verificare. |
| Manifest și Vault | commit publică atomic o versiune. read îi autentifică manifestul. |
| Engine.backup | Parcurge sursa și raportează erorile sau excluderile. |
| Engine.restore și verify | Verifică lungimea și SHA-256 fără dependență de Spring. |
| Jobs și Catalog | Coordonează operațiile și reconstruiesc istoricul din manifeste. |

Motorul Java este independent de Spring, JPA și HTTP. Backendul expune operațiile prin controlere separate. Comenzile Java import, check și restore folosesc direct motorul, inclusiv atunci când lipsește catalogul H2.

## Formatul vault-ului și invariante

```text
vault/
  config.json          magic, vault UUID, format, chunker, key envelope
  vault.lock           lock OS, niciodată șters pentru a forța acces
  blobs/ab/cd/<64 hex>.blob   obiecte imuabile
  snapshots/<uuid>.manifest   manifeste criptate, publicate atomic
  staging/<job-id>/    fișiere temporare și manifeste nepublicate
  trash/               manifeste uitate (înainte de prune), metadate GC
```

H2 se află în directorul aplicației, separat de vault. Config-ul vault conține numai parametri publici și cheia master împachetată criptografic; nu conține parola. Un manifest final, valid autentificat și cu numele UUID potrivit, reprezintă un snapshot comis. Nu deducem existența unui snapshot din statusul jobului sau H2.

### Contract de manifest v1

```text
header: formatVersion, vaultId, snapshotId, planId, createdAt,
        sourceLabel, sourceRootHint, scanStart, scanEnd, completeness,
        chunkerVersion, exclusionRules, errorSummary
entries (ordonate determinist după path UTF-8):
  relativePath, kind=FILE|DIR, sizeBytes, modifiedAt, fileSha256,
  chunks=[{id, length}, ...]  // ordine de reconstrucție
errors: relativePath, reasonCode, safeMessage
footer: fileCount, directoryCount, logicalBytes
```

Formatul JSON Lines este un flux UTF-8 în interiorul unui envelope criptat; header, entries, errors, footer au tip distinct. Parse streaming cu limite de dimensiune, linii și adâncime. În v1 plafon manifest plaintext 64 MiB, maxim 100.000 intrări / snapshot; M0 fixează limitele în config. Autentifică manifestul integral înainte de parsare; în v1 folosește buffer bounded de 64 MiB plaintext, eliberat înainte de pornirea workerilor; fără plaintext temporar pe disc.

### Invariante de corectitudine

- Un snapshot comis nu se modifică; fiecare referință are blob prezent și valid la commit. Un fișier are ordinea blocurilor, lungimea totală și SHA-256 corecte.

- Stocarea folosește blocuri imutabile în același vault; niciun GC simultan cu backup, restore sau verify.

- Un manifest corupt nu devine snapshot sănătos; se semnalează separat și blochează operațiile distructive.

- Un catalog pierdut se poate reconstrui doar din config și manifeste; istoricul joburilor și setările locale pot fi pierdute.

## Scanare și algoritmul incremental

### Scanare sigură și consistență

Folosește Files.walkFileTree fără FOLLOW_LINKS, BasicFileAttributes cu NOFOLLOW_LINKS, ordine deterministă a intrărilor. Exclude vault-ul, directorul de date al aplicației și destinațiile de restore; refuză suprapunerea sursă/vault/destinație. Validează root real, containment și identitatea fișierului; refuză linkuri și fișiere speciale. Pe Windows verifică junction/reparse points prin mecanism OS validat în M0, nu doar isSymbolicLink. Dacă nu se pot detecta sigur, acel tip de sursă nu este suportat.

Mod implicit strict: citește fiecare fișier la fiecare backup, compară fileKey, dimensiune și mtime înainte/după și reîncearcă maximum de două ori când se schimbă. Fișierul instabil sau inaccesibil primește eroare, nu o intrare veche. Snapshotul e PARTIAL dacă are erori, dar rămâne restaurabil pentru intrările incluse. Scanarea nu este un snapshot atomic al filesystemului: fișierele pot reprezenta momente diferite, iar modificările care păstrează metadatele pot scăpa verificării. Nu se fac afirmații de consistență pentru aplicații active.

### Chunking fix vs content-defined chunking (CDC)

Baseline: blocuri de 256 KiB. CDC: Gear rolling hash cu tabel de 256 valori deterministe uint64, publicat în formatul v1; min 64 KiB, țintă aproximativă 256 KiB, max 1 MiB. Parametri și tabel fixați per vault. M1 folosește un vault de test cu profil FIXED; M2 creează implicit vault cu profil CDC. Ambele profiluri rămân lizibile; nu schimba profilul unui vault existent. Reinițializează h la fiecare bloc; overflow Java long intenționat modulo 2^64. Boundary independent de dimensiunea bufferului de citire.

```text
h = 0; n = 0
for each unsigned byte x:
    h = (h << 1) + GEAR[x]; append(x); n++
    if n >= MAX or (n >= MIN and (h & MASK) == 0):
        emit(chunk); h = 0; n = 0
if n > 0: emit(lastChunk)
// MASK = (1L << 18) - 1; distribuția se măsoară, nu se garantează.
```

Fișier gol: zero blocuri, SHA-256 al secvenței goale. SHA-256 se calculează în streaming pe întregul fișier. ID de bloc = HMAC-SHA256(K_id, plaintext); reutilizarea se face în același vault. Un bloc deja prezent se autentifică și se verifică înainte de referențiere; dacă este corupt, backupul eșuează în mod sigur, nu îl suprascrie silențios.

CDC păstrează adesea blocuri reutilizabile după inserții sau ștergeri, dar nu promite economie pentru orice fișier. Backup incremental la stocare, nu neapărat la citirea sursei. Fast path bazat doar pe size/mtime rămâne extensie, nu implicit.

## Compresie, criptare și integritate

Model de amenințare: protecție împotriva citirii conținutului vault-ului de către cineva care nu cunoaște parola și detectarea coruperii/modificării obiectelor autentificate. Nu protejează împotriva malware-ului cu acces la contul OS, ștergerii întregului vault, rollbackului unui vault vechi sau pierderii parolei. H2 conține metadate locale (căi, stări) în clar, protejate de permisiunile OS; nu promitem confidențialitate completă a catalogului.

### Chei și envelope

- La creare: SecureRandom generează 32 B master key și salt de 32 B; PBKDF2WithHmacSHA256 (600.000 iterații inițiale, calibrate și fixate în M0) derivă KEK de 32 B. Învelește master key cu AES-256-GCM, nonce aleator 12 B, tag 16 B; AAD include format, vault UUID și parametrii KDF. Limitează KDF și dimensiunea config înainte de derivare.

- HKDF-SHA256 (bibliotecă testată) separă K_id de cheia de obiecte. Pentru fiecare criptare de blob sau manifest: salt aleator nou de 32 B, cheie AES per obiect derivată din master, salt și info = tip + vaultId + objectId, plus nonce aleator 12 B. Nu se reutilizează saltul/nonce-ul la retry.

- Format binar explicit: magic/version/type/id/codec/plainLength/cipherLength/salt/nonce/ciphertext+tag; header-ul canonic este AAD. Validează limitele înainte de alocare. Blob ID și lungime se reverifică după decrypt/decompress; manifest UUID se verifică după autentificare.

- Compresie înainte de criptare: zstd level 3 inițial; păstrează RAW dacă rezultatul nu economisește cel puțin 32 B; decompresia nu poate depăși plainLength și MAX. Un blob este maximum 1 MiB plaintext; manifestul folosește RAW și plafonul separat de 64 MiB.

- Parola nu apare în loguri, argumente CLI, URL sau DB. Unlock în memorie, lock doar după joburi active; clear best-effort pentru byte[]/char[] (JVM nu garantează ștergerea tuturor copiilor). După restart se cere unlock manual. Fără reset de parolă în v1; exportă instrucțiuni de recuperare, nu cheia.

### Teste obligatorii

Round-trip, parolă greșită, AAD modificat, header supradimensionat, bit flip în ciphertext, nonce/salt diferite la două criptări, obiect swap între vault-uri, decompression bomb, SHA-256 al fișierului nepotrivit. Test vector HKDF din RFC 5869; nu implementa AES, PBKDF2, HMAC, HKDF sau compresie de la zero. Un format criptografic propriu este proiect educațional, nu produs auditat; nu se recomandă ca unică soluție pentru date critice.

## Backup, concurență și commit

### Pipeline și controlul resurselor

Depozitul acceptă o operație principală la un moment dat. Un ThreadPoolExecutor are 1–4 lucrători, implicit 2, și o coadă de 16 fișiere. CallerRunsPolicy încetinește scanarea la saturare. Un semafor limitează citirile simultane, inclusiv când firul de scanare execută o sarcină. Fiecare fișier se citește secvențial. Măsoară separat profilurile cu 1, 2 și 4 lucrători.

Rezultatele per fișier se scriu în staging H2 în loturi mici, nu într-o listă RAM nelimitată. Entry incomplet nu intră în manifest. Writerul generează manifestul din staging ordonat. Înainte de commit verifică număr/lungimi și autentificarea bloburilor referențiate; nu ține tranzacție DB deschisă în timpul I/O de fișier.

### Publicarea unui blob

```text
lockStripe(id)
  if exists(finalPath): readVerified(id); return REUSED
  write encrypted object to temp sibling on same filesystem
  FileChannel.force(true); close; verify temp
  move temp -> final with ATOMIC_MOVE; no overwrite under lock
  best-effort force directory if OS supports it
unlockStripe(id)
```

Test de capabilitate atomic move pe vault la inițializare; dacă nu este suportat, refuză crearea vault-ului pe acel filesystem. Nicio mutare copy+delete ca fallback. ATOMIC_MOVE nu garantează singur persistența după pierderea alimentării; verificarea la pornire detectează inconsistențele. Concurență externă asupra vault-ului nu este suportată.

### Commit de snapshot

- Creează jobul și înregistrările temporare. La o eroare de scriere sau anulare înainte de publicare, manifestul rămâne nepublicat. Blocurile fără referințe pot fi identificate la curățare.

- Scrie manifest criptat temporar lângă snapshots, forțează/închide, autentifică integral și publică atomic manifestul final. Acesta este punctul de commit; cancel după acest punct este prea târziu.

- Actualizează catalogul H2 într-o tranzacție și marchează jobul SUCCEEDED sau PARTIAL. Dacă DB cade după commit, startup rebuild găsește manifestul; UI nu raportează FAILED ca și cum snapshotul nu există.

- Anulare cooperativă între fișiere/blocuri. Închide canalele, oprește workerii și curăță doar staging-ul propriu; nu șterge bloburi din calea de backup.

## Persistență, joburi și recuperare după crash

| Tabel H2 | Câmpuri și constrângeri |
| --- | --- |
| backup_plan | id UUID, root, label, rules_json, schedule, enabled, retention, version; root validat. |
| job | id UUID, kind, plan_id, snapshot_id, state, phase, counters, error_code, idem, payload_digest. Perechea (kind, idem) este unică. |
| snapshot_index | id UUID PK, plan_id, created_at UTC, completeness, health, logical_bytes, file_count, manifest_name, format_version. |
| entry_index | snapshot_id + relative_path PK, kind, size, mtime, sha256; index pentru browse; căi limitate. |
| stage_entry | Cheia (job_id, path) identifică intrarea. entry_json păstrează și lista ordonată a blocurilor. |
| verify_input, verify_result, verify_checkpoint | Blocuri distincte, rezultate per bloc și amprenta setului verificat pentru reluare. |
| BATCH_* | Schema standard Spring Batch pentru verificare restartabilă, migrații versionate. |

### Stări și blocare

```text
QUEUED -> RUNNING -> COMMITTING -> SUCCEEDED | PARTIAL
RUNNING -> FAILED | CANCELLED | INTERRUPTED
COMMITTING -> RECOVERING -> SUCCEEDED | PARTIAL | INTERRUPTED
Health snapshot: UNCHECKED | VERIFIED | DAMAGED | UNREADABLE
```

Procesul deține FileLock exclusiv pe vault pentru întreaga sesiune deschisă; al doilea proces refuză accesul. Nu șterge lockfile pentru bypass. Lock intern serializează toate joburile de vault; H2 file mode fără AUTO_SERVER, Flyway, ddl-auto=validate, WRITE_DELAY=0 verificat în M0. Joburile au idempotency key și payload digest; aceeași cheie cu alt payload -> 409.

### Reconciliere la pornire / import

După unlock și lock exclusiv: inspectează config, manifestele finale, autentifică, validează referințe și marchează damaged dacă lipsesc. Reface indexul într-o tranzacție, nu șterge fișierele de backup. Joburile întrerupte înainte de manifest devin INTERRUPTED; reîncercarea creează un run nou și rescanează, reutilizând bloburile deja existente. După commit, reconstituie starea din manifest. Staging abandonat este curățat numai după identificarea jobului și verificarea că nu este activ. Dacă H2 lipsește, creează catalog nou, fără inventarea istoricului joburilor.

## Restaurare, comparare și verificare

### Restore sigur, fără suprascriere implicită

- Alege snapshot, fișiere/subdirector și destinație nouă, inexistentă, în afara surselor și vault-ului. V1 nu face restore in-place. Preview cu număr de fișiere și bytes; refuză coliziuni (case-insensitive pe Windows), căi absolute, segmente .., drive/UNC, nume rezervate, trailing dot/space și linkuri în destinație.

- Validează manifestul și căile înainte de scriere. Creează un staging sibling propriu pe același filesystem cu destinația; verifică din nou containment. Directorul părinte este local și controlat de utilizator; mutarea concurentă ostilă a directorului nu este suportată.

- Pentru fiecare fișier: citește blocurile în ordine, autentifică, decompresie bounded, verifică ID și lungime; scrie streaming, calculează SHA-256 și verifică size/hash final. Aplică mtime best-effort, raportează dacă nu poate. Directorul gol se reconstruiește.

- Publică prin ATOMIC_MOVE directorul staging către un nume nou inexistent după ce toate fișierele selectate sunt verificate. Dacă OS nu suportă atomic move pentru director, refuză acel restore (nu publică rezultate parțiale ca succes). La eșec lasă destinația finală neatinsă; curăță numai staging propriu.

### Comparare de snapshoturi

Merge join pe intrările ordonate după relativePath: ADDED, REMOVED, MODIFIED_CONTENT (SHA diferit), METADATA_ONLY, UNCHANGED. Nu pretinde detectarea rename-urilor (opțional, hash match ambiguu); în snapshot PARTIAL raportează UNKNOWN dacă intrarea lipsește în zona cu eroare. Nu compară bytes nevalidate.

### Verificare integrală (Spring Batch)

Reader paginat pe lista fixată a blocurilor distincte referențiate de snapshoturile selectate. Processor readVerified; writer persistă rezultate idempotent în loturi de 100. A doua fază reconstruiește streaming hashurile fișierelor, fără restore pe disc. JobRepository H2 și checkpoint permit restart al verify doar dacă setul manifestelor și digestul listei sunt identice; altfel pornește verificare nouă. Auto-start Spring Batch dezactivat. După crash starea batch veche se reconciliază controlat, nu se presupune COMPLETED. Un blob invalid marchează toate snapshoturile dependente DAMAGED. Verificarea completă nu înlocuiește un restore testat.

## Retenție, GC și planificare

### Politica de retenție

Default: păstrează ultimele 10 snapshoturi COMPLETE per plan și cel puțin unul complet, dacă există. Opțional daily/weekly: ultimul snapshot complet din fiecare din ultimele 7 zile UTC și 4 săptămâni ISO, reuniune cu ultimele N. Snapshot pinned este exclus din expirare. Snapshoturile PARTIAL se păstrează până la ștergere explicită. Metadatele pin sunt locale H2; la rebuild toate snapshoturile sunt protejate implicit de prune până la revizuirea setărilor. Nu există ștergere automată implicită.

### Mark-and-sweep, două operații distincte

- Dry-run forget: listează snapshoturile eligibile, IDs, explicația regulii și hash al setului curent. User aprobă o singură dată cu token expirat în 10 minute, legat de plan/IDs/digest. Recalculează la execuție; dacă s-a schimbat vault-ul, refuză.

- Forget mută manifestul în trash prin rename atomic (același filesystem); nu șterge imediat blocurile. Trash poate fi restaurat până la prune, dacă toate blocurile există. Un crash lasă setul de manifeste active determinabil din filesystem.

- Dry-run prune: lock exclusiv; autentifică toate manifestele active și marchează ID-urile referențiate în tabel temporar H2, deduplicat. Dacă manifestul e corupt, referință lipsă sau scanare incompletă, abort fără ștergeri. Estimează bytes din dimensiunile fizice; separă staging de bloburi.

- Prune aprobat: recalculează mark set sub același lock; elimină numai obiecte cu nume valid din layout-ul propriu care nu sunt marcate. Nu urmărește linkuri. Toate manifestele trash care vor deveni nerecuperabile apar în preview. Înainte de sweep, invalidează-le prin marker atomic persistent; UI nu mai oferă restore. Dacă se dorește păstrarea unui trash, include referințele lui în mark set. Jurnalizează progresul. La crash, recalculează mark de la zero; idempotent. Nicio ștergere din sursa utilizatorului.

### Planificare și WatchService

Spring Scheduling verifică periodic due_at în UTC; maxim un job activ, coalescing pentru backupuri scadente; nu pornește joburi duplicate la restart. Dacă app e oprită sau vault locked, UI arată MISSED/LOCKED; după unlock permite un catch-up, nu toate rundele pierdute. WatchService este numai hint de schimbări/debounce; OVERFLOW declanșează rescan. Scanările integrale programate sunt autoritatea; nu se promite detectare instantanee sau backup automat când aplicația nu rulează.

## API REST, UI și securitate locală

| Endpoint /api/v1 | Contract |
| --- | --- |
| POST /vault/init · /vault/open | Director validat, password body; init doar director gol; open importă fără a rescrie vault. |
| POST /vault/lock, /vault/unlock | Lock refuzat cât job activ; parole neînregistrate; răspuns safe. |
| GET/POST /plans; PATCH /plans/{id} | CRUD configurații, validare rădăcină, version optimistic; nu șterge backupuri odată cu planul. |
| POST /plans/{id}/backups | Idempotency-Key; 202 + jobId; 409 dacă vault locked / busy. |
| GET /jobs/{id}; POST /jobs/{id}/cancel | Status, phase, counters, safe errors; anulare cooperativă. |
| GET /jobs/{id}/events | SSE, ID crescător per proces; reconnect -> stare curentă REST; fără polling agresiv. |
| GET /snapshots; /snapshots/{id}/entries | Cursor, limit 1–100; filtre; browse numai vault unlocked. |
| GET /snapshots/diff?from=&to= | Rezultate paginate; incomplete / unknown explicit. |
| POST /restores/preview · /restores; POST /verifications | Preview apoi execute restore; verify 202; include snapshotId și destinație explicită. |
| POST /retention/preview, /retention/apply; /gc/preview, /gc/apply | Plan digest, token aprobare, revalidare; toate mutațiile auditabile. |

Interfața comunică prin HTTP pe 127.0.0.1. Spring Security verifică adresa, Host și Origin. Codul unic afișat în consola Java deschide o sesiune HttpOnly, SameSite Strict. Cererile de modificare includ CSRF. API-ul validează datele de intrare și limitează încercările de autentificare. Consola H2 este dezactivată. OpenAPI este disponibil după autentificare la /api/v1/openapi. Motorul verifică separat căile de fișiere.

### Ecrane

Autentificare și deblocare, panou general, planuri, activitate cu progres și anulare, comparație de versiuni, restaurare cu previzualizare, verificare și curățare, setări și audit. Spring Boot servește interfața React inclusă în JAR.

## Laborator, securitate și testare

Testele creează directoare temporare și un catalog H2 separat. Pentru demonstrație, java lab/Demo.java creează un director nou cu fișiere UTF-8, duplicate, un fișier gol, un director gol, un binar și sume SHA-256 calculate înainte de backup. Benchmarkurile generează separat loturile de 100 MiB și 1 GiB. Datele personale rămân în afara tuturor scenariilor.

| Test / caz | Rezultat așteptat |
| --- | --- |
| T01 Chunker | Round-trip exact, boundary invariant la buffer size, min/max respectate (ultimul poate fi mic), golden vectors. |
| T02 Dedup/CDC | Fișiere identice -> aceleași ID-uri, fără blob nou; inserție -> măsoară reuse față de fixed chunking. |
| T03 Restore | Comparație tree + SHA-256 independentă; selecție; fișier gol; destinație existentă respinsă. |
| T04 Crypto | Parolă greșită, blob bit flip, manifest swap, header invalid, ID/size greșit -> fail closed. |
| T05 Filesystem | Acces refuzat, fișier schimbat, symlink/junction, path traversal, case collision, disk-full; fără citire/ștergere în afara scope. |
| T06 Crash | Kill proces după temp, după blob rename, înainte/după manifest commit, înainte de catalog update, în GC; restart și verify/restore. |
| T07 Concurență | 2 fișiere cu același bloc; 2 instanțe vault; 2 cereri duplicate; cancel în curs; limite resurse respectate. |
| T08 Catalog | Șterge doar H2 fixture; import vault; snapshoturi restaurabile; manifest invalid -> damaged și GC blocat. |
| T09 Retenție | Pin, ultimul complet, trash, dry-run stale, referințe partajate; restore după prune, inclusiv kill la jumătate. |
| T10 API / UI | Auth/CSRF/Host/Origin, path invalid, idempotency, SSE reconnect; browser e2e backup → diff → restore → verify. |
| T11 Din surse | Maven Wrapper compilează și testează proiectul. Playwright pornește JAR-ul, restaurează selectiv și verifică SHA-256. |

Testul de recuperare oprește JVM-uri copil în zece puncte și verifică prin restaurare ce a fost publicat. Pentru epuizarea spațiului folosește o eroare de scriere injectată și marchează separat lipsa probei pe un volum fizic plin.

## Benchmarkuri, demo și criterii de performanță

### Experimente reproductibile

| Experiment | Protocol și metrici |
| --- | --- |
| B1 · Dedupe | Dataset 100 MiB, 1 GiB și opțional 5 GiB; snapshot inițial + 3 versiuni: neschimbat, modificare locală, inserție la început. Compară full copy, fixed 256 KiB, CDC. Aceleași fișiere și codec; verifică restaurarea fiecărei versiuni. |
| B2 · Concurență | 1/2/4 workeri, dataset mixt; throughput MiB/s, elapsed, peak heap / RSS, CPU, blocuri scrise, I/O. Nu folosi cache warm/cold fără etichetare. |
| B3 · Restore | Restaurează snapshot complet și 100 fișiere selectate; elapsed, MiB/s și 100% hash matches ca poartă obligatorie. |
| B4 · Crash & GC | 10 fault points/repetări documentate; număr de snapshoturi comise recuperate, bytes orfani înainte/după prune, hash după GC. |
| B5 · JMH | Chunker fix vs CDC pe același byte stream, warmup/forks, throughput; separă microbenchmark de end-to-end. |

Raportează hardware, OS, JVM, heap limit, filesystem, codec, versiune commit, seed, mărime și compoziție dataset, număr rulări. Minim 1 warm-up + 5 rulări per configurație, mediană și min/max (p95 doar cu eșantion suficient). Nu amesteca timing de criptare cu cel al copierii fără explicare; arată atât full copy brut cât și baseline cu aceeași compresie/criptare unde e posibil.

### Metrici corecte

logicalBytes = suma mărimilor intrărilor FILE pentru toate snapshoturile active; physicalBytes = bytes reali ai bloburilor unice referențiate de snapshoturi active + manifestelor active + config (spațiul total al vault-ului, trash și orfanii raportați separat, fără dublă numărare). Saving = 1 − physicalBytes / logicalBytes, N/A dacă zero; poate fi negativ. Dedup reuse = bytes plaintext referențiați din blocuri preexistente / bytes plaintext procesați în run. Throughput = bytes citiți / elapsed, nu date deduplicate. Raportează și timpul verify separat.

Ținte de acceptare: 100% fișiere restaurate identic în fixture; 0 bloburi noi la snapshot neschimbat; CDC mai puțini bytes noi decât fixed la fixture de inserție proiectat; nicio referință comisă pierdută la crash de proces; 1 GiB backup/restore cu -Xmx512m fără OOM pe PC-ul testat. Sunt ținte, nu rezultate garantate.

### Demonstrație locală

Arată două versiuni ale directorului generat de Demo.java, diferența dintre ele și restaurarea raportului inițial. Compară SHA-256 cu cel din fișierul de control. Încheie cu măsurătorile CDC și cu testul de recuperare. Lasă testele automate să simuleze erorile în propriile directoare temporare.

## Etape și criterii de acceptare

| Etapă | Probe | Livrabile și criterii de acceptare |
| --- | --- | --- |
| M0 · Bază | Build | Module Maven, Java 21, Spring Boot, H2, Flyway și React. Verifică blocarea, mutarea atomică, criptarea și Zstandard. |
| M1 · Vertical slice | SHA | Vault encrypted, fixed chunk, SHA/HMAC, scanner, manifest, backup manual + restore minimal, H2 catalog, API auth. Poartă: 2 snapshoturi fixture, nicio pierdere, hash identic, parolă greșită respinsă. |
| M2 · MVP complet | T01–05 | CDC, Zstd, bounded workers, diff, browse, select restore, cancel și UI minimal. Poartă: golden CDC, dedupe, 1 GiB sub buget heap, partial vizibil, T01–T05. |
| M3 · Reliability | T06–09 | Commit recovery, import/rebuild H2, Spring Batch verify, retenție/GC; teste kill reale. Poartă: T06–T09, restore după GC, manifest corupt blochează prune. |
| M4 · API și UI | T10 | Controlere REST, validare, programare, progres SSE, autentificare, audit și recuperare în Java. Verifică reluarea după deblocare. |
| M5 · Portofoliu | T11 | Build curat, scenariu în browser pe JVM, rezultate JMH și comparație FIXED cu CDC. Documentează limitele și pașii de reproducere. |

Etapele arată ce se verifică în cod. Rezultatele efective, platforma și limitările apar în TEST_MATRIX.md. Durata de implementare nu reprezintă un criteriu de acceptare.

### Deciziile de arhitectură

În docs/ADRs.md sunt motivate catalogul regenerabil, publicarea atomică, fragmentarea CDC, derivarea cheilor, restaurarea într-o destinație nouă, concurența limitată, verificarea cu Spring Batch și autentificarea locală.

### Extensii în afara portofoliului actual

Stocarea pe server, gestionarea mai multor depozite, capturile VSS și optimizarea citirii prin metadate au costuri și riscuri distincte. Fiecare ar necesita experimente și teste proprii.

## Rularea din surse și prezentarea în CV

### Pornirea aplicației

```text
# PowerShell, din rădăcina proiectului, cu JDK 21 și Node.js 24
.\mvnw.cmd clean verify
java -Xmx512m -jar backup-app/target/local-backup.jar
# În browser deschide http://127.0.0.1:8787/
# Doar motorul Java, fără interfață sau Node.js
.\mvnw.cmd -pl backup-core test
# Pe Linux folosește bash ./mvnw în locul comenzii Windows
```

În IntelliJ IDEA importă pom.xml din rădăcină și selectează JDK 21. După primul build, pornește dev.localvault.app.Application cu resursele modulului backup-app. Maven compilează interfața prin npm ci și npm run build. Codul de acces apare în consola procesului Java.

### Ce verifică un evaluator

README.md explică arhitectura, pornirea și demonstrația pas cu pas. GitHub Actions definește verificări Java, TypeScript și Playwright pe Windows și Ubuntu. O rulare locală confirmă numai platforma folosită. Păstrează în proiect sursele, testele și măsurătorile utile. Exclude instrumentele locale, rezultatele compilării, înregistrările, jurnalele brute, cataloagele și datele de test.
