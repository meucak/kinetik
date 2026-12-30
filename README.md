# Kinetik

Bisiklet ve yürüyüş için optimize edilmiş, saf native Android (Kotlin) GPS hız göstergesi ve rota kaydedici.

## Özellikler / Features (v1.4.2)
- **Strava Uyumlu GPX 1.1 Dışa Aktarma (Yolculuk Detayı → GPX DIŞA AKTAR · STRAVA):**
  - **Rakımsız GPX 1.1 + Boşluk Bölme:** `<ele>` etiketi olmadan UTC ISO-8601 `<time>` ve `Locale.US` noktalı koordinatlarla standart GPX 1.1 üretir; sinyal boşluklarında ve SPICY *Duraklat-Atla* geçişlerinde `<trkseg>` bölerek Strava'da sahte düz çizgi oluşmasını engeller.
  - **Aktivite Tipi & Paylaş / Kaydet:** `Bisiklet`, `Koşu`, `Yürüyüş` ve `Doğa Yürüyüşü` tipi seçimi (`AppPrefs` içinde hatırlanır), `FileProvider` ile paylaşım menüsü (`ACTION_SEND`) ve `Downloads/Kinetik/` altına doğrudan kayıt (`MediaStore`).
- **NFC Tetikleyici & Yerleşik Kart Yazdırıcı (Menü → NFC TETİKLEYİCİ):**
  - **Ekransız Arka Plan Başlat / Bitir:** `NfcTriggerActivity` (`Theme.Translucent.NoTitleBar`, `excludeFromRecents`, `noHistory`) arayüz açmadan doğrudan arka plan GPS kaydını başlatır (`ACTION_START`) ve ikinci okutmada durdurur (`ACTION_STOP`). `3.5 sn` debounce korumasıyla çift okutmayı engeller.
  - **Yerleşik NFC Kart Yazdırıcı:** Harici uygulama (NFC Tools vb.) gerekmeden `enableReaderMode()` ile sıfır (`NdefFormatable`) veya kullanılmış (`Ndef`) kartlara `kinetik://nfc/toggle` URI + `com.kinetik.app` AAR kaydı yazar. Kartı asla kilitlemez; salt okunur / yetersiz kapasite / desteklenmeyen kart durumlarını Türkçe bildirir.
  - **Ayarlar & Otomatik Kayıt:** **NFC modu** anahtarı ve altında **Bütün NFC kayıtlarını otomatik kaydet** alt seçeneği (açıkken NFC kayıtları otomatik olarak kalıcı **Flight Reports**'a kaydedilir, süreç kurtarma dahil).
- **SPICY v2 · GPS Art Eklentisi (Menü → SPICY):**
  - **Tasarım Stüdyosu:** Serbest el çizimi (Geri Al / Temizle) veya tek çizgili vektör fontla yazı girişi (`Ç, Ğ, İ, Ö, Ş, Ü`, rakamlar ve `<3` kalp desteği) + şekil karmaşıklığına göre minimum ölçek önerisi.
  - **HMM / Viterbi Sokak Oturtma Motoru:** Yalnızca kavşaklara değil bölünmüş yol parçalarına (`35 m` kenar alt bölümleme) oturtma; her köşe-koruyucu örnek için `K=5` aday düğüm, sokak yön/açı uyumu cezası, U-dönüşü ve sapma cezaları, `75 m`'ye kadar çıkmaz sokak (lollipop) budama ve Overpass 15 dk bellek önbelleği.
  - **Bağlantı Modları (Duraklat-Atla / Tek Çizgi):** Çoklu çizgileri/harfleri bozmadan ayıran Strava Art tarzı **Duraklat-Atla** modu (`SPC2` çoklu çizgi codec) veya mevcut çizgilerin üzerinden geri dönmeyi tercih eden A\* bağlantılı **Tek Çizgi** modu.
  - **En İyi Oturuş (Auto-Fit):** Hızlı 2D Chamfer mesafe alanı ve baskın sokak ızgara açısı tespitiyle konum, açı ve ölçek kombinasyonlarını tarayıp en yüksek **Fréchet + Chamfer** benzerlikli rotayı otomatik seçer.
  - **Harita Konumlandırma:** OpenStreetMap üzerinde konumlandırma, ölçek (`150–3000 m`), açı (`-180° / +180°`), **Yürüyüş** (varsayılan) ve **Bisiklet** modları; OSRM çoklu çizgi yedek rota desteği.
  - **Kayıt & Tekrar Oynatma:** SQLite (`spicy_routes`, DB v3, geriye uyumlu `SPC1/SPC2`) ile sınırsız rota kaydetme, açma, silme ve tekrar başlatma.
  - **Canlı Navigasyon (Haptic Yok):** Ayrı hedef hayalet çizgileri, **geçilen yol** (yeşil düz), **kalan yol** (altın kesikli) ve ince noktalı çizgi geçiş hatları; yerel dönüş yönergeleri, çizgi bitişinde **Duraklat-Atla** sesli uyarısı (`TextToSpeech`, TR/EN), rotadan sapma uyarısı; **CEP** ve **GİDON** modları. Gerçek iz mevcut `TrackingService` ile `SPICY: <rota adı>` başlığıyla kaydedilir.
- **Sensör Füzyonlu Durgunluk Kilidi & Anti-Sürüklenme Motoru:**
  - `MotionSensorGate` (ivmeölçer + pusula füzyonu) ile durgunluk tespiti, düşük güçlü GNSS/ölçüm polling modu ve araç/bisiklet güvenli geçişi (`vehicle override`).
  - **Durgunluk Bulut Kilidi & Doppler SNR Filtresi:** Sabit otururken oluşan GPS/FUSED çoklu-yol (multipath) salınımlarını merkez yarıçap içinde kilitler, gürültü tabanındaki Doppler hızlarını eler, `FUSED` sağlayıcıyı hassas hız/mesafe motorundan izole eder ve zayıf/baz istasyonu pinpon sıçramalarını 2-adım tutarlılık doğrulamasıyla engeller; `10 sn` üzeri önbellek (stale) konumlarını reddeder.
- **Yolculuk Pil Tüketim Takibi:** Her kaydın başlangıç ve bitiş pil yüzdesini (`%`), net değişimi ve (5 dk+ yolculuklarda) saatlik tüketim oranını (`%/sa`) otomatik kaydeder ve yolculuk listesi + detay ekranında gösterir.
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
