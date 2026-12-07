# Kinetik

Bisiklet ve yürüyüş için optimize edilmiş, saf native Android (Kotlin) GPS hız göstergesi ve rota kaydedici.

## Özellikler / Features (v1.2.0)
- **Otobüs / Uzun Yol Anti-Işınlanma & Hibrit GPS Motoru:**
  - `GPS_PROVIDER`, `FUSED_PROVIDER` (API 31+) ve `NETWORK_PROVIDER` paralel dinleme + 20 sn GNSS Watchdog + `START_STICKY` süreç yeniden başlatma kurtarması.
  - Çift katmanlı doğruluk eşiği: Hız kadranı ve `MAX` hız için sıkı `<= 25 m` GPS; zayıf sinyal / kapalı araç içi için `25–120 m` ve baz istasyonu/Wi-Fi fallback iz noktaları (`isCoarse`).
  - **Sinyal Boşluğu Tespiti & Otomatik OSRM Yol Tamamlama:** Haritada sinyal kopma aralıkları sahte düz çizgi yerine kesikli çizilir; yolculuk detayında **Rota Tamamla** butonuyla önceden varış/checkpoint girmeden OSRM üzerinden gerçek karayoluna oturtulur.
  - **Arka Plan Pil Koruması:** Tek dokunuşla pil optimizasyonu muafiyeti (`UNRESTRICTED`).
- **Uygulama İçi Google Drive Güncelleyici & Drive Kısayolu:**
  - Menüden **Güncelle**: Google Drive'daki `version.json` üzerinden sürümü kontrol eder, yeni `kinetik.apk` dosyasını indirip doğrudan üzerine kurar (silip baştan yükleme gerektirmez).
  - Menüden **Drive**: Kinetik Drive klasörünü doğrudan açar.
- **%100 Ücretsiz OpenStreetMap Haritaları (API Key Yok):** Resmi OpenStreetMap (**OSM Koyu** / **OSM Açık**) ve **OpenTopoMap** karoları API anahtarsız çalışır (25 MB önbellek).
- **Aktif Mod & Arka Plan Modu:** Üst bardan veya menüden tek dokunuşla geçiş:
  - **Aktif Mod:** 7-segment LED hız göstergesi, 4 metrikli telemetri şeridi (`MESAFE`, `SÜRE`, `ORT`, `MAX`), Gidon modu ve isteğe bağlı canlı harita.
  - **Arka Plan Modu:** Ekrandaki tüm göstergeleri gizler; yalnızca tam ekran harita + GPS odak butonu gösterir.
- **Optimize Anlık Hız Motoru & İnteraktif Kalibrasyon:**
  - Monotonik GPS zaman damgası (`elapsedRealtimeNanos`), Doppler + konum hız füzyonu, tek-örnek sıçrama bastırma, histerezisli durgunluk eşiği, `dt`-normalize adaptif EMA yumuşatma ve kayıp sinyal sönümleme.
  - Menüden **Kalibre Et**: 5 saniyelik otomatik durgun GPS sapma kalibrasyonu, `%85–%115` hız çarpanı, durgunluk eşiği ve **Hızlı / Dengeli / Akıcı** tepki profilleri.
- **Arka Plan GPS & Kalıcı Bildirim:** `ForegroundService` ile cepte kesintisiz kayıt, bildirim üzerinden **Duraklat / Devam Et / Bitir**.
- **Son 3 Yolculuk & Flight Reports:** Delta + GZIP sıkıştırmalı `SQLite` iz kaydı ve bölgesel ortalama hız rozetleri.
- **TR / EN Dil Desteği:** Menüden canlı Türkçe / İngilizce değişimi.

## Kurulum & Derleme / Install & Build
- Hazır APK (`minSdk 26` / Android 8.0+): `kinetik.apk` dosyasını Android cihazınıza kurun.
- Kaynaktan derleme ve Drive'a yayınlama:
  ```bash
  ./gradlew testDebugUnitTest
  ./gradlew assembleRelease
  ./publish-drive.sh "Release notes"
  ```
