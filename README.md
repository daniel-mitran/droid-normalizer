# Droid Normalizer

Aplicație Android care aduce toate MP3-urile dintr-un folder la același volum perceput (LUFS, EBU R128).

- Țintă reglabilă între -24 și -8 LUFS (implicit -14)
- Limiter true-peak la -1 dBTP, folosit doar când e nevoie
- Re-encodare cu LAME 3.100, la bitrate-ul originalului sau la 192 / 256 / 320 kbps
- Păstrează tagurile și coperta; șterge doar valorile ReplayGain / MP3Gain vechi, care n-ar mai fi corecte
- Sare peste fișierele aflate deja la cel mult 0,5 LU de țintă
- Lucrează în fundal, cu ecranul stins

**Originalele sunt suprascrise.** Fiecare rezultat este decodat și verificat înainte de înlocuire, iar o
scriere întreruptă este terminată la următoarea pornire a aplicației. Android 8.0 sau mai nou.

## APK

Fiecare push pe `main` compilează APK-ul: **Actions → Build APK → rularea cea mai nouă → Artifacts → DroidNormalizer**.
Un tag `v*` (de exemplu `v1.0`) îl publică și ca Release.

### Cheie de semnare (recomandat)

Fără ea, fiecare build are altă semnătură și trebuie să dezinstalezi versiunea veche înainte de update.

```sh
keytool -genkeypair -keystore release.jks -alias dn -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.jks
```

Pune în **Settings → Secrets and variables → Actions**: `DN_KEYSTORE_BASE64`, `DN_KEYSTORE_PASSWORD`
și `DN_KEY_ALIAS` (`dn`). Păstrează `release.jks` în afara repo-ului.

## Teste

Motorul audio (`app/src/main/cpp`) rulează și pe Linux:

```sh
cmake -S app/src/main/cpp -B /tmp/b && cmake --build /tmp/b
app/src/main/cpp/test/run_tests.sh /tmp/b/dn_cli
```

## Biblioteci

[LAME](https://lame.sourceforge.io) (LGPL-2.0), [minimp3](https://github.com/lieff/minimp3) (CC0),
[libebur128](https://github.com/jiixyj/libebur128) (MIT). Licențele sunt în `app/src/main/cpp/third_party`.
