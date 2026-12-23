# Măsurători locale

Windows 11 x64, NTFS, Intel Core i7-13620H, Microsoft OpenJDK 21.0.13, heap maxim 512 MiB. Seriile comparative și JMH au fost măsurate în 12–13 decembrie 2026, înaintea modificărilor la publicarea manifestelor. Probele din 14 decembrie sunt raportate separat. Surse locale, fără identificator Git. Au rulat și alte sarcini pe PC. Cache-ul sistemului de fișiere a rămas activ. Valorile descriu acest mediu.

## Scenariul de 100 MiB

Seed 20261210. Un binar aleator de 104.857.600 B, 100 de fișiere text UTF-8, un fișier gol și un director gol. Fiecare configurație are o încălzire (run 0) și cinci măsurători. Pentru doi lucrători, fiecare repetiție include prima copie, o versiune identică, o modificare de 8 B la mijloc și inserarea unui octet la început. Profilurile folosesc aceeași criptare și aceeași politică Zstandard. Pentru unul și patru lucrători se compară prima copie CDC.

Fiecare dintre cele 60 de rânduri din [rezultatele brute](docs/evidence/100m.csv) a trecut comparația întregului arbore cu hashurile calculate independent, restaurarea celor 100 de fișiere selectate și verificarea motorului. Cele 10 încălziri sunt excluse din tabel. Timpurile sunt mediane în secunde. Debitul folosește octeții citiți împărțiți la durata backupului, cu intervalul minim–maxim în paranteze. Copierea brută măsoară transferul fișierelor. Backupul include calcularea hashurilor, stocarea criptată și verificarea înainte de commit. Scenariul de laborator folosește staging în memorie și exclude H2 și HTTP.

| Profil | Lucrători | Versiune | Blocuri noi | Copie brută | Backup | Restaurare | Selecție 100 | Verificare | MiB/s |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| FIXED | 2 | inițial | 500 | 0,08 | 7,76 | 0,83 | 0,19 | 0,69 | 12,90 (8,91–13,50) |
| FIXED | 2 | identic | 0 | 0,08 | 1,94 | 0,90 | 0,18 | 0,72 | 51,75 (42,41–61,71) |
| FIXED | 2 | editare | 1 | 0,09 | 1,74 | 0,81 | 0,18 | 0,72 | 57,42 (52,14–59,87) |
| FIXED | 2 | inserție | 401 | 0,09 | 7,57 | 0,81 | 0,20 | 0,75 | 13,23 (7,11–13,38) |
| CDC | 1 | inițial | 400 | 0,08 | 7,63 | 0,71 | 0,18 | 0,61 | 13,13 (13,01–14,27) |
| CDC | 2 | inițial | 400 | 0,10 | 6,05 | 0,73 | 0,18 | 0,56 | 16,55 (7,97–18,81) |
| CDC | 2 | identic | 0 | 0,10 | 1,62 | 0,77 | 0,19 | 0,60 | 61,94 (60,13–67,64) |
| CDC | 2 | editare | 1 | 0,08 | 1,63 | 0,78 | 0,20 | 0,58 | 61,62 (54,20–66,21) |
| CDC | 2 | inserție | 1 | 0,08 | 1,62 | 0,73 | 0,17 | 0,59 | 61,77 (53,48–66,12) |
| CDC | 4 | inițial | 400 | 0,09 | 6,19 | 0,72 | 0,19 | 0,60 | 16,17 (13,36–17,14) |

La inserție, CDC a reutilizat 104.873.002 din 105.009.921 B. FIXED a reutilizat 152.320 B. Versiunile identice au scris zero blocuri noi. Timpul CPU pentru fiecare backup este în coloana cpuBackupSec.

## Scenariul de 1 GiB

Am repetat protocolul pentru 1.073.741.824 B de date binare aleatoare, plus 152.320 B de fișiere text. Toate cele 60 de restaurări integrale și cele 60 de selecții de câte 100 de fișiere au trecut verificarea. Tabelul exclude încălzirea fiecărei configurații. Timpii sunt exprimați în secunde, iar ultima coloană prezintă mediana și intervalul observat. [Rezultate pe 1 GiB](docs/evidence/1g-series.csv)

| Profil | Lucrători | Versiune | Blocuri noi | Copie brută | Backup | Restaurare | Selecție 100 | Verificare | MiB/s |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| FIXED | 2 | inițial | 4196 | 7,61 | 53,84 | 2,66 | 0,04 | 2,38 | 19,02 (18,82–19,23) |
| FIXED | 2 | identic | 0 | 9,29 | 6,78 | 2,65 | 0,04 | 2,38 | 151,11 (108,97–151,48) |
| FIXED | 2 | editare | 1 | 2,02 | 6,78 | 5,90 | 0,04 | 2,37 | 151,07 (150,76–151,72) |
| FIXED | 2 | inserție | 4097 | 8,03 | 53,99 | 5,81 | 0,04 | 2,36 | 18,97 (18,96–19,26) |
| CDC | 1 | inițial | 3317 | 8,49 | 44,40 | 6,04 | 0,04 | 2,24 | 23,07 (22,79–23,18) |
| CDC | 2 | inițial | 3317 | 10,17 | 44,95 | 5,80 | 0,04 | 2,25 | 22,78 (22,70–23,17) |
| CDC | 2 | identic | 0 | 5,53 | 6,96 | 2,54 | 0,04 | 2,27 | 147,24 (146,42–148,36) |
| CDC | 2 | editare | 1 | 7,17 | 6,95 | 2,54 | 0,04 | 2,25 | 147,28 (122,58–148,63) |
| CDC | 2 | inserție | 1 | 8,09 | 6,98 | 2,52 | 0,04 | 2,25 | 146,79 (109,12–147,26) |
| CDC | 4 | inițial | 3317 | 11,13 | 44,14 | 5,55 | 0,04 | 2,24 | 23,20 (21,64–23,76) |

