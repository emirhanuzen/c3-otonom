# GPS Sahteciliği (Spoofing) Tespiti — Tasarım Belgesi

Durum: Uygulandı (core kuralı, adaptör alanları, arayüz rozeti, sim düğmesi). SITL'de elle deneme bekliyor (bölüm 8).

## 1. Amaç

GPS sahteciliğinde alıcı, sahte uydu sinyallerine kilitlenir ve yanlış bir konum, hız ya da irtifa bildirir. Kaba bir saldırıda konum bir anda sıçrar. Dikkatli bir saldırıda ise konum, hızla tutarlı biçimde yavaşça kaydırılır. `GPS_DEGRADED` alarmı yalnızca **zayıf** GPS'e bakar (fix tipi, uydu sayısı). Sahte GPS ise genellikle **güçlü** görünür: 3D fix, bol uydu.

Bu özellik, havadaki her ONLINE İHA'da GPS'in başka kaynaklarla (hava hızı, barometre, EKF'nin kendi tutarlılık testi) çelişip çelişmediğine bakar. Çelişkileri tek bir `GPS_SPOOFING` alarmında toplar. **Otomatik eylem yok.** Ne yapılacağına operatör karar verir: konumu başka kaynakla doğrular, gerekirse modu değiştirir.

Kesin tespit iddiası yok. Tek bir belirti bir arıza, bir rüzgâr sağanağı ya da bir sensör hatası olabilir. Bu yüzden tek belirti en fazla UYARI verir: "GPS sahteciliği şüphesi". KRİTİK "GPS sahteciliği olası" için en az iki bağımsız belirtinin aynı anda görülmesi gerekir.

## 2. Girdiler (telemetri, şema sürümü 2 kalır)

Adaptör aşağıdaki alanları geriye uyumlu, isteğe bağlı olarak ekler. Eski adaptörde alanlar yoktur; core `null` okur ve `null` hiçbir belirtiyi tetiklemez.

| Alan | Kaynak (MAVLink) | Not |
|---|---|---|
| `gps.lat`, `gps.lon` | `GPS_RAW_INT.lat/lon` (degE7) | Alıcının **ham** konumu. `position` ise EKF'nin süzülmüş konumudur (`GLOBAL_POSITION_INT`); sıçrama ham konumda görülür. Fix tipi 3'ün (3D) altındaysa `null` |
| `gps.altMsl` | `GPS_RAW_INT.alt` (mm, MSL) | Fix tipi 3'ün altındaysa `null` |
| `gps.groundSpeed` | `GPS_RAW_INT.vel` (cm/s) | 65535 = bilinmiyor; fix tipi 3'ün altındaysa `null` |
| `gps.hdop` | `GPS_RAW_INT.eph` / 100 | 65535 = bilinmiyor |
| `ekf.flags` | `EKF_STATUS_REPORT.flags` | Bit 15 (32768): ArduPilot'un "GPS glitching" bayrağı (EKF3 `gps_glitching`: GPS doğruluk/innovation testi geçmiyor ve EKF GPS'le konum çözüyor) |
| `ekf.velocityVariance`, `ekf.posHorizVariance`, `ekf.posVertVariance` | `EKF_STATUS_REPORT.velocity_variance`, `pos_horiz_variance`, `pos_vert_variance` | ArduPilot'ta bunlar boyutsuz test oranlarıdır: 1 ve üstü ölçümün reddedildiği anlamına gelir. Yer istasyonları 0,5'te sarı, 0,8'de kırmızı gösterir |
| `wind.speed`, `wind.direction` | `WIND.speed`, `WIND.direction` (ArduPlane) | Otopilotun rüzgâr tahmini |

Adaptör `EKF_STATUS_REPORT`'u (193) saniyede 2, `WIND`'i (168) saniyede 1 kez `MAV_CMD_SET_MESSAGE_INTERVAL` ile ister. İkisi de ArduPlane'in standart akışlarında zaten var; istek, akış hızına bağlı kalmamak içindir (diğer mesajlarda olduğu gibi).

**Barometrik irtifa:** ayrı bir alan eklenmedi. `position.altMsl` (`GLOBAL_POSITION_INT.alt`) EKF'nin irtifasıdır. ArduPlane'de EKF'nin yükseklik kaynağı varsayılan olarak barometredir (`EK3_SRC1_POSZ` = 1). GPS'in ham irtifası (`gps.altMsl`) bununla karşılaştırılır. `EK3_SRC1_POSZ` = 3 (GPS) yapılmış bir uçakta bu belirti anlamını yitirir (açık soru 3).

Yeni alanlar `telemetry` tablosuna yazılmaz (migration yok); yalnızca canlı duruma ve kural motoruna girer (açık soru 4).

