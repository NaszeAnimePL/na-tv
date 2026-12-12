# NaszeAnime TV

Oficjalna aplikacja [NaszeAnime](https://naszeanime.pl) na telewizory z Androidem: **Android TV**, **Google TV** i **Amazon Fire TV**.

Interfejs to wersja telewizyjna strony, [naszeanime.pl/tv](https://naszeanime.pl/tv), osadzona w natywnej powłoce Androida (ok. 60 kB), dzięki czemu nowe funkcje przychodzą bez aktualizacji aplikacji. Natywna część dba o to, żeby całość zachowywała się jak zwykła aplikacja na telewizor:

- ekran startowy w stylu Apple TV (czarne tło, logo, cienki pasek postępu przy dłuższym ładowaniu),
- natywny ekran "Brak połączenia z internetem", który sam znika, gdy sieć wraca (z przyciskiem do ustawień sieci),
- aplikacja nie wychodzi poza `/tv`: inne strony serwisu otwierają się w wersji TV, linki do innych stron w ogóle się nie otwierają,
- przycisk "Wstecz" działa jak w natywnej aplikacji: zamyka okna, cofa o ekran, a na ekranie głównym wychodzi po drugim naciśnięciu,
- bez śladów przeglądarki: brak pasków przewijania, zaznaczania tekstu, powiększania i menu po przytrzymaniu.

## Pobieranie

Gotową aplikację i instrukcję instalacji krok po kroku znajdziesz na **[naszeanime.pl/download](https://naszeanime.pl/download)**. Możesz też zbudować ją sam z tego kodu (niżej).

## Budowanie ze źródeł

Projekt nie używa Gradle. Skrypt `build.sh` wywołuje narzędzia z Android SDK po kolei: `aapt2` → `javac` → `d8` → `zipalign` → `apksigner`.

Wymagania:

- Android SDK z **platform 35** i **build-tools 35.0.0** (`ANDROID_HOME` albo `ANDROID_SDK_ROOT`; na Windowsie domyślnie `%LOCALAPPDATA%\Android\Sdk`)
- JDK 17 lub nowszy (`javac` w `PATH`)
- Python 3
- Bash: Linux, macOS albo Git Bash na Windowsie

```bash
git clone https://github.com/NaszeAnimePL/na-tv.git
cd na-tv
bash build.sh
# -> build/naszeanime-tv.apk
```

Przy pierwszym budowaniu skrypt tworzy własny klucz do podpisu w `~/.naszeanime-tv/`. Android instaluje aktualizacje tylko wtedy, gdy są podpisane tym samym kluczem, więc APK zbudowanego samodzielnie nie da się zainstalować na wersję pobraną z naszeanime.pl (i odwrotnie): najpierw odinstaluj poprzednią.

Instalacja na telewizorze przez ADB:

```bash
adb connect <ip-telewizora>
adb install -r build/naszeanime-tv.apk
```

## Struktura

| Plik | Co robi |
| --- | --- |
| `AndroidManifest.xml` | Pakiet `pl.naszeanime.tv`, wersja, launcher Android TV (`LEANBACK_LAUNCHER`) |
| `src/pl/naszeanime/tv/MainActivity.java` | WebView na pełnym ekranie z `https://naszeanime.pl/tv`, klawisze pilota, "Wstecz" |
| `src/pl/naszeanime/tv/BuildInfo.java` | Wersja aplikacji (strona rozpoznaje aplikację po `NaszeAnimeTV/<wersja>` w user agencie) |
| `res/` | Ikona, baner do launchera i motyw (czarny start, także systemowy splash Androida 12+) |

Nowa wersja: podbij `versionCode` i `versionName` w `AndroidManifest.xml` oraz `BuildInfo.VERSION`.

## Licencja

[MIT](LICENSE). Nazwa i logo NaszeAnime nie są objęte licencją.
