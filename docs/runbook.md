# Operare și recuperare

## Pornire și sesiune

Urmează pașii de [compilare din surse](../README.md) cu JDK 21. Pornește aplicația din Application.main sau din terminal, cu java -jar backup-app/target/local-backup.jar. Deschide adresa locală din consolă, implicit http://127.0.0.1:8787/. Copiază codul de acces afișat la pornire. Parola cerută în ecranul următor deblochează cheia depozitului. La expirarea sesiunii verifică noul cod în consolă. Pentru schimbarea portului, setează VAULT_PORT înainte de lansare.

## Restaurare obișnuită

1. Alege versiunea și verifică starea COMPLETE sau PARTIAL. La o versiune parțială inspectează lista de erori din Snapshoturi.
2. Selectează un fișier sau un subdirector. Lipsa selecției înseamnă restaurare integrală. Calea relativă originală se păstrează în directorul nou.
3. Alege o destinație inexistentă al cărei părinte este local și existent. Verifică spațiul disponibil, numărul de fișiere și mărimea logică din previzualizare.
4. Confirmă și urmărește starea în Activitate. La SUCCEEDED directorul devine vizibil. Avertizările de mtime se găsesc în audit.
5. Pentru o comparație independentă în PowerShell folosește `Get-FileHash -Algorithm SHA256 -LiteralPath 'calea-fișierului'` pentru fiecare copie.

## Recuperare fără catalogul inițial

Oprește instanța care ține vault.lock. Păstrează catalogul existent pentru diagnostic. Alege o cale nouă pentru VAULT_DATA și pornește aplicația. Selectează **Depozit existent**, indică directorul care conține config.json și introdu parola. Importul autentifică manifestele, verifică prezența blocurilor și reconstruiește catalogul. Versiunile importate sunt protejate. Rulează verificarea integrală, restaurează câteva fișiere, apoi revizuiește setările locale și planurile.

CLI-ul de recuperare cere parola prin consola interactivă. `import` reconstruiește în memorie și afișează inventarul manifestelor, `check` recalculează hashurile, iar `restore` citește direct depozitul. Catalogul H2 persistent se reconstruiește din interfața locală.

```powershell
java -jar backup-app/target/local-backup.jar import 'D:\Laborator\vault'
java -jar backup-app/target/local-backup.jar check 'D:\Laborator\vault'
java -jar backup-app/target/local-backup.jar restore 'D:\Laborator\vault' UUID_SNAPSHOT 'D:\Laborator\recuperat' 'proiect/raport.txt'
```

Înlocuiește UUID_SNAPSHOT cu identificatorul afișat la import. Omite ultimul argument din restore pentru restaurare integrală. CLI-ul cunoaște sursa din manifest și depozitul. Alege o destinație separată și de celelalte surse și de catalog.

## Spațiu insuficient sau întrerupere

La epuizarea spațiului, oprește lansarea altor operații și eliberează spațiu în afara depozitului. După o întrerupere, redeschide depozitul cu parola. Un manifest final autentificat indică o versiune comisă. Joburile întrerupte înainte de commit primesc INTERRUPTED. O nouă execuție citește din nou sursa și poate reutiliza blocurile existente. Verificarea întreruptă se poate relua printr-o cerere nouă pentru același set de manifeste. La modificarea digestului se pornește o verificare nouă.

La redeschidere, aplicația elimină candidatul de manifest din `staging/<job-id>` numai dacă poate asocia operația inactivă și versiunea cu depozitul din catalog. Păstrează fișierele necunoscute. Un catalog nou nu are istoricul operațiilor.

Fișierele `.publish-*.tmp` și directoarele `.restore-*` pot rămâne după o închidere forțată. Verifică proveniența și starea proceselor înainte de curățare. Păstrează fișierul vault.lock. Sistemul de operare eliberează blocarea după oprirea procesului.

## Corupere

Dacă o pagină de fișiere sau de diferențe semnalează că indexul trebuie refăcut, blochează și redeschide depozitul pentru a revalida manifestele. La DAMAGED sau UNREADABLE oprește mentenanța. Păstrează o copie a depozitului afectat. Rulează verificarea și încearcă restaurarea selectivă a fișierelor intacte într-un director nou. Pentru blocurile lipsă sau compromise folosește o copie independentă a aceluiași depozit. În cazul pierderii config.json ai nevoie de copia originală a configurației care protejează cheia master.

## Retenție, coș și curățare

Politica păstrează cel puțin ultima versiune completă și implicit ultimele zece. Opțiunea calendaristică adaugă ultima versiune completă pe zi din ultimele șapte zile UTC și pe săptămână din ultimele patru săptămâni ISO. Snapshoturile protejate sunt excluse. Poți selecta explicit o versiune parțială neprotejată în Snapshoturi pentru mutare în coș.

În Întreținere, previzualizează expirarea, verifică identificatorii și confirmă mutarea manifestelor în coș. Până la curățare, poți recupera un manifest din coș dacă toate blocurile lui sunt valide. Previzualizează separat curățarea. Revizuiește blocurile și versiunile care vor deveni nerecuperabile, apoi confirmă. Aprobarea expiră după zece minute. La întrerupere, redeschide depozitul și cere o nouă previzualizare. Marcarea se reface înainte de ștergerea blocurilor orfane.