## 3. Belirtiler

Bütün belirtiler yalnızca **havadaki** (`FlightPhaseResolver.isAirborne`) ve bağlantısı **ONLINE** olan İHA'da değerlendirilir. Bayat veri (2 sn'den eski mesaj canlı duruma zaten girmez; STALE/LOST bağlantı) hiçbir belirtiyi açmaz. Yerdeki İHA'nın durumu sıfırlanır: taban irtifa farkı, son konum ve uydu penceresi unutulur.

Sürekli ölçülen belirtilerde (2, 3, 4) histerezis var. Belirti, eşik `süre` boyunca aşılınca açılır. Açıldıktan sonra değer `eşik × release-factor` (0,8) altına inene kadar görülmeye devam eder. Anlık belirtiler (1, 5) tek örnekte görülür.

| # | Belirti | Koşul | Varsayılan |
|---|---|---|---|
| 1 | **Konum sıçraması** | İki değerlendirme arasında (≈1 sn, mesaj zaman damgalarıyla `dt`) ham GPS konumunun yer değiştirmesi `hız × dt × jump-speed-factor + jump-tolerance-m`'yi aşar. Hız = `gps.groundSpeed` ve `velocity.groundSpeed`'in büyüğü. `dt` 0 ya da `max-sample-gap`'ten büyükse karşılaştırılmaz | 1,5 kat, 50 m, 5 sn |
| 2 | **Yer/hava hızı uyumsuzluğu** | `|yer hızı − hava hızı| − rüzgâr` > `speed-tolerance-ms`, `speed-duration` boyunca. Yer hızı GPS'in (`gps.groundSpeed`, yoksa `velocity.groundSpeed`). Rüzgâr = otopilotun tahmini, en fazla `max-wind-ms`; tahmin yoksa `max-wind-ms`. Üçgen eşitsizliği: rüzgâr `w` iken yer hızı ile hava hızının farkı `w`'yi aşamaz | 6 m/s, 15 m/s, 5 sn |
| 3 | **GPS/barometrik irtifa farkı büyüyor** | `d = gps.altMsl − position.altMsl`. İHA havalanınca ilk ölçülen `d` taban alınır. `|d − taban|` > `altitude-divergence-m`, `altitude-duration` boyunca. Barometrenin yavaş kayması ve GPS'in sabit MSL farkı tabanla elenir; büyüyen fark kalır | 30 m, 5 sn |
| 4 | **EKF GPS'i reddediyor** | `ekf.flags` bit 15 açık, ya da `max(velocityVariance, posHorizVariance)` ≥ `ekf-variance`, `ekf-duration` boyunca | 0,8, 3 sn |
| 5 | **Uydu/HDOP ani değişimi** | Son `satellite-window` içinde uydu sayısının en büyüğü ile en küçüğü arasındaki fark ≥ `satellite-jump`, ya da HDOP farkı ≥ `hdop-jump`. Sahte verici devreye girince alıcı genellikle bir anda çok sayıda "uyduya" ve çok iyi bir HDOP'a geçer | 10 sn, 5 uydu, 1,0 |

Bir belirti görüldükten sonra `symptom-hold` (15 sn) boyunca etkin sayılır. Bu süre seviyeler arası gidip gelmeyi önler (bölüm 4).

### 3.1 Bilinen zayıflıklar

- **Rüzgâr tahmini de kandırılır.** EKF'nin rüzgâr tahmini GPS hızından türetilir. Yavaş bir hız sahteciliği zamanla "rüzgâr" diye emilir. Bu yüzden rüzgâr `max-wind-ms` ile sınırlıdır ve belirti 2 yalnızca belirgin hız sahteciliğinde açılır.
- **Tutarlı, yavaş kaydırma** konum sıçraması (1) üretmez. Onu 3 ve 4 yakalar.
- **Taban irtifa farkı**, sahtecilik kalkıştan önce başladıysa sahte değeri taban alır.
- Belirti 5 uçuşta yatışla değişen uydu görünürlüğünde yanlış alarm verebilir; bu yüzden tek başına yalnızca UYARI'dır.

## 4. Alarm

