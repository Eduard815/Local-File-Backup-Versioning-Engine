# Format Local Vault v1

Toate numerele binare sunt big-endian. Fișierele finale folosesc scriere temporară, force, verificare și mutare atomică în același filesystem. Configurația JSON de maximum 8 KiB are magic LOCALVAULT, version 1, id UUID, profile CDC sau FIXED, iterations 600000, salt (32 octeți), nonce (12) și wrapped (48). Câmpurile binare JSON folosesc Base64. AAD pentru cheia master este șirul UTF-8 magic/version/id/profile/iterations/saltBase64. Cheia master de 32 octeți este generată cu SecureRandom.

- vault.lock identifică blocarea exclusivă pe sesiune.
- blobs/ab/cd/abcdef….blob folosește 64 de cifre hexazecimale minuscule. Numele derivă din HMAC-SHA256 pe conținutul necomprimat. Cheia pentru HMAC derivă prin HKDF-SHA256 cu info egal cu id/UUID și salt implicit.
- `staging/<job-id>/<snapshot-id>.manifest.tmp` păstrează manifestul criptat numai până la publicare. Blocurile folosesc fișiere temporare lângă destinația finală.
- snapshots/UUID.manifest conține JSON Lines UTF-8 cu câmpurile type și value. Rândurile sunt header, entry, error, footer. Intrările sunt în ordinea lexicografică a octeților UTF-8. Fiecare entry are cale, tip, mărime, mtime în milisecunde, SHA-256 și blocurile ordonate. O versiune cu erori primește starea PARTIAL. Câmpul `errorSummary` din antet indică numărul de erori pentru fiecare `reasonCode`. La o versiune completă, valoarea este `{}`. La citire, motorul verifică totalurile pe baza înregistrărilor `error`.
- trash/UUID.manifest permite recuperarea înainte de curățare. Sufixul .pruned invalidează recuperarea înainte de prima ștergere. Intrările inițiale ale fișierelor se păstrează în H2 pe durata operației.

### Compatibilitate

Primele manifeste v1 nu conțin `errorSummary`. După autentificare, cititorul actual calculează sumarul în memorie și păstrează fișierul original. O valoare explicită `null` sau un sumar care nu corespunde erorilor invalidează manifestul. Pentru versiunile nou create folosește cititorul actual.

## Antet autentificat

| Câmp | Lungime în octeți | Valoare |
| --- | ---: | --- |
| Magic | 4 | 4c564531 |
| Versiune, tip | 1 + 1 | 1, apoi 1 pentru bloc sau 2 pentru manifest |
| ID ASCII | 64 sau 36 | HMAC hex sau UUID canonic |
| Codec | 1 | 0 RAW, 1 Zstd nivel 3 |
| Lungime originală, lungime criptată | 4 + 4 | A doua include tagul |
| Salt, nonce | 32 + 12 | Aleatoare pentru fiecare scriere |
| Payload AES-256-GCM | variabil | Conținut și tag de 16 octeți |

HKDF-SHA256 primește cheia master, saltul obiectului și info UTF-8 de forma blob/UUID/ID sau manifest/UUID/ID. AAD cuprinde toate câmpurile anterioare payloadului. Limita decomprimată este 1 MiB pe bloc. Manifestul RAW are maximum 64 MiB, 100.000 de intrări și 8 MiB pe linie. Citirea validează UUID-ul, structura, lungimile, tipurile și totalurile.

## Gear

Tabelul are 256 de valori unsigned pe 64 de biți. Pornind din starea 0x4c564531, fiecare pas adaugă 0x9e3779b97f4a7c15 și aplică mixerul SplitMix64 din Chunker.java. Aritmetica este modulo 2^64. Pentru fiecare octet x se calculează h = (h << 1) + GEAR[x]. Blocul se încheie la 1 MiB sau începând de la 64 KiB când cei 18 biți inferiori sunt zero. Următorul bloc începe cu h = 0. Tabelul publicat se află în gear-v1.txt. Vectorul de regresie apare în EngineTest.
