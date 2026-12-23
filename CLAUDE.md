# FH odtwarzacz
Po każdej zmianie w aplikacji: podbij `versionName` w `build.gradle`, dopisz sekcję `## wersja` na górze `CHANGELOG.md` (po polsku, dla użytkowników) i wypchnij na `main`.
GitHub Actions sam buduje APK i publikuje wydanie z tym opisem, a aplikacja sama pokazuje aktualizację.
Nie zmieniaj `applicationId` ani `debug.keystore`: bez nich aktualizacja nie zainstaluje się na starej wersji.
