# FH odtwarzacz
Po każdej zmianie w aplikacji: podbij `versionName` w `build.gradle`, dopisz sekcję `## wersja` na górze `CHANGELOG.md` (po polsku, dla użytkowników) i wypchnij na `main`.
GitHub Actions sam buduje APK i publikuje wydanie z tym opisem, a aplikacja sama pokazuje aktualizację.
Nie zmieniaj `applicationId`. `debug.keystore` i `signing/lineage.bin` muszą zostać: łączą stary publiczny klucz z nowym prywatnym, dzięki czemu aktualizacja instaluje się na starej wersji.
Prywatny klucz jest tylko w sekrecie repozytorium `SIGN_KEY` i u właściciela. Nigdy nie wrzucaj go do repozytorium ani do dziennika. Po pierwszym wydaniu z nowym kluczem nie wydawaj już wersji bez niego, bo się nie zainstaluje.