- Tür: `GPS_SPOOFING` (`AlarmType`; `alarm.type` `varchar(32)`, migration gerekmez). İHA başına bir alarm.
- Seviye: etkin belirti sayısı 1 → **UYARI** `GPS sahteciliği şüphesi: <belirti>`; `critical-symptoms` (2) ve üstü → **KRİTİK** `GPS sahteciliği olası: <belirti>; <belirti>`. `critical-symptoms` 2'den küçük ayarlanamaz (uygulama açılmaz): **tek belirti asla KRİTİK olmaz.**
- Histerezis, üç katmanlı:
  1. Sürekli belirtiler süre ister, açıldıktan sonra eşiğin %80'ine kadar açık kalır (release-factor).
  2. Her belirti son görülmesinden sonra 15 sn etkin sayılır. KRİTİK, iki belirtiden biri 15 sn görülmeyince UYARI'ya iner; UYARI da son belirti 15 sn görülmeyince kural tarafından bırakılır.
  3. Alarm motoru, koşul bırakıldıktan sonra kendi `clear-after`'ını (3 sn) bekleyip kapatır.
- Mesaj, alarm açılırken ve seviye değişince yazılır (motor mesajı başka zaman güncellemez). Canlı belirti listesi ayrıca İHA'nın canlı durumunda gider (bölüm 5).
- **Otomatik eylem yok:** komut gönderilmez, mod değişmez.
- Dondurma: bağlantı ONLINE değilken motor alarmı dondurur (açılmaz, değişmez, kapanmaz); kural da o İHA'yı değerlendirmez.
- Operasyon olay günlüğü: alarm, açılışta ("IHA-2: Uyarı: GPS sahteciliği şüphesi: …") ve KRİTİK'e çıkışta ("IHA-2: Alarm kritik seviyeye yükseldi: GPS sahteciliği olası: …") mevcut `OperationEventRecorder` ile İHA'nın süren operasyonuna yazılır; onay ve kapanış da öyle.

## 5. Arayüz (DESIGN.md: sessiz normal)

- **Canlı durum alanı:** `DroneStateResponseDto.gpsSpoofing` = `{ level: "WARNING" | "CRITICAL", title, symptoms: [{ code, text }] }`; belirti yokken `null`. Kaynağı kuralın son değerlendirmesidir. Arayüz hiçbir eşik hesaplamaz.
- **Rozet:** kartın üst satırında ve listedeki satırda, yalnız belirti varken. UYARI: `--warn` kenarlıklı `GPS ŞÜPHELİ`; KRİTİK: `--crit` kenarlıklı `GPS SAHTECİLİĞİ`. Tooltip: başlık, belirti sayısı, her belirti değeriyle ve "Otomatik eylem yok" notu. Normal durumda hiçbir şey görünmez. Yanıp sönmez (yanıp sönen yalnızca onaylanmamış kritik alarm kartıdır).
- **Alarm kartı:** `IHA-3 · GPS sahteciliği`, detayda alarm mesajı. Mevcut alarm kartı ve liste alarm sütunu değişmeden çalışır.
- Bayat veride kart ve satır zaten soluklaşır; rozet son değerlendirmeyi gösterir.

## 6. Simülasyon (yalnız `sim` profili)

`FAULT_GPS_SPOOF` komutu, `enabled` (bool). Test sayfasında mevcut aç/kapat düzeninde **"GPS sahteciliği"** düğmesi. `simFaults.gpsSpoofing` ile durum gösterilir. `FAULT_RESET` de kapatır.

SITL parametreleri (`~/ardupilot`, ArduPlane 4.8.0-dev, `libraries/SITL/SIM_GPS.cpp`; derlenmiş `build/sitl/bin/arduplane` ikisini de içeriyor):

| Parametre | Birim | Davranış |
|---|---|---|
| `SIM_GPS1_GLTV_X/Y/Z` | m/s, NED | **Hız glitch'i.** GPS hızına eklenir ve konum bu hızla sürekli kayar; konum ve hız birbiriyle tutarlı kalır (akıllı bir sahteciliğin benzeri). Üç bileşen de 0 olunca biriken kayma silinir. Yalnız yeni firmware'de var (commit `6cb2a3c70e`, 2026-09) |
| `SIM_GPS1_GLTCH_X/Y/Z` | derece (enlem), derece (boylam), m | **Konum glitch'i**, sabit kayma. ArduPilot 4.6 öncesinde adı `SIM_GPS_GLITCH_X/Y/Z` (`SITL.cpp`: "6 was GPS_GLITCH") |

Adaptörün seçimi:

