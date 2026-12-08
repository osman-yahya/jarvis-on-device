# Jarvis tablet — çalışma notları
Bu dosya projenin hafızasıdır: her adımdan sonra güncellenir. Bağlam sıkıştırıldıktan sonra önce burayı ve kökteki CLAUDE.md'yi oku.
(2026-12-08 gecesi depoya taşındı: ~/jarvis-dev/jarvis/docs/NOTES.md. Seri no, IP gibi bilgiler gizlendi.)

## Hedef (özet)
Eski tablet → tek işi sesli asistan olan kiosk cihazı ("Jarvis"). Mac yalnızca derleme/kurulum için.
- Uyanma kelimesi cihazda (openWakeWord `hey_jarvis`, ONNX Runtime, armeabi-v7a; CPU fazlaysa Vosk KWS'ye geç ve kullanıcıya söyle). Picovoice YOK.
- **Karar (2026-12-08):** Uyanmadan sonraki her şey Gemini Live API (ses gir → ses çık, function calling, Google Search). Cihazda TTS/STT kullanılmayacak. Offline mesajlar önceden üretilmiş ses dosyaları.
- Araçlar: not_kaydet, notlari_listele/ara, not_sil, alarm_kur, alarmlari_listele, alarm_iptal (+ ileride foto_cek/fiyat_arastir).
- Notlar Room; alarmlar AlarmManager.setAlarmClock + BOOT_COMPLETED, tam ekran, dokun ya da "Jarvis kapat" (offline da çalmalı).
- Kotlin, minSdk 25, Google Play Services YOK. Arayüz Türkçe, karanlık, durum küresi, saat, sıradaki alarm, son notlar, offline göstergesi.
- GEMINI_API_KEY: local.properties → BuildConfig. Anahtarı kullanıcı yazar; asla yazdırma/loglama. local.properties .gitignore'da.
- Aşamalar: (1) uyanma + Gemini konuşma (2) notlar + alarm (3) kiosk (4) cila. Her aşama tablette test + kullanıcıya göster.
- Geri alınamaz / cihazı kilitleyebilecek her adımdan önce kullanıcı onayı.

## Cihaz (keşif 2026-12-08)
- Seri: <cihaz-seri> (USB). Ağ ADB: <tablet-ip>:5555 (açık, ADB root yetkili → iş bitince kapatılmalı).
- ROM kendini SM-T285 / gtexslte olarak tanıtıyor, bootloader T287XXU0AQF3. LineageOS 14.1-20210611-UNOFFICIAL, Android 7.1.2 API 25, userdebug, yama 2021-05-05.
- CPU: 4× Cortex-A7 1.5 GHz (hotplug, ölçümde 2-3 çekirdek açıktı), yalnız armeabi-v7a. RAM 1.4 GB + 768 MB swap. /data 3.2 GB boş.
- Ekran 800×1280, 213 dpi. Dil tr-TR, saat dilimi Europe/Istanbul, otomatik saat açık.
- Root: LineageOS "Sadece ADB" (adb root çalışır) + sistemsiz SuperSU (/su/bin/su, eu.chainfire.supersu).
- Hesap: 0, tek kullanıcı, device owner yok, device_provisioned=1, user_setup_complete=1. GMS'nin "Cihazımı Bul" yöneticisi etkin (GMS kapatılmadan önce Ayarlar > Güvenlik > Cihaz yöneticileri'nden kapatılmalı).
- GApps var: gms 25.31, vending, gsf, Aurora, F-Droid. Launcher: Trebuchet.
- TTS: Pico (Türkçe yok), Google TTS 2022 (Türkçe paketi belirsiz) → kararla birlikte artık gereksiz.
- Mikrofon: dahili + arka mikrofon tanımlı. Gerçek kayıt henüz test edilmedi.
- Kamera: HAL çöküyor. Önizlemede cameraserver SIGSEGV veriyor: camera.sc8830.so `ipm_transfer_frame` → memcpy, thread `prev_assist_th`. Camera2 uygulaması legacy shim üzerinden çalışıyor. Servis iki kamerayı da listeliyor. camera.disable_zsl_mode=1.
- USB host (OTG) özelliği var. Çekirdekte uvcvideo yok, usbfs var → UVC webcam ancak kullanıcı alanı kütüphanesiyle (libuvc) mümkün.
- Wi-Fi 2.4 GHz, RSSI −72, uykuda Wi-Fi kapanmıyor (wifi_sleep_policy=2).
- Güç: Mac USB'den 460 mA, pil %8 ve takılıyken DEŞARJ oluyor → 2 A duvar şarjı şart. Ekran zaman aşımı 60 sn, stay_on=0.
- Boştayken RAM (PSS): gms ~200 MB, vending ~127 MB, fdroid 12 MB, aurora 8 MB.
- Not: macOS'ta `timeout` komutu yok. zsh'de değişkene konan komut kelimelere bölünmez, shell fonksiyonu kullan.

