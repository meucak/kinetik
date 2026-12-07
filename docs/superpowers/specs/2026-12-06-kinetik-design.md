# Kinetik — Minimal GPS Hız & Telemetri Uygulaması Tasarım Dokümanı

## 1. Amaç ve Kapsam
- **Amaç:** Bisiklet ve yürüyüş için Strava'nın sosyal/bulut yüklerinden arındırılmış, cepte düşük pille kayıt alan, gidona sabitlendiğinde 7-segment LED canlı hız göstergesine dönüşen ultra optimize Android APK.
- **Kapsam Dışı (v1):** Hesap/giriş, bulut senkronizasyonu, sosyal akış, sesli navigasyon, Google Play Services / API key, harici Bluetooth sensörleri.

## 2. Teknik Mimari
- **Platform:** Saf Native Android (Kotlin + hafif XML Views + özel `Canvas`). Compose, Flutter, Material Components, Room, Coroutines yok.
- **SDK:** `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`. Hedef release APK boyutu `< 5 MB` (R8 minify + shrinkResources).
- **Harita Motoru:** `osmdroid` (`6.1.20`) + **CartoDB Dark Matter** (`dark_all`) HTTPS karoları. Yerel disk önbelleği `cacheDir/osmdroid` içinde **25 MB** üst sınır (`trim = 20 MB`) ile yönetilir.
- **GPS Motoru (`TrackingService`):** Donanım `LocationManager` (`GPS_PROVIDER`, 1 Hz) ile Foreground Service.
  - `accuracy > 25m` filtrelenir; hız öncelikle Doppler hızından alınır.
  - Yürüyüş dostu `< 1.2 km/h` alt eşiği (altı `0.0 km/h` sayılır, mesafe eklenmez).
  - Max hız koruması: art arda 2 tutarlı okuma (`|Δv| <= 18 km/h`) olmadan max hız güncellenmez.
  - Duraklatma izolasyonu: duraklatıldığında mesafe/süre işlemez, devam edince zıplama mesafesi eklenmez.

## 3. Depolama (Son 3 Yolculuk + Flight Report)
- **Veritabanı:** Saf Android `SQLiteOpenHelper` (`trips.db`, `PRAGMA auto_vacuum = INCREMENTAL`).
- **İz Sıkıştırma (`TrackCodec`):** Delta-kodlanmış + GZIP sıkıştırılmış binary `track_blob` (~15–25 KB / 1 saat). Kayıt sırasında çökme koruması için `active_trip.tmp` akışına yazılır.
- **Otomatik Temizlik:** `is_saved = 0` olan yalnızca **en yeni 3 yolculuk** tutulur, 4. eski otomatik silinir. `is_saved = 1` (**Flight Report**) kayıtları silinmeye karşı korumalıdır.

## 4. Kalıcı Bildirim & Kontrol
- Kayıt aktifken kalıcı (`ongoing`) bildirim: `"Kayıt Açık"` / `"Recording Active"` (duraklatılınca `"Kayıt Duraklatıldı"` / `"Recording Paused"`), anlık hız + mesafe + süre özeti.
- Bildirim aksiyon butonları: **Duraklat / Devam Et (Pause / Resume)** ve **Bitir (Stop)**.

## 5. Bölgesel Hız Gösterimi & Arayüz (`S13 · Scandinavian Cockpit`)
- **Palet:** OLED siyah `#060708`, yüzey `#111317`, yükseltilmiş `#1A1D23`, `1dp` çizgi `#252A33`, beyaz `#F2F4F7`, ikincil `#8E96A4`, vurgu soluk altın `#D4AF37`, kayıt/durdur `#EF4444`. `2dp–4dp` keskin köşeler, tüm rakamlar `tabular-nums`.
- **7-Segment LED (`SevenSegmentSpeedView`):** Ortada özel `Canvas` çizimli 7-segment LED hız göstergesi + `2dp` altın hız barı. Gidon modunda ekran açık kalır (`FLAG_KEEP_SCREEN_ON`) ve kalabalık gizlenir.
- **Yolculuk İnceleme & Hız Katmanı:** Tam ekran koyu haritada rota çizimi, **MAX / ORT / MESAFE / SÜRE**, **"Hızları Göster"** tuşu ile rotayı **5 Eşit Bölge** (varsayılan) veya **2 km / 1 km** dilimlere bölerek orta noktalara çakışmasız hız rozeti çizimi.
- **Dil Desteği:** Tam **Türkçe** ve **İngilizce** (`values-tr` / `values`) canlı menü değişimiyle.
