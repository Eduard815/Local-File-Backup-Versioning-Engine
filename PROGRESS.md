# Validarea proiectului Java

## Validare din surse, 14 decembrie 2026

Două compilări Maven Wrapper 3.9.11 în directoare noi pe Windows 11 x64, NTFS, JDK 21.0.13.1, Node.js 24 și npm 11. Am verificat că toate cele 59 de fișiere folosite la compilare și testare coincid cu sursele proiectului în ambele copii. Testele Java au rulat cu limita de heap de 512 MiB prin `-DargLine=-Xmx512m`. Fiecare probă a folosit date de test izolate.

| Verificare | Prima rulare | A doua rulare |
| --- | ---: | ---: |
| `clean verify` | 1 min 38 s | 1 min 32 s |
| JUnit, motor | 15 din 15 | 15 din 15 |
| JUnit, integrare | 7 din 7 | 7 din 7 |
| Catalog H2 cu 100.000 de intrări | 11,062 s | 9,139 s |
| TypeScript, ESLint și testul Node | trecute | trecute |
| Testul Playwright în Edge | 53,7 s | 31,8 s |
| Operații OpenAPI cu răspuns 2xx | 34 din 34 | 34 din 34 |

JAR-ul aplicației a avut același SHA-256 în ambele compilări.

```text
042BB7B2EC128295C490E037725622B4AD1A746808A97596ED99D1D278B45A85
```

### Depozit și recuperare

- [ManifestTest](backup-core/src/test/java/dev/localvault/core/ManifestTest.java) verifică sumarul erorilor, compatibilitatea cu antetele vechi și anularea în timpul publicării. Pe Windows, două nume care diferă numai prin majuscule au blocat restaurarea integrală înainte de crearea destinației.
- [Cele zece opriri forțate](docs/evidence/crash-recovery.csv) au produs aceleași rezultate în ambele compilări. Fiecare serie a verificat 17 restaurări și a găsit 0 B în blocuri orfane după curățare. Măsurătoarea exclude fișierele temporare.
- Am creat un depozit separat cu versiunea anterioară a motorului, fără câmpul `errorSummary`, și cu datele generate de [Demo.java](lab/Demo.java). Comenzile `import`, `check` și `restore` din versiunea actuală au returnat fiecare codul 0, fără H2. Restaurarea a recuperat 1.056.274 de octeți, toate cele cinci fișiere și directorul gol. Fiecare SHA-256 a coincis cu referința. Nu au apărut avertismente la restaurarea datelor de modificare.
- SHA-256 al manifestului v1 a fost `9611FC16F88B0E9514ED84184D4D760E55064317DD738D4D4E37785894F46AF7` înainte și după recuperare.
- [Probele CDC de 100 MiB și 1 GiB](docs/evidence/engine-smoke-2026-12-14.csv) au trecut restaurarea integrală, restaurarea selectivă și verificarea. [Raportul](BENCHMARKS.md) separă aceste probe de seriile comparative anterioare.

### H2, planificare și interfață

- [IndexIntegrationTest](backup-app/src/test/java/dev/localvault/app/IndexIntegrationTest.java) a migrat un catalog cu date de la V3 la V4. La o eroare SQL injectată în timpul înlocuirii indexului, tranzacția a păstrat indexul și starea anterioară a operațiilor. Repetarea fără eroare a recuperat ambele versiuni.
- Duratele pentru 100.000 de intrări includ scrierea în loturi a metadatelor de directoare, ordonarea, publicarea manifestului, reconstrucția catalogului pe disc și citirea a trei pagini. Testul a verificat refuzul intrării 100.001. Nu a creat 100.000 de directoare fizice.
- [SchedulingIntegrationTest](backup-app/src/test/java/dev/localvault/app/SchedulingIntegrationTest.java) a verificat o singură rulare pentru o scadență depășită cu 12 ore. După anularea deliberată și reluarea Spring Batch au rămas 350 de rezultate unice. Două evenimente `OVERFLOW` injectate pentru aceeași sursă au produs o singură scanare suplimentară.
- [Playwright](web/e2e/console.spec.ts) a întrerupt primul flux SSE și a confirmat reconectarea la aceeași operație și răspunsul REST cu starea finală. A verificat și restaurarea selectivă, anularea, expirarea unei versiuni, recuperarea din coș, importul cu H2 nou și refuzul curățării unui depozit deteriorat. Cererile cu sesiune absentă, Host, Origin sau CSRF nevalide au primit 401 sau 403. Curățarea nesigură a primit 422.