## Gemini (dokümandan, 2026-12-08; kodlamadan önce tekrar doğrula)
- Docs artık aistudio.google.com/docs/... adresinde (ai.google.dev yönlendiriyor).
- Live: `gemini-4-live` (GA). Önceki: gemini-3.8-live. WS: wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=… (ephemeral token önerilir: BidiGenerateContentConstrained?access_token=)
- Giriş PCM16 16 kHz LE (audio/pcm;rate=16000), çıkış PCM16 24 kHz. Görüntü: JPEG, en fazla 1 fps.
- Function calling (varsayılan NON_BLOCKING; BLOCKING yalnız MINIMAL thinking'de) + google_search aynı oturumda desteklenir. toolResponse istemci tarafından gönderilir.
- Otomatik VAD var (realtimeInputConfig.automaticActivityDetection, sessizlik ~800 ms). Oturum sınırı: ses 15 dk, ses+video 2 dk, bağlantı ~10 dk (GoAway). contextWindowCompression slidingWindow, sessionResumption (2 saat).
- Türkçe: dil listesinde `tr` olduğu söyleniyor, birebir doğrulanmadı. speech_config.language_code.
- Fiyat (gemini-4-live): ses girişi $3/1M (~$0.005/dk), ses çıkışı $12/1M (~$0.018/dk). Ücretsiz katman var. Search: ayda 5000 istek ücretsiz.
- Ucuz generateContent modeli: gemini-3.5-flash-lite. TTS: gemini-3.8-flash-tts, gemini-3.8-flash-lite-tts.

## Mac araçları
- adb: brew cask android-platform-tools 37.0.3 (/opt/homebrew/bin/adb). Kaldırmak için: `brew uninstall --cask android-platform-tools`. adb anahtarı ~/.android/adbkey.
- Toolchain ~/jarvis-dev/toolchain altında; yollar için `source ~/jarvis-dev/env.sh`. JDK: Temurin 21.0.13.1 (`toolchain/jdk`). Gradle 9.9.3 (`toolchain/gradle`, GRADLE_USER_HOME=`toolchain/gradle-home`). Android cmdline-tools 15641748 (`toolchain/android-sdk`). ANDROID_USER_HOME=`toolchain/android-user-home`.
- Güncel sürümler (2026-12-08): AGP 9.5.3, Gradle 9.9.3.
- SDK: kullanıcı lisansları kabul etti (2026-12-08). Kurulu: platforms;android-36, build-tools 36.0.0 (AGP kendisi kurdu), platform-tools 37.0.3. adb artık SDK'dakini kullanıyor; brew adb kaldırıldı. adb anahtarı ~/.android/adbkey'de (temizlikte sil).
- İndirilen arşivler `toolchain/downloads` altında; kurulum bitince silinebilir.
- **SIFIR ÇÖP kuralı:** iş bitince silinecekler: ~/jarvis-dev/toolchain, ~/.android (adbkey bugün oluştu), (brew adb zaten kaldırıldı). Ayrıca `find ~ -newer ~/jarvis-dev/.start-marker` ile kalan dosyaları tara.
- Mac'te yedek TUTMA: kullanıcı yedekleri çöp sayıyor.

## Kamera seçenekleri (araştırma)
1. Kendi Camera1 testimiz: önizleme callback'i ve yüz algılama kapalı, SurfaceTexture + takePicture. Çökme prev_assist/ipm yolunda olduğu için çalışma şansı var. Arka ve ön kamera ayrı ayrı denenecek.
2. USB UVC webcam + OTG (kullanıcı alanı libuvc). Sorun: mikro USB'de aynı anda şarj ve OTG çoğu zaman olmuyor.
3. ROM değiştirmek ya da HAL dosyasını değiştirmek: riskli, şimdilik hayır.
Akış: Live oturumunda `foto_cek` aracı → JPEG → gemini-3.5-flash-lite + google_search (generateContent) → sonuç toolResponse olarak geri döner (Live'da ses+video oturumunun 2 dk sınırına takılmamak için).

## Yapılanlar günlüğü
- 2026-12-08: Keşif yapıldı (salt okunur). Mac'e adb kuruldu (onaylı). Kamera testi için Camera2 bir kez açılıp kapatıldı (cameraserver çöktü ve kendiliğinden yeniden başladı).
- 2026-12-08: Kullanıcı kararları: Gemini Live ses; tabletteki gereksiz her şey kaldırılsın (liste onayı bekleniyor); kamera seçenekleri soruldu; SDK temizlenebilir bir yere kurulsun; notlar iyi tutulsun.

- 2026-12-08: 58 paket /system'den SİLİNDİ, gms ve vending'in /data/app güncellemeleri ve dalvik-cache'leri de temizlendi. Kullanıcının isteğiyle Mac'teki APK yedeği silindi.
  - **OLAY:** com.android.statementservice silinince açılış döngüsü oldu ("There must be at least one intent filter verifier", PMS çöküyor). Paket geri kondu.
  - **KURTARMA YÖNTEMİ (tekrar gerekirse):** tablette /data/media/0/lineage-14.1-20210611-UNOFFICIAL-gtexslte.zip var (yanında open_gapps-arm-7.1-pico ve SR5-SuperSU-v2.82 zip'leri de duruyor; SİLME, kurtarma kaynağı). İçinden system.new.dat ve system.transfer.list çıkarılır. `toybox truncate` + `toybox dd conv=notrunc` ile "new" aralıkları yazılarak system.img oluşturulur (betik: sdat2img.sh mantığı). İmaj 471859 bloğa büyütülür, `mount -o loop,ro` ile bağlanır, gereken APK kopyalanır, `restorecon` yapılır. Not: /system/bin/dd toolbox sürümü işe yaramıyor, toybox dd kullan.
  - Durum: açılış OK, 48 paket, MemFree ~710 MB (önce ~230 MB), /system 1.2 GB boş, /data 4.1 GB boş. Device admin listesi boş. Ekran 180° dönük görünüyor (sensör).
  - Kalan launcher: Trebuchet (3. aşamada silinecek). DOKUNMA listesine com.android.statementservice eklendi.

- 2026-12-08: Proje ~/jarvis-dev/jarvis (git deposu henüz yok). AGP 9.5.3 (Kotlin yerleşik, kotlin plugin'i uygulanmadı), Gradle wrapper 9.9.3, compileSdk 36, minSdk 25, targetSdk 36, abiFilters armeabi-v7a. local.properties: sdk.dir ve yorum satırı; GEMINI_API_KEY'i kullanıcı yazacak, BuildConfig.GEMINI_API_KEY'e gelir.
- 2026-12-08: **KAMERA ÇALIŞIYOR (Camera1).** `tr.jarvis.camtest.CameraTestActivity` ile test edildi: TextureView önizleme, yüz algılama ve önizleme callback'i yok, takePicture JPEG. Arka kamera (id 0) 2576x1932, ön kamera (id 1) çalışıyor, cameraserver çökmedi. Çökme yalnızca Camera2/legacy shim yolunda. Önizleme boyutları: 1280x960…176x144. Fotoğraf boyutları: 2576x1932…640x480. Odak: auto/macro/infinity.

- 2026-12-08: **UYANMA ÖLÇÜMLERİ** (servis tr.jarvis/.JarvisService; `am startservice --es engine oww|vosk --ei threads N --ez xnnpack true|false`; logcat etiketi JarvisWake, 10 sn'de bir perf satırı):
  - openWakeWord + ORT 1.32: 1 iş parçacığı 91 ms/80 ms (%115, yetişemiyor). **XNNPACK 1 iş parçacığı: 67 ms → bir çekirdeğin %84'ü, toplam ~%21, RAM 67 MB** (en iyi ayar). 2 iş parçacığı + XNNPACK: toplam %117. Süre dağılımı: mel 11 ms, embedding 53 ms, sınıflandırıcı 2,7 ms.
  - Vosk 0.3.75 + small-en-us-0.15 (grammar: "hey jarvis", "jarvis", "[unk]"; OPENBLAS_NUM_THREADS=1): 41 ms → bir çekirdeğin %52'si, RAM 141 MB. Konuşma olan odada 35 sn'de 1 yanlış "jarvis".
  - ORT telemetri provider'ı manifest'ten çıkarıldı (tools:node="remove").
  - Servisi yeniden başlatırken iki iş parçacığının aynı anda çalıştığı hata (race) generation sayacıyla düzeltildi.
  - Vosk modeli test için /storage/emulated/0/Android/data/tr.jarvis/files/vosk-model-small-en-us-0.15'e push edildi (projede değil).
  - Kullanıcı sesiyle test (oww, eşik 0.5): 6'da 4 algılandı, skorlar 0.694/0.684/0.955/0.631. Yanlış alarm yok (boşta maxScore ≤0.002). Eşik 0.35-0.4'e düşürülebilir.
  - Mac'ten `say` ile algılama testi GEÇERSİZ: kullanıcının kulaklığı takılıydı. Algılama testini kullanıcı kendi sesiyle yapacak.

- 2026-12-08: Vosk kullanıcı testinde ELENDİ: toplantı sırasında ~23 dakikada 114 yanlış alarm. Vosk kodu, bağımlılıkları ve tabletteki model silindi. **Karar: openWakeWord.**
- 2026-12-08: openWakeWord'e enerji kapısı eklendi. Mel her zaman çalışıyor. Embedding yalnızca ses varken çalışıyor (RMS > max(250, 3×gürültü tabanı); son yüksek sesten sonra 3 sn açık kalıyor). Ses başlayınca önceki 20 parça (1,6 sn) mel geçmişinden geriye dönük işleniyor. Eşik 0.4. **Sessiz odada: bir çekirdeğin ~%23'ü (top: toplam %15), RAM 62 MB.** Konuşma varken bir çekirdeğin ~%84'ü.

- 2026-12-08: Kapılı motorla kullanıcı testi: 10 algılama (skorlar 0.48–0.98). Kullanıcı: "hassasiyet fena değil, wake word'ü belki sonra değiştiririz". Geriye dönük işleme ~1,1–1,2 sn sürüyor; ses kaybolmasın diye AudioRecord tamponu 3 sn'ye çıkarıldı.

- 2026-12-08: **Gemini Live istemcisi yazıldı** (henüz test edilmedi, anahtar bekleniyor):
  - `live/GeminiLiveSession.kt`: OkHttp 5.5.1 ham WebSocket. Setup içinde model models/gemini-4-live, AUDIO yanıt, speechConfig.languageCode tr-TR, otomatik VAD (silence 700 ms, prefix 200 ms), giriş ve çıkış transkripsiyonu, slidingWindow sıkıştırma, functionDeclarations ve googleSearch. Ses `realtimeInput.audio` ile gidiyor. `toolResponse.functionResponses[{id, name, response}]`. Metin ve ikili çerçevelerin ikisi de JSON olarak işleniyor. Anahtar yalnızca URL'de (`?key=`), loglanmıyor.
  - `audio/PcmPlayer.kt`: AudioTrack 24 kHz akış.
  - `Assistant.kt`: IDLE→CONNECTING (ön kayıt tamponu en fazla 6 sn)→LISTENING→SPEAKING. Yarı çift yönlü: Jarvis konuşurken mikrofon gönderilmiyor, sonrasında 400 ms yankı payı. 8 sn takip konuşması gelmezse kapanıyor, en fazla 5 dk. `konusmayi_bitir` aracı var. Son 12 satır / 30 dk geçmiş system instruction'a ekleniyor.
  - Debug kancası: `am startservice -n tr.jarvis/.JarvisService --ez talk true --es text "..."` uyanma kelimesi olmadan konuşma başlatır (servis exported; kiosk/cila aşamasında kapatılmalı).
  - DOĞRULANACAK: tr-TR languageCode kabul ediliyor mu, sunucu çerçeve tipi, Android 7.1 TLS kökleri (GTS → GlobalSign R1 çapraz imza), gecikme.

- 2026-12-08: **GEMINI LIVE ÇALIŞIYOR** (yazılı test, `--es text`):
  - Android 7.1'den TLS bağlantısı sorunsuz. Soğuk ilk bağlantı 7 sn, sonrakiler 1–2 sn. Bağlantı zaman aşımı 20 sn yapıldı.
  - Kullanıcının anahtarında `gemini-4-live`, `gemini-3.8-live` ve `gemini-3.1-flash-live-preview` için setup sonrası 1011 "You exceeded your current quota" hatası geliyor (muhtemelen faturalandırma gerekiyor). Aynı anahtarla REST (gemini-3.5-flash-lite) çalışıyor.
  - **ÇALIŞAN: `models/gemini-2.5-flash-native-audio-latest`** (şu an varsayılan). tr-TR kabul edildi, Türkçe ses geldi, hoparlörden çalındı.
  - Test komutunda model seçimi: `--es model <id>`.
  - DERS: `./gradlew -q ... | grep` derleme hatalarını gizledi (19:36–20:11 arası tablete eski APK kuruldu). Derleme sonucunu her zaman çıkış koduyla kontrol et.
  - OkHttp 5.5.1 compileSdk 37 istiyor: platforms;android-37.0 kuruldu, android-36 silindi.

- 2026-12-08: **1. AŞAMA TAMAM — sesli uçtan uca test başarılı.** Kullanıcı: "gecikme oldukça iyi, ses kalitesi güzel". Log: uyanma (skor 0.42/0.45) → bağlantı 0,8 sn (ilkinde 3,6 sn) → çok turlu Türkçe sohbet, transkriptler doğru, `konusmayi_bitir` aracı çağrıldı ve oturum vedadan sonra kapandı.
  - Gözlem: ilk denemede bağlantı 3,6 sn sürdü, 47 ön kayıt parçası toplu gönderildi ama cevap gelmedi (kullanıcı transkripti boş). Belki kullanıcı o sırada konuşmadı, belki toplu gönderilen ön kayıt VAD'de sorun çıkarıyor → cila aşamasında izle.
  - Cila fikirleri: DNS/TLS ön ısıtma; bağlanırken UI'da "bağlanıyor" durumu.

- 2026-12-08: **2. AŞAMA YAZILDI** (kullanıcı isteği: notlar, arayüz, alarm, görüntü, araçlar; "neler vardı hatırlat" demek, ekrana yazı koymak gibi şeyler yapılabilmeli).
  - Dosyalar: `data/JarvisDb.kt` (SQLite: notes, alarms; Türkçe küçük-büyük harf duyarsız arama), `AppState.kt` (servis↔arayüz ortak durumu: mode, metinler, kart, online, alarmRinging, seviyeler, CameraRequest), `alarm/` (AlarmScheduler setAlarmClock + rescheduleAll; AlarmReceiver: FIRE, BOOT_COMPLETED, MY_PACKAGE_REPLACED, TIME_SET, TIMEZONE_CHANGED; AlarmActivity tam ekran, Kapat / 5 dk ertele, wake word ile kapanır; AlarmSound üretilmiş bip sesi, boşluklu, sesi giderek artıyor, dosyaya/internete bağımlı değil), `tools/Tools.kt`, `vision/VisionClient.kt`, `ui/MainActivity.kt` + `ui/OrbView.kt`.
  - Araçlar: not_kaydet, notlari_listele, not_ara, not_sil, alarm_kur (saat/tarih/dakika_sonra/etiket/her_gun), alarmlari_listele, alarm_iptal (id/hepsi), ekrana_yaz, ekrani_temizle, foto_cek (soru, kamera arka/on), konusmayi_bitir. Live'da googleSearch açık. Araçlar soket iş parçacığında değil, ayrı bir çalıştırıcıda koşuyor.
  - Arayüz: koyu ekran; küre (idle/dinliyor/düşünüyor/konuşuyor/çevrimdışı; 30 fps); saat ve tarih (TextClock); durum metni; kullanıcı ve Jarvis transkriptleri; alttaki paneller: sıradaki alarm, son 3 not; kart katmanı (dokununca kapanır, 5 dk sonra kendiliğinden); kamera vizörü. sensorPortrait (tablet baş aşağı duruyor, screencap ters çıkıyor → `sips -r 180`). Immersive, ekran açık kalıyor.
  - Kamera: MainActivity içinde Camera1 TextureView ile; 1,8 sn önizleme, autoFocus (2,5 sn yedek zamanlayıcı), setRotation(info.orientation). Fotoğraf inSampleSize=2 ile ~1288 px'e küçültülüyor.
  - **Test sonuçları (yazılı komutla):** not_kaydet ✅, alarm_kur (20 dk sonra, çay) ✅, notlari_listele ✅, ekrana_yaz (menemen tarifi) ✅ (ekran görüntüsü iyi), foto_cek ön kamera ✅ (analiz edildi, kart + fotoğraf gösterildi), Live googleSearch (yarın İstanbul hava) ✅.
  - REST'te google_search ücretsiz katmanda 429 veriyor → VisionClient aramasız çalışıyor, ürünü 'URUN:' satırıyla tanımlıyor; fiyatı Live modeli kendi Google Search'üyle buluyor (system instruction'a yazıldı).
  - Debug metni artık clientContent (turnComplete) ile gidiyor; realtimeInput.text bazen cevapsız kalıyordu.
  - **AĞ SORUNU:** modeme ping ortalama 175 ms, en fazla 527 ms (RSSI −65..−72, 2.4 GHz). Live bağlantısı 0,5–13 sn arasında değişiyor; DNS hızlı (10–20 ms), yavaş olan TCP+TLS. WifiLock(FULL_HIGH_PERF) eklendi ama tek başına çözmedi. Öneriler: tableti modeme yaklaştırmak ya da kanalı değiştirmek. Uygulama tarafında: "sıcak yedek" oturum (önceden bağlanıp setup yapılmış, ~9 dk'da bir yenilenen) → cila aşaması.
  - Ortam sesinden hayalet transkript görüldü ("Adın ne?").
  - Notlar: OkHttp EventListener WebSocket'te çalışmıyor (RealWebSocket NONE kullanıyor). DNS süresi connect()'te elle loglanıyor. Bağlantı ayrı bir iş parçacığında kuruluyor.

- 2026-12-08: Alarm çalma testi ✅: 20:50:24'te çaldı, AlarmActivity tam ekran açıldı (ekran görüntüsü iyi). Kullanıcı alarm çalarken "Hey Jarvis" dedi → 20:51:05'te kapandı (skor 0.481).

- 2026-12-08: Kullanıcı 2. aşamayı sesli denedi: "harika çalışıyor". Yeni istekler:
  1. Arayüz güncellemeleri (detay belirtmedi).
  2. Kamera varsayılan ÖN olsun; arka yalnızca kullanıcı açıkça söylerse. Tablet duvara sabitlenebilir.
  3. Ekran parlaklığı otomatik ayarlansın; ekran hep açık kalmasın; gece 0 ışık (karanlıkta ekran kapansın); komutla ekran kapatılabilsin. Jarvis uygulamanın genelini yönetebilsin.
  4. Tarihli hatırlatmalar: "yarın Ahmet Bey'i hatırlat" → o gün ilk konuşmada "Bir de bugün Ahmet Bey'i arayacaktınız" desin (yarın da olabilir, 2 hafta sonra da). Daha çok araç eklenebilir.
- 2026-12-08: **Tabletin ışık sensörü YOK** (yalnızca K2HH ivmeölçer). Ortam ışığı ön kamerayla ölçülüyor: `screen/LightSampler.kt`, 640x480 kare, ortalama luma. EGL pbuffer + SurfaceTexture (OES doku, updateTexImage) ile ekransız çalışıyor, ekran kapalıyken de. Süre ~2 sn. Tüketici olmadan da benzer değer çıkıyordu; asıl doğrulama kareye bakılarak yapıldı: oda gerçekten karanlıktı (yalnızca monitör ışığı), luma ~9. Kare kaydedilmiyor (inceleme için bir kez kaydedildi, sonra silindi).
  - Ekran: kilit ekranı kapalı (lockscreen.disabled=1), otomatik parlaklık kapalı, parlaklık 134/255, screen_off_timeout 60 sn.

- 2026-12-08: **Ekran, hatırlatma ve yönetim araçları eklendi ve test edildi**:
  - `screen/ScreenController.kt` (servis içinde, 10 sn'de bir karar verir): alarm, kamera veya "ekranı aç" (10 dk) → açık; "ekranı kapat" → kapalı (dokunuş veya wake word ile, ya da ışık yanınca sıfırlanır); karanlık oda → kapalı (gece sıfır ışık; karanlıkta konuşmalar yalnızca sesli); konuşma → açık; boşta `idleMinutes` (varsayılan 15) → kapalı. Ekran açıkken 2 dk'da bir, kapalıyken 3 dk'da bir ışık ölçümü. Eşikler: karanlık <14, aydınlık >22 (histerezis). Parlaklık: otomatik basamaklar (0.02/0.12/0.3/0.55/0.85) ya da sabit %.
  - Kapatma yöntemi: UI KEEP_SCREEN_ON'u bırakır, siyah katman gösterir, sistem zaman aşımı 10 sn. Bunun için `appops set tr.jarvis WRITE_SETTINGS allow` verildi (adb) ve `screen_off_timeout` 10000 yapıldı (önceden 60000). Açma: FULL_WAKE_LOCK + ACQUIRE_CAUSES_WAKEUP ve MainActivity öne getiriliyor.
  - `data/Prefs.kt`: idle_minutes, dark_off, brightness, light_sampling.
  - Hatırlatmalar (DB v2 `reminders`): hatirlatma_ekle (metin, tarih/gun_sonra, saat), hatirlatmalari_listele, hatirlatma_tamamla, hatirlatma_sil. Yalnızca tarihli olanlar o günün ilk konuşmasında system instruction'a "VAKTİ GELMİŞ HATIRLATMALAR" olarak ekleniyor; Jarvis konuşunca söylenmiş ve tamamlanmış sayılıyor. Saatli olanlar setExactAndAllowWhileIdle → AlarmReceiver ACTION_REMIND → servis `assistant.start(prompt)` ile Jarvis kendiliğinden söylüyor (çevrimdışıysa kart gösteriliyor).
  - Diğer araçlar: ekran (islem kapat/ac/otomatik, parlaklik, kapanma_dakika, karanlikta_kapat), ses_seviyesi (seviye/degisim, hedef konusma/alarm), cihaz_durumu. foto_cek varsayılanı artık ÖN kamera.
  - Arayüz: alarm + hatırlatma panelleri üstte yan yana, notlar altta; kart açıkken transkriptler gizleniyor; küre saat ile durum yazısı arasındaki alana ortalandı; siyah katman; onUserInteraction → touch.
  - Test ✅: "yarın Ahmet Bey'i hatırlat" (gun_sonra=1); bugün için çöp → sonraki konuşmada "Ayrıca, bugün çöpü çıkaracaktınız"; 21:08 su hatırlatması kendiliğinden söylendi; "ekranı aç" / "ekranı kapat, yatıyorum" ("iyi geceler") ✅; karanlık odada ekran kendiliğinden kapandı; tek istekte 5 araç zinciri (sil ×4 + ekran) ✅.
  - Test kayıtlarım silindi (not 1, hatırlatmalar 1-3). Kullanıcının kayıtları: 08:00 alarmı, "yarın sabah Ahmet Bey'i arayacağım" notu.

- 2026-12-08: **Kullanıcı geri bildirimi**: konuşmanın ne zaman bittiği, ne zaman dinlendiği, ikinci mesaj için yeniden "Hey Jarvis" gerekip gerekmediği anlaşılmıyor; söz kesilebilmeli; ekran çok karanlıktı, dokununca açılmadı; yatay kullanım; ajan ekrana farklı şeyler çizebilmeli; günün saatine göre animasyon; dokununca kamera + konuşma; kamerada görünce "orada mısın" deyip hatırlatmaları söylesin. Sonra ekledi: gece "ekranı kapat" deyip sonra açabilmeli; "neyse boşver" deyince konuşmayı bitirmeli; KİLİT: kilitliyken Jarvis konuşmaz, çalışmaz.
- 2026-12-08: **Yapılanlar ve test sonuçları**:
  - AEC yok (/system/etc/audio_effects.conf'ta pre_processing yorum satırı). Söz kesme şöyle çözüldü: Jarvis konuşurken wake engine de çalışıyor, "Hey Jarvis" duyulunca `assistant.interrupt()` → çalma kuyruğu boşaltılıyor, dropAudio açılıyor, LISTENING'e geçiliyor.
  - `audio/Earcons.kt`: listen (yükselen iki ton, wake veya dokunuşta), yourTurn (tek tık, Jarvis bitince), end (alçalan iki ton), error (çevrimdışı).
  - Takip penceresi 8 sn: AppState.listenDeadline → kürenin etrafında boşalan halka ve "Dinliyorum · N sn · 'Hey Jarvis' demeden devam edebilirsin". Bitince 4 sn "Konuşma bitti · yeniden 'Hey Jarvis' de". Konuşurken: "sözümü kesmek için 'Hey Jarvis' de".
  - Cevap beklenirken (awaitingAnswer: yazılı istek veya açılış komutu; ya da kullanıcı konuştuktan sonra) 30 sn bekleniyor. Önceden web araması sırasında 8 sn dolup oturum kapanıyordu.
  - "Neyse/boşver/vazgeç/iptal/sus" → hiçbir şey söylemeden konusmayi_bitir (talimat ve araç açıklamasına yazıldı). Sesli test henüz yapılmadı.
  - Ekran: dokunuş/tıklatma (physicalTouch) karanlıkta da 60 sn açar; ses tek başına geceyi karanlık bırakır. Parlaklık tabanı 0.12 (karanlık) / 0.3 / 0.5 / 0.7 / 0.9. **Tıklatmayla uyanma**: ivmeölçer, yüksek geçiren filtre, |a| > 1.2 m/s² (KNOCK_MS2). Henüz kullanıcıyla ayarlanmadı.
  - Varlık algılama: LightSampler.sampleFull(faces=true) android.media.FaceDetector'ı 270/90/0 derece döndürmelerle deniyor (luma ≥ 20 ise). Aydınlıkta ölçüm 60 sn'de bir. Yüz görülürse `maybeGreet()`: çevrimiçi, karanlık değil, kilitli değil, boşta, son 2 saatte selamlama olmadı ve bugün vakti gelmiş hatırlatma varsa → "Orada mısın?". Hatırlatmalar yalnızca kullanıcı cevap verirse söylenmiş sayılıyor (needsReply). Henüz test edilmedi.
  - Arayüz yeniden yazıldı: `ui/SkyView.kt` (saate göre gökyüzü: yıldızlı gece, şafak, gündüz, gün batımı; 12 fps); küreye dokun → konuş; kamera düğmesi → servis `photo` intent'i → foto_cek ile konuşma; yatay/dikey düzen (fullSensor, onConfigurationChanged'de yeniden kuruluyor); HTML kart (WebView, JS kapalı); kilit düğmesi ve PIN pedi; siyah katman.
  - Yeni araçlar: `ekrana_ciz` (baslik, html) ✅ (haftalık hava durumu tablosu internetten bulunup çizildi), `kilitle` ✅.
  - **KİLİT** ✅: Prefs.locked + AppState.locked. Dinleme döngüsü AudioRecord'u durduruyor (mikrofon kapalı), ışık örneklemesi ve selamlama kapalı, zamanlı hatırlatma bekletiliyor (kilit açılınca söylenir), alarm çalıyor (yalnızca dokunarak kapanır). Kilit açma: kilit simgesi → PIN (BuildConfig.JARVIS_PIN, local.properties'te `JARVIS_PIN=`). PIN tanımlı değilse simgeye 3 sn basılı tutmak kilidi açar (test edildi ✅).
  - Kamera döndürme ekran rotasyonuna göre hesaplanıyor (Camera dokümanındaki formül).
  - Yatay test için geçici olarak `accelerometer_rotation=0, user_rotation=1` yapıldı, sonra geri alındı (1/0).

- 2026-12-08 22:15 **Kullanıcının sesli testinden (log)**: söz kesme çalıştı; fotoğraf + fiyat çalıştı (Huawei adaptör, Baburtech ~370 TL). Sorunlar: model "gördüğünde/konuştuğumuzda hatırlat" için "yapamam" dedi; "görsel koy, basınca sayaç açsın" için "yapamam" dedi; ilk denemede "ekrana tutun" deyip foto_cek çağırmadı; "Hey Jarvis" karanlıkta ekranı açmadı (tasarım böyleydi, kullanıcı açılmasını istiyor); parlaklık ve kamera sırasında ekran titriyor, akıcı değil; HTML ile sayaç yapılamıyor (JS kapalı).
- 2026-12-08 **Düzeltmeler** (yazılı testlerle doğrulandı ✅):
  - DB v3: `reminders.trigger` ('time' | 'talk' | 'seen'), `alarms.timer`, `turns` tablosu (konuşma geçmişi, 60 gün). Geçiş sorunsuz.
  - hatirlatma_ekle: dakika_sonra (o anda sesli) ✅, ne_zaman=sonraki_konusma, ne_zaman=gorunce ✅ (bir sonraki konuşmada da söylendi). Yüz görülünce selamlama: 'seen' hatırlatması varsa 10 dk'da bir, diğerleri için 2 saatte bir.
  - sayac_baslat → timer alarmı. Saatin altında canlı geri sayım çipi ve iptal düğmesi ✅. Bitince AlarmActivity "Süre doldu · etiket" ✅.
  - kisayol_ekle / kisayol_sil: Prefs.shortcuts (JSON). Ana ekranda düğme; dokununca servis `shortcut_cmd` → assistant.start(prompt); basılı tutunca silinir ✅ ("10 dk ⏳").
  - ekranda_goster (notlar/hatirlatmalar/alarmlar/konusmalar) ✅; konusma_gecmisi ✅ ("bugün neler konuştuk").
  - Talimat: "asla 'yapamam' deme, araçlarını birleştir"; foto_cek'i konuşmadan hemen çağır.
  - Ekran: konuşma (Hey Jarvis) karanlıkta da ekranı açıyor (parlaklık 0.12). Parlaklık 5 basamak, iki ölçüm aynı basamağı gösterirse değişiyor (≥2 basamak farkta hemen), UI'da ~1,5 sn yumuşak geçiş. Varlık ölçümü 90 sn'de bir.
  - Performans: SkyView arka planı dakikada bir bitmap'e çiziliyor, yalnızca yıldızlar ~7 fps; OrbView shader'ları birim boyutta bir kez oluşturulup matrisle konumlanıyor (her karede ayırma yok).
  - Zamanlı hatırlatma cümlesi doğrudan söyleniyor ("Çayı demleme zamanı geldi"), "hatırlatmam gerekiyordu" yok.
  - Hata ayıklama: `adb shell run-as tr.jarvis cat databases/jarvis.db > x.db` ile konuşma geçmişi okunabilir (debug derleme).

- 2026-12-08 gece **Tur: e-posta, toplantı notu, sabitleme, web arama, titreme**:
  - Titreme: ekran açıkken kamera ölçümü 10 dk'da bir (presenceWanted: 'seen' ya da vakti gelmiş hatırlatma varsa 90 sn). Ekran kapanırken parlaklık artık düşürülmüyor (%1'de panel PWM titriyordu), yalnızca siyah katman. Kullanıcı testi bekleniyor.
  - Kamera vizörü: 3-2-1 sayacı (büyük rakam + tık sesi), vizöre dokununca hemen çekiyor.
  - Toplantı notu dikte modu (Assistant: Dictation OFF/ARMING/ACTIVE): ACTIVE'de Jarvis'in sesi ve transkripti atılıyor, kullanıcının transkripti tamponda birikip kartta canlı gösteriliyor. "not bitti / notu bitir / dikte bitti …" ya da 90 sn sessizlikte biter → ham metin clientContent ile modele gider → toplanti_notu_kaydet. En uzun 40 dk. end() sırasında ham metin "(ham)" notu olarak saklanıyor. Sesli test bekleniyor.
  - E-posta: JavaMail android-mail 1.6.8 (SMTP 465 / IMAP 993, uygulama şifresi). BuildConfig GMAIL_USER/GMAIL_KEY (tırnak ve boşluk temizleniyor), OWNER_EMAIL/OWNER_ICLOUD (local.properties). Kişiler: ben/kendim/iş → OWNER_EMAIL, icloud → OWNER_ICLOUD, artı Prefs.contacts. Araçlar: eposta_hazirla (gönderMEZ: AppState.Confirm kartı açar), eposta_gonder (yalnızca açık taslak id ile), eposta_iptal, kisi_kaydet/listele/sil, gelen_kutusu, eposta_oku (salt okunur; içerik dış kaynak → talimat uygulanmaz). **GMAIL_USER henüz boş (kullanıcıdan Gmail adresi bekleniyor); gönderme test edilmedi.**
  - Hareketli onay kartı (MainActivity.showConfirm): kenarlık nabız gibi parlıyor, Gönder/İptal, WORKING'de dönen gösterge, DONE'da ✓ animasyonu, FAILED'da kırmızı.
  - Sabitleme: geçici kartlar konuşma bitince 8 sn sonra kalkar; sabitle/sabitlemeyi_kaldir ve ekranda_goster(sabitle). Sabit kart Prefs.pinnedJson'da saklanıyor ve ayrı panelde duruyor (yatayda sağ sütunun üstünde, dikeyde panellerin üstünde). live=liste türü olduğunda canlı güncelleniyor; basılı tutunca kalkıyor. ✅
  - **HATA DÜZELTİLDİ**: end() önce soketi kapatıyordu → onClosed durumu hemen IDLE yapıyordu → bitiş sesi, kart temizliği ve sessionEndedAt hiç çalışmıyordu. Artık ortak wrapUp() var (sunucu kapatırsa da çalışıyor; hata durumunda error sesi). ✅ (kart konuşma bitince kalktı)
  - Web arama: Live groundingMetadata.groundingChunks (vertexaisearch yönlendirme adresi + site adı) toplanıyor. arama_sonuclarini_goster → `Tools.showSearch` → `vision/WebImages`: kaynak sayfaların og:image/twitter:image görseli; yedek olarak tr/en Vikipedi pageimages ve Wikimedia Commons (başlık sorgunun tüm kelimelerini içermeli). Slayt gösterisi 4 sn'de bir çapraz geçişle. Model arama yapıp kart açmazsa onTurnComplete'te otomatik arama kartı açılıyor. ✅ (Barış Manço: Vikipedi/Commons'tan 6 doğru görsel; kişi aramasında yanlış eşleşme filtrelendi)
  - Kodda örnek adlar genelleştirildi (Ahmet Bey, Zeynep).
- 2026-12-08 gece: Depo `https://github.com/osman-yahya/jarvis-on-device` (kullanıcı oluşturdu). README, CLAUDE.md, docs/NOTES.md, docs/screenshots (notlar bulanıklaştırıldı; kamera kareleri ve web'den gelen telifli görseller konmadı), local.properties.example.

- 2026-12-08 23:15 **Gmail bağlandı**: kullanıcı GMAIL_USER'ı yazdı (geçerli bir gmail adresi; değeri hiçbir yerde gösterilmedi). IMAP ile okuma ✅ (2 okunmamış Google güvenlik e-postası, ekrana tablo olarak çizildi). eposta_hazirla → onay kartı ✅ ("kendime" → iş adresi, konu ve metin gösterildi) → İptal'e dokunuldu, **gönderilmedi** (eposta_gonder çağrısı 0). Gönderme testi kullanıcıya bırakıldı (sesle "evet" ya da Gönder'e dokunarak). Cevaplanmayan onay kartı 3 dk sonra kendiliğinden kapanıyor.

## Açık konular / sıradaki
- [ ] Toolchain yeri onayı → JDK 17 + SDK kurulumu
- [x] Paket silme yapıldı
- [ ] SDK lisans kabulü (kullanıcı) → platforms;android-36 + build-tools
- [x] Kamera testi: Camera1 ile iki kamera da OK
- [x] Uyanma kelimesi: openWakeWord + kapı (sessizde ~%23, konuşmada ~%84 tek çekirdek)
- [ ] (ileride) Özel wake word eğitimi düşünülebilir
- [x] Gemini Live yazılı test OK (2.5 native audio)
- [x] Sesli uçtan uca test OK
- [~] 2. aşama: yazıldı, araçlar yazılı komutla test edildi. Alarm çalma ve wake word ile kapatma OK. Kalan: kullanıcıyla sesli test (fotoğraf + fiyat), BOOT_COMPLETED testi
- [x] Söz kesme (kullanıcı denedi)
- [ ] Kullanıcıyla test: 'boşver', tıklatmayla uyanma (eşik 1.2 m/s²), yüz görünce selamlama (Zeynep 'seen' hatırlatması bekliyor), kamera düğmesi, titreme düzeldi mi
- [x] JARVIS_PIN yazıldı
- [x] GMAIL_USER yazıldı, IMAP girişi doğrulandı
- [ ] Kullanıcı kendine test e-postası göndersin (SMTP henüz denenmedi)
- [ ] BOOT_COMPLETED testi
- [ ] Cila: sıcak yedek oturum, offline sesli mesajlar, transkript ve kart çakışması, hayalet transkript filtresi
- [ ] Karar: faturalandırma açılıp gemini-4-live mı, yoksa ücretsiz 2.5 native audio mu?
- [ ] Şarj aleti (2 A)
- [ ] Kaçış PIN'i (kullanıcı belirleyecek)

## Paket silme (YAPILDI, 2026-12-08)
Kullanıcı kararı: kapatma değil, gerçekten sil. adb root → /system rw → dizinleri sil, /data/app güncellemelerini ve dalvik-cache'i sil → reboot.
Eski öneri metni (referans için): `pm disable-user --user 0 <paket>` → uygulama hiç çalışmaz, RAM'i boşa çıkar, `pm enable <paket>` ile geri açılır.
Neden silmiyoruz: API 25'te `pm uninstall --user 0` sonrası geri getirme komutu (install-existing) yok. Root'la /system'den silmek ise geri dönüşsüz ve gereksiz (/system'de yer sorunu yok).
- Google (13): com.google.android.gms, .gsf, .gsf.login, com.android.vending, .backuptransport, .configupdater, .feedback, .partnersetup, .syncadapters.calendar, .syncadapters.contacts, .setupwizard, .onetimeinitializer, .tts  — ÖNCE "Cihazımı Bul" yöneticisi kapatılmalı
- Mağazalar (3): com.aurora.store, org.fdroid.fdroid, org.fdroid.fdroid.privileged
- Uygulamalar: com.android.calculator2, .calendar, .camera2, .contacts, .deskclock, .dialer, .documentsui, .email, .exchange, .gallery3d, .messaging, .htmlviewer, .bookmarkprovider, .egg, .development, .terminal(zaten kapalı), com.cyanogenmod.eleven, com.cyanogenmod.lockclock, org.lineageos.jelly, org.lineageos.recorder, org.lineageos.updater, org.cyanogenmod.weather.provider, org.cyanogenmod.weatherservice, org.cyanogenmod.profiles
- Arka plan/ekstra: com.android.dreams.basic, .dreams.phototable, .wallpaper.livepicker, .wallpapercropper, .wallpaperpicker, .printspooler, .printservice.recommendation, .onetimeinitializer, .backupconfirm, .sharedstoragebackup, .wallpaperbackup, .calllogbackup, .cellbroadcastreceiver, .emergency, .stk, .statementservice, com.svox.pico, com.cyanogenmod.setupwizard
- 3. aşamada (Jarvis HOME olunca): com.cyanogenmod.trebuchet
- DOKUNULMAYACAK: com.android.statementservice (SİLİNİRSE BOOTLOOP), android, systemui, settings, providers.*, packageinstaller, defcontainer, shell, inputdevices, keychain, externalstorage, mtp, storagemanager, certinstaller, captiveportallogin, proxyhandler, pacprocessor, vpndialogs, webview, google ext.services/ext.shared (AOSP kütüphaneleri), inputmethod.latin (Wi-Fi şifresi), managedprovisioning (device owner), location.fused, cts shim'leri, telefon çekirdeği (phone, server.telecom, carrierconfig, mms.service, smspush), bluetooth(+midi), cyanogenmod.platform, cmsettings, cmparts, cmaudio.service, audiofx, supersu