1. `SIM_GPS1_GLTV_X` cevap verirse **yavaş kayma**: `GLTV_X` = 3, `GLTV_Y` = 3 (kuzeydoğuya ≈4,2 m/s), `GLTV_Z` = −0,5 (GPS irtifası 0,5 m/s yükselir; NED'de aşağı pozitif). Bir dakikada ≈250 m yatay, 30 m dikey kayma.
2. Yoksa `SIM_GPS1_GLTCH_X` ya da `SIM_GPS_GLITCH_X` (hangisi cevap verirse): **sabit kayma** `X` = 0,002° (≈220 m kuzey), `Y` = 0,002° (≈170 m doğu), `Z` = 40 m. Eski firmware'de kayma yavaş değil, tek seferliktir (konum sıçraması belirtisi açılır).
3. Hiçbiri cevap vermezse `FAILED`: `GPS spoofing parameters not found (...)`.

Kapatma (`enabled` = false) kullanılan ailenin üç bileşenini 0 yapar. `FAULT_RESET` iki ailenin de var olan bileşenlerini 0 yapar (yoksa atlanır, komut başarısız olmaz). Arıza durumu okumasında `gpsSpoofing` = iki aileden herhangi bir bileşen 0 değil.

## 7. Ayarlar (`application.properties`)

```properties
otonom.gps-spoofing.enabled=true
otonom.gps-spoofing.critical-symptoms=2
otonom.gps-spoofing.symptom-hold=15s
otonom.gps-spoofing.release-factor=0.8
otonom.gps-spoofing.jump-tolerance-m=50
otonom.gps-spoofing.jump-speed-factor=1.5
otonom.gps-spoofing.max-sample-gap=5s
otonom.gps-spoofing.speed-tolerance-ms=6
otonom.gps-spoofing.max-wind-ms=15
otonom.gps-spoofing.speed-duration=5s
otonom.gps-spoofing.altitude-divergence-m=30
otonom.gps-spoofing.altitude-duration=5s
otonom.gps-spoofing.ekf-variance=0.8
otonom.gps-spoofing.ekf-duration=3s
otonom.gps-spoofing.satellite-window=10s
otonom.gps-spoofing.satellite-jump=5
otonom.gps-spoofing.hdop-jump=1.0
```

## 8. Test

- **Core birim testleri** (`GpsSpoofingDetectorTest`, `GpsSpoofingRuleTest`): her belirti ayrı ayrı (eşik altı/üstü, süre), tek belirti UYARI, iki belirti KRİTİK, `critical-symptoms` < 2 reddedilir, histerezis (release-factor, symptom-hold, KRİTİK'ten UYARI'ya iniş), bayat veri (STALE/LOST alarm açmaz), yerdeki İHA (değerlendirilmez, durumu sıfırlanır), bilinmeyen alanlar tetiklemez.
- **Telemetri sözleşmesi:** yeni alanların okunması ve eski mesajla uyum (`TelemetryMessageDtoTest`).
- **Adaptör testleri:** `GPS_RAW_INT`/`EKF_STATUS_REPORT`/`WIND` eşlemesi ve şema; `FAULT_GPS_SPOOF` hem `SIM_GPS1_GLTV_*` hem `SIM_GPS1_GLTCH_*` hem `SIM_GPS_GLITCH_*` için; `FAULT_RESET`; arıza durumu okuması.
- **Arayüz mantığı** (GraalJS): rozet metni/seviyesi/tooltip, sim düğmesi.
- **Başsız tarayıcı:** test sayfası ve harita sayfası sahte veriyle konsol hatasız açılır.
- **SITL'de elle deneme: yapılmadı.** Test sayfasındaki "GPS sahteciliği" düğmesi uçan bir İHA'da açılıp belirtilerin, UYARI'nın ve KRİTİK'in gelişi izlenmeli; eşikler buna göre doğrulanmalı.

## 9. Açık sorular

1. **Eşikler** SITL'de doğrulanmadı. Özellikle EKF varyansının `GLTV` ile ne kadar yükseldiği ve 0,8'in yerinde olup olmadığı ilk denemede ölçülmeli.
2. **Rüzgâr:** EKF'nin rüzgâr tahmini sahteciliği emer. Rüzgârın kalkıştaki ya da yavaş süzülmüş bir tabanını kullanmak belirti 2'yi güçlendirir; ilk sürümde yok.
3. **Barometre:** `EK3_SRC1_POSZ` ≠ 1 olan uçakta `position.altMsl` barometrik değildir. Ham barometre için `SCALED_PRESSURE` + kalkışta yer basıncı kullanılabilir.
4. **Kayıt:** yeni ham alanlar `telemetry` tablosuna yazılmıyor. V14 yalnız tekrarın gerektirdiği sütunları ekledi. Olay sonrası inceleme isteniyorsa yeni bir migration ile sütun eklenmeli.
5. **Eylem:** ileride KRİTİK'te operatöre "GPS'siz uçuşa geç" (ör. `EK3_SRC` değiştirme, LOITER/dead-reckoning) önerisi düşünülebilir. Şimdilik bilerek yok.
6. **Birden çok GPS:** ArduPilot'ta ikinci alıcı varsa iki alıcının farkı güçlü bir belirtidir (`GPS2_RAW`). Filoda tek alıcı olduğu için ilk sürümde yok.