La inserția de un octet, CDC a reutilizat 1.073.757.226 B și a scris un singur bloc. FIXED a reutilizat 152.320 B și a scris 4.097 de blocuri. Pe cele cinci repetări, durata mediană de backup la inserție a fost 6,98 s cu CDC și 53,99 s cu FIXED. Aceste măsurători folosesc datele generate pentru test. Un fișier deja comprimat sau o rescriere extinsă pot avea un profil de reutilizare diferit.

Sub limita de 512 MiB heap, maximul eșantionat în timpul backupului a fost 305,05 MiB heap și 433,05 MiB memorie rezidentă a procesului. [Seria completă](docs/evidence/1g-series.csv) a rulat pe volumul proiectului. Rezultatele depind de disc și de memoria cache a sistemului.

## Memorie și concurență

Pentru a măsura resursele independent de versiunile incrementale, am reluat backupul inițial CDC de 100 MiB cu 1, 2 și 4 lucrători. Seria include o încălzire și cinci măsurători per configurație. Toate cele 18 restaurări au trecut comparația de hash. Tabelul arată medianele după încălzire. Heap-ul JVM și working set-ul procesului Windows au fost citite la intervale de 25 ms pe durata backupului, inclusiv înainte și după operație. Vârfurile dintre eșantioane pot fi mai mari. Aceeași JVM a procesat configurațiile succesive. [Rezultate cu memorie și CPU](docs/evidence/workers.csv)

| Lucrători | Backup (s) | CPU (s) | MiB/s | Vârf heap (MiB) | Vârf rezident (MiB) |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 6,82 | 0,58 | 14,69 | 290,07 | 380,23 |
| 2 | 5,31 | 0,69 | 18,84 | 302,16 | 390,53 |
| 4 | 5,37 | 0,52 | 18,65 | 315,11 | 406,71 |

## Microbenchmark

JMH 1.37, un fork, un fir, o încălzire de o secundă și cinci iterații a câte o secundă pe un flux de 1 MiB, seed 27. FIXED a avut mediana 1.135,13 operații/s (1.131,61–1.458,79), CDC 851,53 operații/s (822,11–858,39). Acest test măsoară fragmentarea și alocarea bufferelor. [Date JMH](docs/evidence/jmh.json)

## Verificare după actualizarea motorului, 14 decembrie 2026

[Două probe CDC](docs/evidence/engine-smoke-2026-12-14.csv) cu câte doi lucrători au verificat prima copie, restaurarea integrală, selecția de 100 de fișiere și integritatea datelor. Fiecare lot a rulat o singură dată în timp ce se executau și alte teste. Aceste durate descriu probele de regresie și sunt excluse din medianele seriilor comparative.

| Binar generat | Blocuri noi | Backup | Restaurare integrală | Selecție 100 | Verificare | Comparații |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 100 MiB | 400 | 20,6022 s | 1,5738 s | 0,3414 s | 0,8348 s | OK |
| 1 GiB | 3.317 | 94,4366 s | 10,2640 s | 0,1762 s | 4,8562 s | OK |

## Reproducere după compilare

Rulează comenzile din rădăcina proiectului după [compilarea Maven](README.md). Valorile de mai sus provin din măsurătorile locale ale motorului. Seria completă de performanță se rulează separat de testele Java de rutină.

```text
java -Xmx512m -jar backup-bench/target/bench.jar -rf json -rff jmh.json
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 100 5
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 100 5 workers
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 100 1 smoke
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 1024 1 smoke
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 1024 5
```

Testul de crash pornește zece JVM-uri în EngineTest.crashBeforeAndAfterPublication. Fiecare se oprește prin Runtime.halt la un punct de scriere sau ștergere. Procesul părinte redeschide depozitul și verifică prin citire și restaurare toate manifestele comise. Cazurile de întrerupere acoperă temporarul, verificarea, redenumirea și sincronizarea directorului pentru bloc și manifest, precum și momentele dinainte și după ștergerea unui bloc orfan.

După întreruperea curățării înainte de prima ștergere, au rămas 687 B orfani. În cazul opririi după prima ștergere au rămas 458 B. Reluarea a adus ambele cazuri la zero octeți orfani, cu toate cele trei versiuni comise restaurate și verificate. [Măsurători la cele zece întreruperi](docs/evidence/crash-recovery.csv)
