# FH odtwarzacz
Odtwarzacz filmów i GIF-ów na Androida 10 i nowszego. Najnowszy plik APK jest w zakładce Releases.

**Nowa wersja:** podbij `versionName` w `build.gradle`, opisz zmiany w `CHANGELOG.md` i wypchnij na `main`. GitHub sam zbuduje i opublikuje APK, a aplikacja pokaże aktualizację.
**Strona dla linków:** Settings → Pages → Deploy from a branch → main, `/docs`.

Licencja GPL-3.0. Szkło (GlassView, GlassSource) i soczewka paska (Lens w Liquid.kt) z MeeTube, https://github.com/yashoncode/meetube – zmienione 2026-12-22.
`debug.keystore` jest publiczny i służy tylko do wersji testowych. Wydania podpisuje prywatny klucz z sekretu `SIGN_KEY`.

Blokada reklam: `AdBlock.kt` czyta listy EasyList, EasyPrivacy, polskie filtry i uBlock. Wbudowana kopia (`assets/filters.txt`) działa od razu, świeże listy pobierają się co 3 dni.

Pobieranie transmisji HLS (`Loader.kt`, `Remux.kt`) działa dla niezabezpieczonych filmów. Zabezpieczeń DRM aplikacja nie omija. Pobieraj tylko to, do czego masz prawo.

Prywatność: aplikacja nie ma reklam, analityki ani konta. Historia i statystyki zostają w telefonie. Film trafia na serwer Litterbox tylko po wybraniu „Utwórz link” i potwierdzeniu.
