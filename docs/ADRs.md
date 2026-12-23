# Decizii de arhitectură

## ADR-01 · Proces local și catalog regenerabil

Un singur proces Spring servește fișierele React și API-ul. Java NIO și criptografia sunt în backup-core. Aplicația folosește H2 în mod fișier, cu WRITE_DELAY=0, Flyway și Hibernate validate. Spring Data JPA păstrează configurația planurilor. JDBC gestionează indexurile și starea operațiilor. Ștergerea catalogului local pierde configurații, protecții și audit. La import, toate versiunile necunoscute sunt protejate explicit.

## ADR-02 · Publicare

O versiune devine vizibilă prin mutarea atomică a manifestului autentificat în snapshots. Motorul scrie blocul temporar lângă destinația lui și manifestul criptat în `staging/<job-id>` pe același sistem de fișiere. Pentru ambele, execută `force(true)`, închide canalul și autentifică obiectul înainte de publicare. Erorile de scriere pot lăsa blocuri orfane. Previzualizarea GC identifică obiectele recuperabile. Lipsa suportului ATOMIC_MOVE oprește operația.

## ADR-03 · Fragmentare

Profilul implicit CDC folosește Gear cu limite 64 KiB și 1 MiB și mască pe 18 biți. Profilul FIXED de 256 KiB rămâne disponibil prin API și pentru măsurători. Profilul se fixează la creare. Plafonul unui snapshot este 100.000 de intrări și 64 MiB JSON Lines. Pentru o intrare limita este 8 MiB sau 65.000 de blocuri.

## ADR-04 · Chei

PBKDF2-HMAC-SHA256 folosește 600.000 de iterații pentru cheia care protejează cheia master. HKDF-SHA256 din Bouncy Castle separă identificarea și criptarea fiecărui obiect. AES-256-GCM autentifică antetul și payloadul. Compresia Zstandard nivel 3 este păstrată pentru economii de minimum 32 de octeți. Modelul de amenințare este în SECURITY.md.

## ADR-05 · Restaurare

Utilizatorul alege un director nou. Căile relative folosesc reguli portabile, inclusiv numele rezervate pe Windows. Aplicația respinge reparse points prin GetFileAttributes via JNA. Stagingul este un director soră. Publicarea se face atomic după verificarea lungimilor și SHA-256. Părintele destinației trebuie controlat de utilizator pe toată durata operației.

## ADR-06 · Concurență și mentenanță

FileLock acoperă sesiunea deschisă. Jobs serializează operațiile. Executorul are 1–4 lucrători, coadă de 16 și semafor pentru citirile simultane. Stage_entry păstrează inclusiv lista ordonată de blocuri ca JSON, în aceeași înregistrare cu fișierul. Astfel commitul unui fișier în staging este atomic. La recuperare se reconstruiesc indexurile din manifeste. Marcarea GC folosește tabelul H2 regenerabil gc_live. Fiecare confirmare este de unică folosință și expiră în zece minute.

## ADR-07 · Verificare

Spring Batch citește o listă distinctă și ordonată de blocuri în pagini de 100. Un checkpoint include digestul manifestelor și al listei. Același set permite reluarea la următoarea cerere de verificare. A doua fază recalculează hashurile tuturor fișierelor selectate. Procesarea backupului rămâne în motorul Java.

## ADR-08 · Pornire din surse și autentificare locală

Maven Wrapper compilează codul Java și execută npm ci și npm run build pentru resursele React. Aplicația rulează pe JVM din Application.main sau prin java -jar. Motorul se poate testa separat, numai cu JDK 21 și Maven Wrapper. Generatorul din lab/Demo.java folosește exclusiv biblioteca standard Java.

Codul unic din consola Java inițializează o sesiune HttpOnly, SameSite Strict. Parola depozitului este separată. API-ul validează Host, Origin, adresa locală și CSRF. Configurația implicită folosește portul 8787 pe 127.0.0.1.

## ADR-09 · Organizarea API-ului

PlanController, VaultController, JobController, SnapshotController și MaintenanceController separă operațiile după resursa accesată. Security gestionează sesiunea. PlanService validează sursele, regulile de excludere, intervalele și versiunea fiecărui plan. Entitatea Plan folosește @Version pentru a detecta editările concurente. O schimbare bazată pe o versiune veche primește HTTP 409.

Răspunsurile pentru crearea planului, pornirea unei operații, paginare și previzualizarea curățării folosesc tipuri Java explicite. ApiErrors centralizează răspunsurile la erori. Listele citite direct prin JDBC își păstrează numele coloanelor în formatul așteptat de interfață.


## ADR-10 · Reconstrucția catalogului și navigarea

La deblocare, aplicația autentifică pe rând manifestele și verifică prezența blocurilor în afara tranzacției de publicare. Creează noul index în tabelele `pending_*`. Într-o singură tranzacție, înlocuiește indexurile vizibile și actualizează starea operațiilor întrerupte. O eroare în această tranzacție păstrează indexul anterior. Următoarea reconstrucție golește mai întâi tabelele de lucru. Operația necesită spațiu în H2 pentru ambele indexuri în timpul reconstrucției.

`BatchStage` scrie în H2 în loturi de maximum 100 de rânduri. Golește lotul și când datele JSON ating 524.288 de caractere. O înregistrare mai mare se scrie singură. Cheia binară a căii păstrează ordinea UTF-8 a manifestului. Pentru fișiere și diferențe, cursorul opac codifică ultima cheie returnată. Fiecare interogare citește cel mult dimensiunea paginii plus un rând pentru a detecta pagina următoare. Comparația consultă separat căile cu erori pentru a raporta `UNKNOWN`.

La navigare, aplicația calculează SHA-256 pe fluxul de octeți al manifestului criptat și îl compară cu digestul salvat la indexare. O diferență blochează citirea paginii. Restaurarea și verificarea autentifică manifestul direct din depozit.

## ADR-11 · Evenimente pierdute

La `OVERFLOW`, planificatorul aduce la momentul curent scadența viitoare a planului afectat și o salvează în H2. Dacă există deja o scanare scadentă, păstrează termenul ei. La primul ciclu cu depozitul deblocat și coada liberă, lansează o singură scanare completă. Evenimentele obișnuite se consemnează în audit și păstrează intervalul ales.