## Verificări din surse, 13 decembrie 2026

Windows 11 x64 pe NTFS, Microsoft OpenJDK 21.0.13, Maven Wrapper 3.9.11, Node.js 24.15.0 și npm 11.12.1. Am construit proiectul în două directoare noi, folosind numai modulele sursă, configurațiile, Maven Wrapper, generatorul Java și fișierele frontend. Dependențele se aflau în cache-uri locale separate. Nu am reutilizat directoarele target sau web/dist între cele două rulări.

| Verificare | Rezultat măsurat |
| --- | --- |
| Maven clean verify, prima compilare reușită | 58,957 s. 16 teste JUnit trecute, zero eșecuri, erori sau teste omise |
| Maven clean verify, repetare | 56,606 s. Același SHA-256 pentru JAR-ul aplicației |
| Motorul Java | 12 teste. 10 opriri forțate ale unor JVM-uri copil, toate versiunile comise restaurate și zero octeți orfani după curățare |
| Spring Boot și H2 | 4 teste. Catalog regenerabil, idempotență, retenție, refuzul editării vechi, respingerea directoarelor suprapuse, reluare Batch și planificare |
| Spring Batch | O întrerupere deliberată după primul lot de 100 a fost urmată de reluare și 350 de rezultate unice. Excepția de anulare din prima încercare face parte din test |
| npm run typecheck, npm run lint, npm test | Verificările TypeScript și ESLint au trecut. Un test Node trecut |
| npm run e2e | Un scenariu Playwright în Edge, 28,4 s pentru test și 30,0 s cu inițializare. A pornit direct JAR-ul construit de Maven |
| Generatorul Java | Cinci fișiere, inclusiv fișierul gol, verificate independent față de sumele SHA-256. Director gol păstrat în sursa de test |
| Recuperare din terminal | import, check și restore au returnat fiecare codul 0. Restaurarea a produs numai raportul solicitat, fără avertismente privind data modificării |

SHA-256 al ambelor copii ale aplicației compilate

```text
655A4E22220F6776C841E4C18464E81ED739D3A11C243CA1D8B5F8015A500FF1
```

SHA-256 al raportului generat și al copiei recuperate cu comenzile Java

```text
49C0590A30101E31211B18B0E7D9A8F889C7CA2065530C7284884135E03A1D7E
```

În această etapă, testul interfeței a numărat cele 34 de operații declarate în OpenAPI și a verificat fluxul principal. Rulările din 14 decembrie includ și verificarea răspunsurilor pentru fiecare operație.

## Măsurători ale motorului, 12–13 decembrie 2026

[Benchmarkurile](BENCHMARKS.md) includ 60 de scenarii pentru 100 MiB și 60 pentru 1 GiB, cu încălzirile incluse. Cele 120 de restaurări integrale și cele 120 de restaurări selective au trecut verificările. Măsurătorile sunt cele ale motorului inițial. Aceste serii preced modificările din 14 decembrie la formatul antetului și publicarea manifestelor.

## Limite

Validarea locală din terminal a folosit date sintetice și directoare dedicate. Nu am rulat proiectul din IntelliJ IDEA sau pe Linux. Fluxul [GitHub Actions](.github/workflows/verify.yml) este configurat, fără execuție publicată. Epuizarea spațiului a fost simulată printr-o eroare de scriere. Vezi [matricea testelor](TEST_MATRIX.md) și [limitele aplicației](LIMITATIONS.md).
