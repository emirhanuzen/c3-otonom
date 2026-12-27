# 3D Görünüm ve Uçuş Tekrarı — Tasarım Belgesi

Durum: **Onaylandı** (2026-12-27); kararlar bölüm 10'da. Dört aşama da uygulandı. Kararların kısa gerekçesi: [ADR-002](../adr/0002-cesiumjs-ve-arazi-kaynagi.md), [ADR-005](../adr/0005-tekrar-orneklemesi.md).

## 1. Amaç ve kapsam

Belge iki yeteneği anlatır:

1. **3D görünüm.** Leaflet haritası olduğu gibi kaldı. Haritanın sağ üstündeki bir `2D | 3D` geçişiyle aynı veriler CesiumJS ile 3D olarak gösterilir. 3D'de gerçek arazi ve uydu görüntüsü kullanılır. Gösterilenler:
   - İHA'lar kendi irtifasında, sabit kanatlı uçak modeli (glTF) olarak. Model yön, yunuslama ve yatışla döner; dönüşte yatış görünür. Uzaklaşınca model ikona dönüşür (bölüm 4.7, K12). İHA'dan yere inen irtifa çizgisi de çizilir.
   - Geçilen yol ve planlı rota
   - Hacim olarak geofence'ler (taban ve tavan irtifası)
   - Çarpışma koruma silindirleri
   - Tahmini düşme noktası
   - Home ve RTL irtifaları
2. **Uçuş tekrarı.** Biten ya da süren bir operasyon zaman çubuğuyla oynatılır:
   - ×1, ×4 ve ×10 hız
   - İleri ve geri sarma
   - Çubukta işaretli alarm anları; işarete tıklayınca o ana atlanır
   - Hem 2D'de hem 3D'de çalışır

Kapsam dışı olanlar bölüm 9'da.

## 2. Başlangıç durumu ve eklenenler

Bu bölüm tasarım yazılırken (2026-12-27, V13 sonrası) yapılan incelemedir. Eksik bulunan alanlar sonradan V14 ve V15 ile eklendi; her alt bölüm sonucu söyler.

### 2.1 Telemetri kaydı

Tablo `telemetry` (`V1__create_telemetry.sql`). Kenar adaptörü her İHA için `PUBLISH_RATE_HZ=10` ile yayın yapar. `TelemetryListener` gelen **her** mesajı kaydeder; 2 sn'den eski (`late`) mesajlar da kaydedilir. Saklama süresi ya da temizlik işi yok.

Veritabanında ölçtüklerim (salt okunur sorgu, 2026-12-27):

| Ölçü | Değer |
|---|---|
| Satır sayısı | 1 777 735 |
| Tablo + indeks boyutu | 722 MB, yani satır başına yaklaşık 425 B |
| Zaman aralığı | 2026-10-26 → 2026-12-26 |
| Son 5 dakikada gelen veri | İHA başına 3001 satır, tam olarak **10,00 Hz** (3 İHA) |

Kaydedilen alanlar:

- Kimlik ve zaman: `drone_id`, `session_id`, `seq`, `ts` (yayın zamanı), `received_at`, `late`
- Konum: `position` (`geography(Point,4326)`), `alt_msl`, `alt_rel`
- Hareket: `heading`, `ground_speed`, `air_speed`, `climb_rate`
- Batarya: `battery_percent`, `battery_voltage`
- GPS: `gps_fix_type`, `gps_satellites`
- Durum: `mode`, `armed`

İndeksler `(drone_id, ts)` ve `GIST(position)`. Tekrar sorgusu için `(drone_id, ts)` indeksi yeterli.

### 2.2 Telemetride olup o gün veritabanına yazılmayanlar

Bunlar `TelemetryMessageDto` şema v2'de vardı ama tabloya yazılmıyordu. "Evet" yazanlar ve `terrainHeight` V14'ten beri yazılıyor; diğerleri hâlâ yazılmıyor:

| Alan | Kaynak | Tekrar için gerekli mi? |
|---|---|---|
| `velocity.vn/ve/vd` | GLOBAL_POSITION_INT | **Evet.** Hız vektörü ve 3D'de tırmanma yönü için. Konum farkından da tahmin edilebilir ama rüzgârla yengeç açısı kaybolur. |
| `attitude.roll/pitch` | ATTITUDE | **Evet (K12).** 3D uçak modelinin yatışı ve yunuslaması için; tekrarda dönüşteki yatışın görünmesi bunlara bağlı. |
| `home.lat/lon/altMsl` | HOME_POSITION | **Evet.** Home işareti, RTL dairesi ve 3D yükseklik dayanağı için (bölüm 4.4). |
| `terrain.terrainHeight/agl/terrainStatus` | TERRAIN_REPORT | İrtifa çizgisinin otopilotun kendi arazisine göre doğrulanması için. İsteğe bağlı. |
| `navigation.xtrackError/wpDist` | NAV_CONTROLLER_OUTPUT | Gerekmez. |
| `status.missionSeq` | MISSION_CURRENT | **Evet.** Rotada aktif bacak (düz), tamamlanan (soluk) ve gelecek (kesikli) bacak ayrımı için. |
| `status.fenceBreached/Count` | FENCE_STATUS | Alarm olayı zaten var. Gerekmez. |
| `simFaults.rtlAltitudeM` | SITL parametresi | RTL irtifası için. Yalnız simülasyonda vardı; şimdi `status.rtlAltitudeM` gerçek sistemde de gelir (2.6). |
| `gps.lat/lon/altMsl/hdop`, `ekf`, `wind` | GPS_RAW_INT, EKF, WIND | Tekrarda gerekmez. GPS sahteciliği incelemesi için ileride değerli olabilir. |

### 2.3 Olayların zaman damgaları

| Tablo | Zaman damgaları | Tekrar için anlamı |
|---|---|---|
| `alarm` | `raised_at`, `updated_at`, `cleared_at`, `acknowledged_at`; ayrıca `severity` (son seviye) ve `peer_drone_id` | Alarm aralıkları. Seviye geçişleri (UYARI→KRİTİK) burada **yok**, yalnız son seviye var. |
| `operation_event` | `at`; ayrıca `type`, `severity`, `drone_id`, `ref_id` | `ALARM` olayları alarmın oluşmasını, kritiğe yükselmesini, onayını ve kapanmasını ayrı satırlar olarak yazar (`docs/contracts/operation-events-v1.md`). **Çubuk işaretlerinin asıl kaynağı bu tablo.** `STATUS_CHANGED`, `DRONE_JOINED/LEFT`, `COMMAND`, `COMMAND_RESULT` ve `NOTE` de burada. |
| `command` | `issued_at`, `completed_at`; ayrıca `params` (jsonb) | `ROUTE` ve `MISSION_UPLOAD` komutlarının `params.waypoints` alanı yüklenen rotanın o anki **kopyası**. Planlı rota buradan kurulur (2.6). |
| `operation` | `started_at`, `ended_at`, `created_at`, `updated_at` | Tekrarın zaman aralığı. Duraklatma ve devam anları `operation_event` içinde. |
| `operation_drone` | `joined_at` | Çıkarılan İHA'nın satırı silinir. Üyelik aralıkları `DRONE_JOINED/LEFT` olaylarından çıkarılır. |
| `geofence` | `created_at`, `valid_from`, `valid_until` | V15'ten beri `floor_m`, `ceiling_m`, `altitude_ref` ve `deleted_at` de var: silme yumuşaktır, silinmiş bölge eski uçuşun tekrarında görünür (önceden silme kalıcıydı, risk R6). |
| `mission` | `created_at`, `updated_at` | Görev düzenlenebiliyor. Geçmiş sürüm saklanmıyor, bu yüzden tekrarda rota görevden değil komuttan alınır. |

### 2.4 Tekrardan önceki uçlar

WebSocket (STOMP, `map.js` sonunda abone olunuyor):

- `/topic/drones` (200 ms'de bir, tüm İHA'lar)
- `/topic/alarms`, `/topic/conflicts`, `/topic/commands`, `/topic/geofences`, `/topic/fence`, `/topic/missions`, `/topic/operations`

Tekrarla ilgili REST uçları:

- `GET /api/drones/{droneId}/telemetry?from&to&limit`: tek İHA, en fazla 1 saat, en fazla 5000 kayıt, örnekleme yok. 10 Hz'de 5000 kayıt yalnızca 8,3 dakika eder; **tekrar için uygun değil.**
- `GET /api/operations`, `/api/operations/{id}`, `/api/operations/{id}/events`, `/api/operations/{id}/conflicts`
- `GET /api/alarms`, `GET /api/drones/{id}/commands`, `GET /api/geofences`, `GET /api/missions`, `GET /api/missions/settings`, `GET /api/drones`, `GET /api/drones/{id}/fence`

### 2.5 Arayüz

- `index.html` kütüphaneleri sabit sürümle CDN'den yükler: Leaflet 1.9.4 (unpkg), STOMP 7.0.0 ve milsymbol 2.2.0 (jsDelivr). Derleme adımı yok.
- Harita OSM karoları kullanıyor (`tile.openstreetmap.org`).
- `map.js` (o gün 2694 satır) Leaflet'e doğrudan bağlı. Canlı durum, çizim ve kart aynı dosyada. `geofences.js` ve `missions.js` de Leaflet katmanı çiziyor.
- Saf mantık dosyaları (`*-logic.js`) GraalJS'te test ediliyor: `core/src/test/java/com/otonomc3/core/web/*JsTest.java` ve `src/test/resources/js/*.test.js`.
- İzler: varsayılan 10 dk, en az 5 m aralık, İHA başına en fazla 20 000 nokta, zaman dilimlerine bölünmüş polyline.
- Sağ üstte alarm yığını (`.alarm-stack`) var. 2D/3D geçişi buraya konulduğu için yığın biraz aşağıdan başlar (6.1).

### 2.6 Eklenenler: V14, V15 ve sözleşme alanı

1. **`V14__telemetry_replay_fields.sql`.** `telemetry` tablosuna boş bırakılabilir (nullable) sütunlar ekledi: `vn`, `ve`, `vd`, `roll`, `pitch`, `home_lat`, `home_lon`, `home_alt_msl`, `terrain_height`, `mission_seq`, `rtl_altitude_m`.
   - Varsayılanı olmayan nullable sütun eklemek PostgreSQL'de yalnız katalog değişikliği; 1,8 milyon satırı yeniden yazmaz.
   - **`roll` ve `pitch` zorunlu olarak bu migration'dadır (K12).** Model tekrarda da yatar ve yunuslar.
   - Satır başına yaklaşık +80 B (yaklaşık %20 disk) gelir. Eski satırlarda değerler `null` kalır ve tekrar onları "bilinmiyor" olarak gösterir: yön çizgisi yok, rota bacağı ayrımı yok, model düz (yatışsız) çizilir ve ipucunda "yatış bilinmiyor" yazar.
   - Yazma `TelemetryEntity` ve `TelemetryMapper` ile yapılır. Eski migration'lara dokunulmadı.
2. **RTL irtifası.** Core bunu önceden yalnız simülasyonda `simFaults.rtlAltitudeM` ile biliyordu.
   - Telemetri şemasına geriye uyumlu `status.rtlAltitudeM` eklendi; adaptör, otopilottan okuduğu son değeri gönderir. Eski adaptörde `simFaults.rtlAltitudeM` kullanılır.
   - Değer `rtl_altitude_m` sütununa yazılır (bölüm 10, K6).
3. **Geofence irtifası.** `V15__geofence_altitude.sql`: `floor_m`, `ceiling_m` (nullable) ve `altitude_ref` (`AGL`/`MSL`).
   - `null` taban "yerden", `null` tavan "sınırsız" anlamına gelir.
   - Aynı migration kalıcı silme yerine `deleted_at` (yumuşak silme) getirdi; tekrarın silinmiş bölgeyi gösterebilmesi bunu gerektirir (K2).
4. **Planlı rota.** Migration gerekmez. Bir İHA'nın t anındaki rotası, t'den önceki son kabul edilmiş (`ACCEPTED`) `ROUTE`/`MISSION_UPLOAD` komutunun `params.waypoints` alanıdır. `GOTO` için tek hedef nokta kullanılır.
5. **Alarm seviye geçişleri.** `operation_event` (`ALARM`) yeterli. Operasyona bağlı olmayan alarmlar (`alarm` tablosu) yalnız oluşma ve kapanma aralığıyla gösterilir.
6. **Çarpışma ve düşme noktası geometrisi** kaydedilmiyor.
   - Tekrarda çarpışma için silindir ve iki İHA arasındaki çizgi kayıtlı konumlardan çizilir. Tahmin (◇ ve kesikli çizgiler) tekrarda gösterilmez; açıkça "tekrarda tahmin yok" yazılır.
   - Tahmini düşme noktası tekrarda gösterilmez. Kaydetmek ayrı bir iş (K9).

## 3. Tekrar API'si

### 3.1 Veri miktarı

| Senaryo | Örnek sayısı | Veritabanında (425 B) | JSON (sütunlu, yaklaşık 60 B/örnek) |
|---|---|---|---|
| 10 İHA × 10 Hz × 1 sa | 360 000 | yaklaşık 150 MB | yaklaşık 22 MB (gzip ile yaklaşık 6 MB) |
| 10 İHA × 10 Hz × 4 sa | 1 440 000 | yaklaşık 610 MB | yaklaşık 86 MB |
| 10 İHA × 2 Hz × 1 sa | 72 000 | — | yaklaşık 4,3 MB |
| 10 İHA × 0,2 Hz × 4 sa (genel bakış) | 28 800 | — | yaklaşık 1,7 MB |

Sonuç: ham 10 Hz tek seferde gönderilemez. Sabit kanatlı bir uçak 22 m/s hızda ve 120 m dönüş yarıçapındayken 2 Hz örnekler arası doğrusal ara değerlemenin yay hatası 1 m'nin altında kalır. Bu yüzden oynatma için **2 Hz** yeterli. 10 Hz yalnız yakından inceleme ve dışa aktarma için gerekir (K4).

### 3.2 Uç noktalar (`com.otonomc3.core.replay`, Swagger açıklamalı)

1. **`GET /api/operations/{id}/replay`**: tekrarın özeti. Tek çağrı, küçük boyutlu.
   - `from`, `to`: `started_at` → `ended_at`. Süren operasyonda `to` = şimdi − 2 sn.
   - `drones`: her İHA için `droneId` ve üyelik aralıkları (`DRONE_JOINED/LEFT` olaylarından).
   - `markers`: zaman çubuğu işaretleri. Alarm işareti `{at, kind: ALARM, severity, droneId, peerDroneId, alarmId, summary}`. Durum işaretleri (`STATUS_CHANGED`) ve duraklatma aralıkları da burada.
   - `routes`: her İHA için `{from, to, type, waypoints}` aralıkları (2.6/4).
   - `zones` (V15): aralığa değen bölgeler; geçerlilik süreleri, silinme anı (`deleted_at`) ve taban/tavan bilgisiyle.
   - `homes`: V14 sonrasında İHA başına home ve RTL irtifası değişimleri.
2. **`GET /api/operations/{id}/replay/track?from&to&hz`**: konum izi.
   - `hz` için izin verilen değerler: 0,2 / 1 / 2 / 10.
   - Yanıt başına en fazla **100 000 örnek**. Fazlası istenirse 400 ve Türkçe `ProblemDetail` döner: "Aralık çok uzun: 2 Hz'de en fazla 83 dk istenebilir".
   - Pencere operasyon aralığına kırpılır.
3. **`GET /api/ui/config`**: arayüz ayarları ve Cesium ion token'ı (bölüm 4.5). Tekrara özgü değil.

### 3.3 Örnekleme ve sayfalama

- **Sunucuda örnekleme.** `date_bin(interval, ts, from)` ile kova başına son örnek alınır (`DISTINCT ON (drone_id, bucket) ... ORDER BY drone_id, bucket, ts DESC`) ve `(drone_id, ts)` indeksi kullanılır. 10 Hz'de örnekleme yapılmaz.
- **Boşluklar korunur.** 3 sn'den uzun boşluk örneklemede kapatılmaz, istemci ara değerleme yapmaz. Boşluk sırasında İHA soluk gösterilir ve "veri yok: 12 sn" yazar (DESIGN ilke 6).
- **İstemcinin yükleme düzeni** (`replay-logic.js` planlar):
  1. Açılışta tüm operasyon için genel bakış istenir (≤ 2 sa ise 1 Hz, daha uzunsa 0,2 Hz). 2D'de tüm iz ve çubukta sarma için kullanılır.
  2. Oynatma için, oynatma başının etrafında 5 dakikalık 2 Hz parçalar yüklenir: önünde 2 parça, arkasında 1. Bellekte en fazla 8 parça tutulur.
  3. ×10'da bir parça 30 sn'de tükenir. Bu yüzden ön yükleme mesafesi hızla birlikte büyür.
- **Süren operasyon.** Oynatma başı sona 30 sn'den yakınsa son parça 5 sn'de bir yenilenir. `CANLIYA DÖN` düğmesi tekrar modundan çıkar.
- **Yetki.** Uçlar oturum ister; en düşük rol IZLEYICI'dir ([yetkilendirme.md](yetkilendirme.md)).

### 3.4 Yanıt biçimi (sütunlu)

```json
{
  "from": "2026-12-26T21:00:00Z", "to": "2026-12-26T21:05:00Z", "hz": 2,
  "modes": ["AUTO", "RTL", "GUIDED"],
  "drones": [{
    "droneId": 2,
    "t":       [0, 500, 1000],
    "lat":     [38.612500, 38.612540, 38.612581],
    "lon":     [39.285000, 39.285090, 39.285181],
    "altMsl":  [1120.4, 1120.9, 1121.3],
    "altRel":  [98.2, 98.7, 99.1],
    "heading": [87.0, 87.5, 88.1],
    "groundSpeed": [22.1, 22.0, 22.2],
    "vn": [0.7, 0.8, null], "ve": [22.0, 21.9, null], "vd": [-0.4, -0.4, null],
    "roll": [0.5, 8.2, 24.9], "pitch": [2.1, 2.0, 1.4],
    "mode": [0, 0, 0], "armed": [true, true, true], "battery": [76, 76, 76],
    "missionSeq": [4, 4, 4], "late": [false, false, false]
  }]
}
```

- `t` değerleri `from`'dan itibaren milisaniyedir.
- Mod adları dizine çevrilir (`mode` dizisi `modes` listesindeki sırayı gösterir).
- Sayılar sabit ondalıkla yuvarlanır: koordinat 6, irtifa 1, hız 1, açı (yön, yatış, yunuslama) 1.
- Bu biçim nesne listesine göre yaklaşık 3 kat küçüktür. Spring'in `server.compression` ayarı açılırsa gzip yaklaşık 3–4 kat daha küçültür (K4).

### 3.5 Tekrar canlıyla karışmaz

- **Sunucu durumsuz kalır.** Tekrar yalnız REST ile çalışır ve sunucuda tekrar oturumu yoktur. WebSocket'e hiçbir şey yayınlanmaz; komut gönderilmez.
- **İstemcide iki ayrı veri kaynağı vardır.**
  - STOMP abonelikleri tekrar sırasında da açık kalır ve **canlı kaynağı** günceller.
  - Çizimciler (2D ve 3D) yalnız etkin kaynaktan okur: `live` ya da `replay`.
  - Tekrardan çıkınca çizim hemen canlı kaynağa döner, yeniden bağlanma gerekmez.
- **Güvenlik:** tekrar sırasında **alarm yığını ve üst şeritteki alarm rozeti canlı kalır**. Gerçek bir kritik alarm hiçbir zaman gizlenmez. Canlı alarm kartları "CANLI" etiketiyle gösterilir. Tekrarın alarmları zaman çubuğunda ve tekrar olay listesinde görünür.
- **Komutlar tekrar modunda pasiftir.** Sebep yanında yazar: "Tekrar modunda komut verilemez — CANLIYA DÖN".
- **Bayatlık tekrar zamanına göre hesaplanır**: oynatma başındaki örneğin yaşı 3 sn altıysa normal, 3–10 sn arasıysa soluk, 10 sn üstüyse "veri yok". Canlı kurallarla aynı eşikler kullanılır.

## 4. CesiumJS

### 4.1 Sürüm ve lisans (2026-12-27'de doğrulandı)

- **Sürüm:** npm `cesium` paketinin son sürümü **1.148.1** (1.148.0: 2026-12-02; önceki sürümler 1.147.0: 2026-11-02, 1.146.0: 2026-10-01; yani her ay yeni sürüm çıkıyor).
- **CDN:** jsDelivr'de `cesium@latest` → `1.148.1`. `Build/Cesium/Cesium.js` 6,1 MB, sıkıştırılmış aktarımda yaklaşık 1,55 MB. `Build/Cesium/Widgets/widgets.css` erişilebilir durumda.
- **Lisans:** npm'deki `license` alanı **Apache-2.0**. Ücretsiz ve ticari kullanıma açık; NOTICE ve atıf korunur.
  - Cesium **ion** (arazi ve görüntü hizmeti) ayrı bir hizmettir ve kendi kullanım koşulları vardır. Bitirme projesi için ücretsiz ion hesabının kotaları ve ticari olmayan kullanım koşulları ion sitesinden ayrıca doğrulanmalı (açık soru S1).
- **Sabitleme:** `index.html`'deki diğer kütüphaneler gibi sürüm sabitlenir: `https://cdn.jsdelivr.net/npm/cesium@1.148.1/Build/Cesium/`. Sürüm yükseltmeleri elle yapılır.
- Paketin açılmış boyutu 81 MB. Depoya kopyalanmaz.

### 4.2 Yükleme

- **Tembel yükleme.** Cesium sayfa açılışında **yüklenmez**. İlk kez 3D'ye geçilince `CESIUM_BASE_URL` ayarlanır, ardından `widgets.css` ve `Cesium.js` dinamik olarak eklenir. Yükleme sürerken geçiş düğmesinde "3D YÜKLENİYOR" yazar. 2D kullananlara hiçbir maliyet yoktur.
- **Cesium'un hazır parçaları kapatılır:** `animation`, `timeline`, `baseLayerPicker`, `geocoder`, `homeButton`, `sceneModePicker`, `navigationHelpButton`, `infoBox`, `selectionIndicator`, `fullscreenButton` hep `false`. Zaman çubuğu bizim kendi bileşenimizdir; 2D ile aynısı.
- **Atıf (credit) gösterilmek zorunda.** ion ve OSM koşulları bunu ister; sol alttaki ray yanında küçük ve soluk gösterilir.
- **Çevrimdışı seçenek (sonra).** `Build/Cesium` klasörü depo dışındaki bir klasörden servis edilebilir (`otonom.ui.cesium-dir`). İlk sürümde CDN kullanılır (K10).

### 4.3 Arazi ve görüntü kaynakları

| Seçenek | Arazi | Görüntü | Gerekli | Not |
|---|---|---|---|---|
| A. ion (varsayılan) | Cesium World Terrain (`Cesium.Terrain.fromWorldTerrain()`) | ion uydu görüntüsü (ion varsayılan katmanı) | ion token'ı, internet | En gerçekçi seçenek. Kota ion hesabına bağlı (S1). |
| B. Tokensiz, çevrimiçi | `EllipsoidTerrainProvider` (düz) | OSM (`OpenStreetMapImageryProvider`) | İnternet | Arazi yok: İHA'lar "home zemini + altRel" yüksekliğinde çizilir (4.4). OSM karo kullanım politikası ağır kullanıma izin vermez ve 3D perspektif 2D'den çok karo ister (risk R4). |
| C. Tamamen çevrimdışı | Ellipsoid | Cesium ile gelen NaturalEarthII (`TileMapServiceImageryProvider`, `Assets/Textures/NaturalEarthII`) | Hiçbir şey | Düşük çözünürlüklü, ama hiçbir dış bağımlılığı yok. Sahada yedek olarak kullanılır. |
| D. Kendi arazimiz (sonra) | Elazığ çevresi için SRTM/Copernicus DEM'den üretilmiş quantized-mesh karoları, core'dan servis edilir (`CesiumTerrainProvider.fromUrl`) | B ya da C | Önceden üretilmiş karolar (depo dışı) | Sahada internetsiz gerçek arazi. Üretim aracı ve DEM lisansı ayrıca seçilir. |

- **Seçim kuralı.** Token varsa A kullanılır. Token yoksa ya da ion'a ulaşılamazsa otomatik olarak B'ye, B de olmazsa C'ye düşülür.
- Hangi kaynağın kullanıldığı Katmanlar çekmecesinde yazılır: "Arazi: düz (token yok)". Arazi yokken 3D'de "Arazi yok: irtifalar home'a göre" uyarısı kalıcı ve soluk gösterilir. Yanlış arazi, gerçek arazi gibi görünmemeli.
- **Cesium'un gömülü varsayılan token'ı asla kullanılmaz.** Token yoksa `Ion.defaultAccessToken` boş bırakılır ve ion'a hiç istek gitmez. Varsayılan görüntü katmanı (`baseLayer: false`) kapatılır.
- Uydu görüntüsü için ion dışı seçenekler (Esri World Imagery, Sentinel-2 cloudless vb.) lisans ve kullanım koşulları doğrulanmadan eklenmez (S2).

### 4.4 Yükseklik dayanağı (önemli)

Cesium yükseklikleri **WGS84 elipsoidine** göre ölçer. Telemetrideki `alt_msl` ise **ortalama deniz seviyesine** (geoit) göredir. Aradaki fark (geoit yüksekliği) Elazığ'da yaklaşık **+30 m** mertebesindedir; kesin değer EGM96 tablosuyla doğrulanmadı (S3). Düzeltilmezse İHA'lar 30 m alçakta çizilir ve kalkıştaki İHA arazinin içinde görünür.

Uygulanan yöntem: **home'a göre yükseklik** (K13).

```
h_elipsoit = zemin_elipsoit(home) + alt_rel
```

- `zemin_elipsoit(home)`, home konumunda Cesium arazisinden bir kez örneklenir (`sampleTerrainMostDetailed`) ve İHA başına saklanır. Home değişirse yeniden örneklenir.
- Bu yöntem kalkış noktasını araziyle tam oturtur. Uzakta İHA'nın kendi arazi verisi ile Cesium arazisi arasındaki birkaç metrelik fark kabul edilir.
- Düz arazide (B ve C) `zemin = 0` olur ve görüntü kendi içinde tutarlıdır.
- Henüz yok: `alt_msl + N(geoit) − h_elipsoit` farkı 20 m'yi aşınca kartta soluk bir "irtifa dayanağı uyuşmuyor" notu. S3 doğrulandıktan sonra eklenecek.
- Görev noktaları:
  - `altitude-frame=TERRAIN` (araziye göre) ise yükseklik = nokta altındaki arazi (örneklenir) + `alt`.
  - `RELATIVE` ise yükseklik = home zemini + `alt`.

### 4.5 Cesium ion token'ı

- Token `.env` dosyasında tutulur: `CESIUM_ION_TOKEN=...`. `application.properties` içinde `otonom.ui.cesium-ion-token=${CESIUM_ION_TOKEN:}` ile okunur ve `UiProperties` record'una (`otonom.ui.*`) bağlanır.
- `.env.example` dosyasına yalnız boş satır eklenir: `CESIUM_ION_TOKEN=` ve "boşsa 3D düz arazi kullanır" açıklaması. **Gerçek token asla depoya girmez.**
- Arayüz token'ı `GET /api/ui/config` ile alır: `{"cesiumIonToken": "...", "terrainSource": "ION"}`. Yanıt `Cache-Control: no-store` ile döner.
- Bu bir **tarayıcı token'ıdır**: sayfayı açan herkes görebilir. Gizlilik ion tarafında sağlanır:
  - Token yalnız `assets:read` kapsamıyla oluşturulur.
  - Yalnız World Terrain ve görüntü varlıklarına izin verilir.
  - "Allowed URLs" listesine yalnız `http://localhost:8080` (ve sahadaki adres) yazılır.
- Token loglara, hata mesajlarına ve Swagger örneklerine yazılmaz.
- Actuator'ın `env` ve `configprops` uçları açık değildir (`management.endpoints` ayarı yok) ve `/actuator/**` ayrıca YONETICI ister. Bunu bir test doğrular.

### 4.6 Leaflet ile aynı sayfada; bellek

- **İki kap, aynı yer.** `#map` (Leaflet) ve `#map3d` (Cesium) üst üste durur ve aynı anda yalnız biri görünür. Çekmece, kart, alarm yığını ve zaman çubuğu ortak DOM öğeleridir ve iki görünümde de aynı yerde kalır.
- **Geçişte görünüm korunur.** Merkez ve yaklaşık ölçek (Leaflet zoom'u kamera yüksekliğine çevrilir, `scene-logic.js`) ile seçili İHA taşınır.
- **2D'ye dönünce Cesium kapatılmaz, duraklatılır:**
  - `useDefaultRenderLoop = false` ile çizim durur, GPU boşalır.
  - Gizli kaldığı süre 10 dk'yı aşarsa `viewer.destroy()` çağrılır ve sonraki geçişte yeniden kurulur.
- **Bellek tahmini (doğrulanacak):** Cesium motoru, arazi ve görüntü önbelleği tarayıcıya yaklaşık 300–600 MB ekler. Önbellek `tileCacheSize` ile sınırlanır.
  - Leaflet tarafı değişmez.
  - Edge görev yöneticisiyle 1 saatlik ölçüm hâlâ yapılmadı. Kabul ölçütü: 3D'de bir saat sonra bellek 1 GB'ı aşmaz.
- Leaflet bu sürede de canlı veriyle güncellenmeye devam eder (görünmez ama günceldir). İzler ve durum ortak kaynakta tutulur; iki görünüm arasında geçmiş kaybolmaz.

### 4.7 Uçak modeli (glTF) ve yönelim (K12)

**Kaynak ve lisans (2026-12-27'de doğrulandı):**

- Model: CesiumJS deposundaki örnek uçak `Apps/SampleData/models/CesiumAir/Cesium_Air.glb` (586 652 B, tek dosya glb).
  - Kaynak: https://github.com/CesiumGS/cesium/tree/main/Apps/SampleData/models/CesiumAir
  - Sabitlenen sürüm: dosyanın son değiştiği commit `a6f0337f9fe56557c66cb7f6db0f0be422ed593e` (2020-02-03).
- Lisans: deponun `LICENSE.md` dosyası CesiumJS'i **Apache-2.0** ("Copyright 2011-2026 CesiumJS Contributors") ile lisanslar. Ayrı lisanslı içerikler "Third-Party Code" ve örnek uygulama verisi bölümlerinde tek tek listelenir.
  - `CesiumAir` bu listelerde **yok**, yani depo lisansı olan Apache-2.0 kapsamında. Değiştirmeye ve yeniden dağıtmaya izin verir; telif ve lisans bildirimi korunur.
- npm paketinde (`Build/`) bu dosya bulunmuyor. Bu yüzden CDN'den yüklenmez: dosya `core/src/main/resources/static/models/ucak.glb` olarak depoya konur. Yanına `static/models/KAYNAK.md` eklenir: kaynak adresi, commit, lisans adı, "Apache-2.0, CesiumJS Contributors" bildirimi ve yapılan değişiklikler.
- **Görünüm koşulu (DESIGN bölüm 8):** Model, gerçek bir şirketin logosunu ya da renk kimliğini taşımamalı. Aşama 3'te dokuda Cesium logosu ve marka boyası bulundu; doku kaldırıldı ve gövde nötr açık gri yapıldı. Apache-2.0 değişikliğe izin verir, değişiklik `KAYNAK.md`'de yazılıdır (R11).
- **Yedek seçenek (gerekmedi):** Model uygun çıkmasaydı, Khronos `glTF-Sample-Assets` deposunda lisansı modelin kendi README'sinde CC0 ya da Apache-2.0 olarak yazan bir sabit kanatlı model seçilir. Ya da Blender'da basit, dokusuz bir sabit kanatlı model yapılıp bizim tarafımızdan CC0 olarak eklenir. Hangisi seçilirse kaynağı ve lisansı aynı `KAYNAK.md`'ye yazılır.

**Yönelim:**

- `Transforms.headingPitchRollQuaternion(konum, new HeadingPitchRoll(h, p, r))`. Girdiler:
  - `h` telemetri `heading` (0 = kuzey, saat yönünde)
  - `p` telemetri `attitude.pitch` (burun yukarı pozitif)
  - `r` telemetri `attitude.roll` (sağ kanat aşağı pozitif)
- Modelin kendi ekseni (glTF'te ileri yön) ile Cesium'un yerel doğu-kuzey-yukarı çerçevesi arasındaki sabit düzeltme **tek bir yerde**, `scene-logic.js`'te yapılır. Cesium örneklerinde bu düzeltme yön − 90° olarak bekleniyordu; Aşama 3'te Cesium'da çizdirilerek doğrulandı (yunuslama ve yatış işaretleri telemetriyle aynı).
- Bu düzeltme GraalJS testiyle sabitlenir. Testler:
  - Kuzeye uçan model burnunu kuzeye vermeli.
  - 30° sağa yatışta sağ kanat aşağıda olmalı.
  - Tırmanmada burun yukarıda olmalı.
  - Yön 359° → 1° geçişinde model ters dönmemeli.
- **Canlıda:** `/topic/drones` mesajındaki `attitude` alanı kullanılır (zaten yayınlanıyor). 200 ms'lik ara değerleme (bölüm 5) açılara da uygulanır; yön en kısa yaydan değerlenir.
- **Tekrarda:** `roll` ve `pitch` V14 sütunlarından gelir (3.4). 2 Hz örnekler arasında doğrusal ara değerleme yapılır. Sabit kanatlıda yatış girişi yaklaşık 1 sn sürdüğü için dönüşteki yatış görünür kalır.
- **Açılar bilinmiyorsa** (`null`: eski satır, eski adaptör): model düz çizilir, yön yine uygulanır. Kartta ve ipucunda "yatış bilinmiyor" yazar; düz model gerçek yatış gibi sunulmaz.

**Uzaklığa göre gösterim (okunurluk):**

- Kameraya **3 km'den** yakınsa glTF modeli gösterilir; daha uzaktaysa 2D'deki simge (milsymbol APP-6 ya da "Basit ikon", Katmanlar seçimi) billboard olarak gösterilir. Kamera yüksekliği 30 km'yi aşınca simge yerine İHA renginde 8 px nokta çizilir, etiketi kalır.
  - Geçiş `DistanceDisplayCondition` ile yapılır: model [0, 3 km], simge [3 km, 30 km], nokta [30 km, ∞).
  - Eşikler `otonom.ui.model-max-distance-m` ve `icon-max-distance-m` ayarlarından gelir.
- Model küçük bir İHA'nın gerçek boyutunda (yaklaşık 3 m kanat açıklığı) çizilseydi yüzlerce metreden görünmezdi. Bu yüzden `minimumPixelSize: 48` ile yakın mesafede en az 48 px tutulur. Yani model gerçek ölçekten büyüktür; bu, 2D'deki simgenin de ölçeksiz olmasıyla aynı mantık. Yakın mesafede (yaklaşık < 150 m) gerçek ölçeğe döner.
- **Renk ve durum:**
  - Model gövdesi nötr açık gridir; İHA rengi 1 px silüetle (`silhouetteColor`) verilir. Aynı İHA rengi iz, etiket ve listeyle tutarlıdır (ilke 7).
  - Seçili İHA'nın silüeti 2 px `--accent`'tir.
  - Bayat veride model ve silüet %50 opaklığa iner (ilke 6).
  - Alarm rengi modele boyanmaz. Alarm 2D'deki gibi etiket ve listede anlatılır (renk yalnız durum için, gereksiz renk yok).
- Etiket bloğu (`IHA-2 / 098m / 22`) üç gösterim biçiminde de aynı kalır.

## 5. Performans

Hedef donanım: RTX 3050 dizüstü bilgisayar, Edge, 1366×768 ve 1920×1080.

| Ölçü | Hedef / sınır |
|---|---|
| Kare hızı | Serbest kamerada ≥ 30 fps; 1080p'de hedef 60 fps |
| Çizim modu | `requestRenderMode: true`: yalnız veri ya da kamera değişince çizilir. Canlıda 5 Hz (`/topic/drones` 200 ms), tekrar oynarken her kare. Dizüstünde ısıyı ve pili korur. |
| İHA | En fazla 20 (FLEET_SIZE varsayılanı 10). İHA başına: model, simge ve nokta (uzaklığa göre yalnız biri çizilir), etiket, irtifa çizgisi, iz, home işareti, RTL halkası. |
| Model | Tek glb (586 KB), bir kez yüklenir ve bütün İHA'lar paylaşır. Dokusuz ya da düşük dokulu; 20 örnek RTX 3050'de sorun değil. Modelin yönelimi (quaternion) yalnız yeni veri gelince hesaplanır, her karede değil. |
| İz | Varsayılan son 5 dk (2D'de 10 dk). 1 sn ya da 5 m'de bir nokta, İHA başına en fazla 3000 nokta. Soluklaşma için 10 parçalı `PolylineCollection` kullanılır; entity başına bir parça değil. |
| Rota | İHA başına en fazla 100 nokta (sözleşme sınırı). Tek polyline ve numaralı küçük noktalar. |
| Bölgeler | Bugün 8 kalıcı bölge, 383 köşe. Basitleştirilmiş poligonlar; köşe sayısı 2000'i aşarsa uzaktan sadeleştirilir. |
| Silindirler | Yalnız etkin çarpışma alarmında; en fazla çift sayısı × 2. |
| Arazi kalitesi | Normal: `maximumScreenSpaceError` 2. Düşük kalite: 4 ve `resolutionScale` 0,75. Gölge, sis ve atmosfer kapalı. |
| Canlı hareket | 200 ms arayla gelen konumlar bir aralık (200 ms) geriden ara değerlemeyle çizilir. Takip kamerasında titreme olmaz; 200 ms gecikme bayatlık eşiklerinin çok altında. |

**Donanım hızlandırma kapalıysa:**

- 3D açılmadan önce `failIfMajorPerformanceCaveat: true` ile bir WebGL2 bağlamı denenir. Yazılımla çizim (SwiftShader, Microsoft Basic Render) bu denemede reddedilir.
- Deneme başarısızsa `3D` düğmesi pasif olur ve sebebini söyler (DESIGN ilke 5): "3D kullanılamıyor: tarayıcıda donanım hızlandırma kapalı (Edge → Ayarlar → Sistem → Grafik hızlandırmayı kullan)". 2D etkilenmez.
- Hızlandırma açık ama 10 sn boyunca medyan kare hızı 20 fps'nin altındaysa bir bildirim (toast) çıkar: "3D yavaş: DÜŞÜK KALİTE'ye geçildi". Ayar Katmanlar'dan geri alınabilir.
- Çift GPU'lu dizüstünde Edge tümleşik GPU'yu seçebilir. Katmanlar'da kullanılan GPU adı (`WEBGL_debug_renderer_info`) soluk olarak yazılır. Düşük performansta toast, "Windows grafik ayarlarından Edge için Yüksek performans" seçilmesini önerir.

## 6. Arayüz tasarımı (`docs/DESIGN.md` ile uyum)

### 6.1 Yerleşim

- **`2D | 3D` geçişi** haritanın sağ üst köşesinde, iki parçalı bir düğmedir: 32 px yükseklik, büyük harf 12 px/700, seçili parça `--bg-2` zemin ve `--accent` alt çizgi. Alarm yığını bunun altından başlar (+40 px). Kısayol `V` (K8).
- **Zaman çubuğu** (yalnız tekrar modunda) haritanın alt kenarında, ray hariç tam genişliktedir; 56 px yüksekliğinde, `--bg-1` %92 zemin ve 1 px `--line` kenarlıkla çizilir. Seçili İHA kartı çubuğun üstüne kayar.
  - 1366×768'de üst şerit, çubuk ve kart sonrası harita yüksekliği yaklaşık %80 kalır, %70 kuralı korunur. Ölçülen: tekrar açık, çekmece ve kart kapalıyken %77 (bölüm 8, Aşama 2).
- **Tekrar modu belli olur:**
  - Üst şeritte süren operasyon etiketinin yanında vurgu rozeti (`--accent-strong` zemin, beyaz metin) `TEKRAR`, yanında mono saat `21:14:32 · T+00:14:32`.
  - Haritanın üstünde ince bir şerit: "Tekrar: Şafak Operasyonu — canlı veri değil". Yanında hayalet düğme `CANLIYA DÖN`.
  - Canlı operasyonun lime etiketi yerinde kalır. Tekrar edilen operasyon lime **almaz**, süren operasyon olsa bile (lime ekranda en fazla bir yerde).

### 6.2 Zaman çubuğu

- **Soldan sağa:**
  - Oynat/duraklat (birincil; panelde tek dolgulu düğme)
  - `−10 SN`, `+10 SN` (hayalet)
  - Hız seçimi `×1 ×4 ×10` (çerçeveli, seçili parça `--bg-2`)
  - Mono saat
  - Çubuk
  - `CANLIYA DÖN` (yalnız süren operasyonda)
- **Çubuğun içi:**
  - Operasyon aralığı `--line` zeminle çizilir.
  - Duraklatma aralıkları `--bg-2` dolguyla gösterilir.
  - Oynatma başı 2 px `--accent` dikey çizgidir.
  - Verinin yüklü olduğu kısım biraz daha açık tonla gösterilir.
- **İşaretler:**
  - Alarm: seviye renginde (`--warn` / `--crit`) 2×12 px çentik. Renk yalnız durumu anlatır (ISA-101).
  - Durum değişikliği (başlat, duraklat, devam, tamamla, iptal): `--text-3` nötr çentik.
  - Komutlar varsayılan olarak gösterilmez; Katmanlar'dan açılabilir, nötr renkle.
  - Üst üste binen işaretler birleştirilir; en yüksek seviye görünür, ipucunda `+N` yazar.
  - İşaretin ipucu: `21:14:32 · IHA-3 · Yasak bölge ihlali` (mono saat).
  - Tıklanınca oynatma başı olaydan **5 sn önceye** gider ve oynatma duraklar (K5). İki İHA'lı alarmda iki İHA kadraja alınır, küçük numaralı olan seçilir (2D'deki kuralla aynı).
- **Klavye** (yalnız tekrar modunda; mevcut kısayollarla çakışmasın diye):
  - `P` oynat/duraklat
  - `←` / `→` ±10 sn, `Shift` ile ±60 sn
  - `[` / `]` hız düşür/artır
  - `Space` canlı kritik alarm onayı olarak kalır; tekrarda oynat/duraklat **değildir** (K8).
- Yanıp sönme yok. Tekrardaki alarmlar yanıp sönmez; yalnız canlı ve onaylanmamış kritik alarm yanıp söner.

### 6.3 3D semboloji ve renk

- **Renkler.** Renkler CSS değişkenlerinden çalışma anında okunur (`getComputedStyle` → `Cesium.Color.fromCssColorString`); kodda hex yazılmaz. Tema değişince yeniden okunur.
- **Sahne zemini.** DESIGN bölüm 8 "yıldız alanı dokusu" yasaklıyor; Cesium'un varsayılan gökyüzü kutusu ise yıldız alanıdır.
  - `skyBox: false`, `sun`/`moon` kapalı, `skyAtmosphere` kapalı ya da çok soluk.
  - Arka plan `--bg-0`. Işık ve gölge efekti yok.
- **Görüntü katmanı.** Koyu temada `ImageryLayer` doygunluk/parlaklık ayarlarıyla soluklaştırılır (yaklaşık saturation 0,35, brightness 0,6). Bu, 2D'deki CSS filtrenin karşılığıdır: uydu görüntüsü semboloji ile yarışmamalı. **Sonradan değişti:** bu görünüm artık Katmanlar'daki "Arazi rengi" seçiminin `SÖNÜK` seçeneğidir; varsayılan `DOĞAL` görüntüyü kendi renkleriyle gösterir (DESIGN bölüm 6).
- **İHA:**
  - Yakında sabit kanatlı glTF modeli kullanılır; model yön, yunuslama ve yatışla döner (4.7, K12).
  - 3 km'den uzakta 2D'deki milsymbol (APP-6) simgesi billboard olarak gösterilir ("Basit ikon" seçimi de geçerli); 30 km'den uzakta İHA renginde nokta. Uzakta da 2D ile aynı simge kullanılır (ilke 7).
  - Etiket bloğu 2D'deki gibi: `IHA-2 / 098m / 22`.
  - Arazi arkasında kalan İHA da görünür kalır. Simge ve noktada `disableDepthTestDistance` kullanılır; model için arazi arkasındayken aynı konumda simge gösterilir. Hepsi %50 soluklaşır ve etikete `(arazi arkasında)` eklenir (K7).
- **İrtifa çizgisi.** İHA'dan araziye 1 px dikey çizgi, İHA renginde %60 opaklıkla. Yere değdiği yerde küçük içi boş daire (gölge noktası) var. Etiketin altına `98 m AGL` değil, home'a göre irtifa yazılır (2D ile aynı değer). Arazi verisi varsa ipucunda yerden yükseklik de gösterilir.
- **Hız vektörü.** 2D'deki gibi 30 sn'lik yol; `vn/ve/vd` ile tırmanma ve alçalma da gösterilir.
- **Geçilen yol** İHA renginde, soluklaşan çizgiyle çizilir. **Planlı rota** DESIGN bölüm 6'daki gibi: aktif bacak düz, gelecek bacaklar kesikli, tamamlananlar soluk; numaralı noktalar kendi irtifalarında ve yere inen soluk çizgiyle.
- **Geofence hacimleri:**
  - Taban ile tavan arasında dikey prizma: `PolygonGraphics` ile `height`=taban, `extrudedHeight`=tavan ve `RELATIVE_TO_GROUND` (ya da `MSL` için mutlak yükseklik).
  - Dolgu bölge renginde %18 (kalıcı `--zone-perm`, geçici `--zone-temp`, görev `--zone-mission`). Etkin olmayan bölgeler gri.
  - Kesikli kenar, alt ve üst halkada `PolylineDashMaterial` ile çizilir. Windows/ANGLE'da poligon kenar çizgisi 1 px'e sınırlı, bu yüzden kenarlar ayrı polyline olarak çizilir.
  - Tavan yoksa hacim 1500 m'ye kadar çizilir, üst halka çizilmez ve etiket "Tavan yok" der. Sınırsızlık gizlenmez.
  - Otopilot sınırları ince siyah/beyaz kesikli, yerde.
- **Çarpışma koruma silindirleri:**
  - Yalnız etkin `COLLISION_RISK` alarmındaki çift için çizilir. Normal durumda hiçbir şey çizilmez (DESIGN bölüm 6).
  - Her iki İHA'nın çevresinde: UYARI'da yarıçapı `warn-horizontal-m` (150 m) ve yüksekliği 2 × `warn-vertical-m` (±20 m) olan silindir, `--warn` renginde, dolgu %8 ve kenar çizgisiyle.
  - KRİTİK'te içte `critical-*` (50 m, ±15 m) `--crit` silindir eklenir; dıştaki uyarı silindiri kesikli kalır.
  - Çift arasındaki çizgi, ◇ ve etiketler 2D'deki gibi ama 3D konumlarında.
  - Eşikler yeni bir ayar ucundan okunur (`/api/ui/config` içinde `conflict` bölümü); arayüzde sabit yazılmaz.
  - Katmanlar'da "Koruma silindirleri: her zaman" seçeneği var (varsayılan kapalı). Açılırsa silindirler `--text-3` nötr kenarla çizilir.
- **Tahmini düşme noktası.** 2D'deki kurallar aynen geçerli, yalnız `returnBattery.impactPoint` varken çizilir. Araziye oturan `--crit` X ve kesikli belirsizlik dairesi; İHA'dan noktaya, süzülme yolunu gösteren eğik `--crit` kesikli çizgi; `Tahmini düşme ±300 m` etiketi. "Tahmini" kelimesi hiç düşmez.
- **Home ve RTL:**
  - Home: yerde küçük ev simgesi (`i-home` çizgi ikonu), nötr renk.
  - RTL irtifası biliniyorsa: home'dan RTL irtifasına soluk dikey çizgi ve o irtifada `loiter-radius-m` (80 m) yarıçaplı ince halka, İHA renginde %40. Etiket `RTL 130 m`.
  - Kademeli irtifalar (100/130/160 m…) üst üste halkalar olarak görünür; ayrılmanın görülmesi amaçlanır.
  - RTL irtifası bilinmiyorsa halka çizilmez, kartta "RTL irtifası bilinmiyor" yazar.
- **Bayat veri.** Simge, etiket, irtifa çizgisi ve iz soluklaşır (opaklık 0,5). Etikete `son veri: 12 sn önce` eklenir (ilke 6).

### 6.4 Kamera modları

Katmanlar çekmecesinde ve 3D görünümün sağ üstündeki geçişin altında, üç parçalı bir seçimle değiştirilir. Kısayol `C` sırayla geçer (K8).

1. **Serbest (varsayılan).** Cesium'un yörünge kamerası. Fare ile döndürme, eğme ve yakınlaştırma.
2. **İHA'yı takip et.** Seçili İHA'nın 300 m arkasından ve 120 m üstünden, uçuş yönüne bakan kovalama kamerası (`lookAtTransform`). Kullanıcı takip sırasında çevresinde döndürebilir.
   - Seçim kalkarsa ya da `Esc`'ye basılırsa Serbest'e dönülür.
   - İHA LOST olursa kamera son konumda kalır ve etiket bayat gösterilir.
   - Tekrarda da çalışır.
3. **Tepeden.** Kuzey yukarıda, dik bakış (eğim −90°). Arazi gölgelendirmesiyle 2D'ye en yakın görünüm. Döndürme kapalı.

Haritaya tıklama gerektiren eylemlerden GOTO hedefi seçme ve görev noktası ekleme, Aşama 4'ten beri 3D'de de çalışır: arazide tıklanan nokta alınır, onay 2D'dekiyle aynıdır. Arazi verisi yoksa pasiftir ve sebebini söyler. Bölge çizme ile görev noktasını taşıma, silme ve irtifasını değiştirme 2D'de yapılır.

## 7. Riskler ve açık sorular

### Riskler

| # | Risk | Etki | Önlem |
|---|---|---|---|
| R1 | `map.js` uzun ve Leaflet'e sıkı bağlı; canlı/tekrar ayrımı ve 3D çizimci onu değiştirdi. | Gerileme (regresyon) | Aşama 2'de yalnız **veri kaynağı** soyutlandı; Leaflet çizim kodu taşınmadı. |
| R2 | Geoit/elipsoit farkı (yaklaşık 30 m) | İHA arazinin içinde ya da havada görünür | Home'a göre yükseklik (4.4) ve uyuşmazlık notu |
| R3 | ion kotası ya da internet kesintisi | 3D'de arazi kaybolur | Otomatik B/C'ye düşüş, kalıcı "Arazi yok" uyarısı, ileride seçenek D |
| R4 | OSM karo politikası (3D çok karo ister) | Erişim engeli | B yalnız yedek; varsayılan A ya da C. Kendi karo sunucusu kapsam dışı. |
| R5 | Uzun operasyonda veri boyutu (4 sa, 10 İHA, 10 Hz = 1,44 milyon satır) | Yavaş yanıt, bellek | 2 Hz parçalar, örnek sınırı, `(drone_id, ts)` indeksi. Aşama 1'de ölçüldü: 5 dk'lık parça İHA başına 14 ms, 10 İHA için ≈ 150 ms (hedef < 300 ms; bölüm 8). |
| R6 | Geofence kalıcı siliniyordu, görev düzenlenebiliyor | Tekrar geçmişi yanlış gösterir | Kapandı: `deleted_at` (V15, K2); rota görevden değil komuttan |
| R7 | Telemetri saklama politikası yok (722 MB / 2 ay) | Disk dolar; tekrar eski veriye bağlı | Sonraki iş (K14, bölüm 9) |
| R8 | Dizüstünde tümleşik GPU seçilmesi, yazılımla çizim | 3D kullanılamaz ya da yavaş | 5. bölümdeki algılama ve uyarılar |
| R9 | Başsız Edge'de WebGL yazılımla çizilir | 3D testleri gerçek GPU'yu temsil etmez | Başsız testte bir test bayrağı (`?gl=software`) ile yazılım çizimine izin verilir; donanım-kapalı yolu da ayrıca test edilir. Performans elle ölçülür. |
| R10 | Cesium aylık sürüm çıkarıyor, API değişebiliyor | Yükseltmede kırılma | Sürüm sabit; yükseltme ayrı bir iş, kontrol listesiyle |
| R11 | `Cesium_Air` dokusunda marka logosu ve boya vardı (DESIGN bölüm 8) | Marka kimliği kullanımı | Kapandı: doku kaldırıldı, gövde nötr açık gri (4.7) |
| R12 | Yön, yatış ya da yunuslama işareti ters (eksen düzeltmesi hatası) | Uçak ters yatar ya da ters yöne bakar; operatör yanlış okur | Düzeltme tek yerde (`scene-logic.js`) ve bilinen açılarla GraalJS testinde sabit; SITL'de bilinen bir dönüşle elle karşılaştırma |

### Açık sorular (doğrulanacak bilgiler)

- **S1.** Cesium ion ücretsiz hesabının kotası (arazi ve görüntü istekleri) ve bitirme projesi için kullanım koşulları. ion sitesinden okunmalı; bu belgede doğrulanmadı.
- **S2.** ion dışı uydu görüntüsü kaynaklarının lisansları (Esri, Sentinel-2 cloudless).
- **S3.** Elazığ'da EGM96 geoit yüksekliğinin kesin değeri. Kontrol notu (4.4) için küçük bir tablo mu, sabit bir değer mi kullanılacak?
- **S4.** Sahadaki ağ: internet yoksa seçenek D'nin (kendi arazimiz) önceliği.
- **S5.** Telemetri saklama ve özetleme politikası: K14 ile sonraki işe bırakıldı.

## 8. Uygulama aşamaları

Dört aşama da bitti. Aşağıdaki listeler planın kendisidir; uygulamada değişenler bölüm 10'daki "netleşenler" başlıklarındadır.

Her aşama kendi başına çalışır, test edilir ve ayrı commit'lenebilir. Her aşamanın sonunda `./mvnw test`, ilgili `*JsTest` dosyaları ve başsız Edge kontrolü çalıştırılır, DESIGN kontrol listesi raporlanır.

### Aşama 1 — Tekrar verisi ve API'si (yalnız sunucu) — uygulandı (2026-12-27)

- **Değişen / eklenen dosyalar:**
  - Yeni migration `V14__telemetry_replay_fields.sql`: `vn`, `ve`, `vd`, **`roll`, `pitch`** (K12), `home_lat`, `home_lon`, `home_alt_msl`, `terrain_height`, `mission_seq`, `rtl_altitude_m`. Hepsi boş olabilir; eski satırlar ve eski adaptör mesajları `null` bırakır.
  - `telemetry/persistence/TelemetryEntity`, `telemetry/mapper/TelemetryMapper`: `velocity.vn/ve/vd`, `attitude.roll/pitch`, `home.*`, `status.missionSeq`, `simFaults.rtlAltitudeM` (K6: gerçek sistemde Aşama 4'te `status.rtlAltitudeM`). `terrain_height` yalnız `terrainStatus = OK` iken yazılır.
  - `operation/service/OperationEventSummary` (metinler sabitlere taşındı) ve yeni `OperationEventKinds` (özetten alarm türünü ve durum eylemini geri çıkarır; bölüm 10'daki "netleşenler").
  - Yeni paket `replay/`: `api/ReplayController`, `dto/Replay*Dto` ve `ReplayMarkerType`, `service/ReplayService` (pencere, sınırlar, örnek bütçesi), `service/ReplayTimeline` (veritabanısız: üyelik, duraklatmalar, işaretler, rotalar), `service/ReplayFormat` (sütunlar, yuvarlama), `persistence/ReplayRepository` (`NamedParameterJdbcTemplate`, `date_bin` + `DISTINCT ON`).
  - `config/ReplayProperties`, `config/ReplayConfig`; `application.properties` içine `otonom.replay.*` ve JSON için `server.compression.*` (K4).
  - `api/ApiExceptionHandler`: geçersiz sorguda 400, başlatılmamış operasyonda 409 (Türkçe); README uç noktalar tablosu.
- **Testler:**
  - `ReplayPersistenceTest` (gerçek PostGIS, İHA 9501–9504, sonunda silinir): özet (üyelik aralıkları, duraklatma, alarm işaretleri ve seviyeleri, pencere kenarına konan "tamamlandı" işareti, rotalar, home değişimi); 2 Hz'de kova başına en yeni satır; 10 sn'lik boşluğun doldurulmaması; ardışık pencerelerin aynı kovaları vermesi; İHA'nın yalnız üyelik aralığında görünmesi; HTTP üzerinden 200/400/404/409 ve Türkçe `detail`; `TelemetryListener.onBatch` doğrudan çağrılarak yeni sütunların yazılması (sağ dönüşte `roll = +25`) ve eski mesajda `null` kalması.
  - `ReplayTimelineTest`, `ReplayFormatTest` (birim), `OperationEventKindsTest` (özet üreticiyle gidiş-dönüş), `TelemetryMapperTest`'e üç yeni test.
  - Sorgu süresi gerçek tabloda ölçüldü (1,78 milyon satır, `EXPLAIN ANALYZE`, salt okunur işlem): 1 İHA'nın 1 saati 2 Hz'de 87 ms (36 003 satır okunur, 7 200 döner); 5 dakikalık parça İHA başına 14 ms. 10 İHA'lık 5 dk parça ≈ 150 ms, R5 hedefinin (< 300 ms) altında. Sentetik 1,44 milyon satır ayrıca üretilmedi: gerçek tablo daha büyük ve aynı indeksi kullanıyor.
- **Kullanılabilirlik:** API Swagger'dan denenebilir. Arayüz bu aşamada değişmedi. Tekrar özetindeki bölgeler (`zones`) Aşama 4'te V15 ile geldi.

### Aşama 2 — 2D'de tekrar — uygulandı (2026-12-27)

- **Değişecek dosyalar:**
  - Yeni `js/replay-logic.js` (saf mantık): saat (oynat, duraklat, hız, sarma, sınırlar), sütunlu izde ikili arama ve ara değerleme (yön için en kısa yay), parça planı, işaret birleştirme, tekrar zamanına göre bayatlık
  - Yeni `js/replay.js` (zaman çubuğu, veri yükleme, mod geçişi)
  - `js/map.js` (veri kaynağı soyutlaması `live`/`replay`, komutların pasifleşmesi, bayatlığın tekrar zamanına bağlanması)
  - `js/operations.js` (`TEKRAR` düğmesi: başlatılmış her operasyonda, biten ve süren)
  - `index.html`, `css/map.css` (zaman çubuğu, `TEKRAR` rozeti, tekrar şeridi)
- **Test:**
  - Yeni `ReplayLogicJsTest` ve `replay-logic.test.js` (GraalJS): ×10 hızda sınırda durma, geri sarma, boşlukta ara değerleme yapılmaması, 359°→1° yön geçişi, parça planı, işaret birleştirme.
  - Başsız Edge kontrolü: Aşama 1'deki sentetik operasyon açılır; işaret sayısı doğrulanır; işarete tıklanınca saat 5 sn önceye gider ve İHA işareti doğru konuma taşınır; komut düğmeleri pasif ve sebepli; canlı alarm yığını görünür; `CANLIYA DÖN` canlıya döndürür; konsolda hata yok; 1366×768'de harita oranı ölçülür.

- **Uygulama (2026-12-27):**
  - `js/replay-logic.js` Leaflet'i ve DOM'u bilmez; oturum (`createSession`) saati, istenecek parçaları, ara değerlenmiş durumları, izleri, rotaları ve etkin alarmları verir. Aşama 4'te 3D aynı oturumu kullanır.
  - `js/map.js` iki kaynak tutar (`live`, `replayed`). Canlı kaynak tekrar sırasında da güncellenir ama gizlidir; çıkınca harita konumu, yakınlaştırma ve seçili İHA da geri gelir.
  - Tekrarda kapalı olanlar: İHA komutları, görev başlatma ve atama, operasyon durum düğmeleri ("Tekrar modunda komut verilemez — CANLIYA DÖN"), bölge çizme/değiştirme/silme. Görev düzenleme ve canlı alarmı onaylama açıktır.
  - Canlı alarm kartları tekrarda `CANLI` rozeti taşır; başlığına tıklamak tekrarı kapatıp İHA'nın canlı konumuna gider.
  - Bölgeler Aşama 4'ten (V15) beri tekrar edilen andaki hâliyle çizilir. Yerden yükseklik, GPS, hava hızı ve otopilot bölgeleri kaydedilmediği için kartta "—" görünür; çarpışma satırı "tekrarda tahmin yok" der.
  - Alarmın onayı ve kapanışı çubukta işaretlenmez (olay günlüğünde vardır). Birleşen işaret, en yüksek seviyeli olayın 5 sn öncesine gider.
  - Süren operasyonda oynatma başı son kayda gelince durmaz, yeni kayıtları bekler. Biten operasyonun sonunda durur; `OYNAT` baştan başlatır.
  - Ölçüm: 1366×768'de tekrar açık, çekmece ve kart kapalıyken harita ekranın %77'si.

### Aşama 3 — 3D temel görünüm (canlı) — uygulandı (2026-12-27)

- **Değişecek dosyalar:**
  - Yeni `config/UiProperties`, `api/UiConfigController` (`/api/ui/config`: token ve çarpışma eşikleri)
  - `.env.example` (boş `CESIUM_ION_TOKEN=`), `application.properties`
  - Yeni `js/scene-logic.js` (saf mantık: home'a göre yükseklik, Leaflet zoom'u ↔ kamera yüksekliği, iz seyreltme, takip kamerası konumu, kaynak seçim kuralı A→B→C, GPU/fps uyarı kararı, telemetri açılarından model yönelimi ve eksen düzeltmesi, açı ara değerlemesi, uzaklığa göre model/simge/nokta seçimi)
  - Yeni `js/view3d.js` (Cesium çizimcisi: tembel yükleme, İHA modeli/simgesi/noktası, irtifa çizgileri, izler, rotalar, home, kamera modları, donanım algılama)
  - Yeni `static/models/ucak.glb` (4.7'deki commit'ten `Cesium_Air.glb`; gerekirse dokusu nötrleştirilmiş) ve `static/models/KAYNAK.md` (kaynak, commit, Apache-2.0 bildirimi, yapılan değişiklikler)
  - `index.html`, `css/map.css`, `js/layout.js` (2D/3D geçişi, `V`/`C` kısayolları), `js/map.js` (ortak kaynağı 3D'ye de verme)
- **Test:**
  - `SceneLogicJsTest` (GraalJS); yönelim testleri 4.7'de: kuzeye burun, 30° sağ yatışta sağ kanat aşağı, tırmanmada burun yukarı, 359°→1° geçişinde ters dönmeme, açılar `null` iken düz model; uzaklık eşiklerinde doğru gösterim.
  - `UiConfigControllerTest`: token boşken `terrainSource` düz; token loglarda yok; actuator `env` kapalı.
  - Başsız Edge kontrolü: donanım-kapalı yolda 3D düğmesi pasif ve sebepli; test bayrağıyla yazılım çiziminde 3D açılır, `view3d.stats()` beklenen sayıda varlık döner, yakın kamerada model, uzak kamerada simge sayılır, modelin yatışı ve yunuslaması canlı `attitude` ile değişir, 2D↔3D geçişinde seçili İHA korunur, yıldız alanı yok, konsolda hata yok.
  - Elle (RTX 3050): 1366×768 ve 1080p'de fps ve bir saatlik bellek ölçümü (hâlâ yapılmadı).

### Aşama 4 — 3D güvenlik katmanları ve 3D'de tekrar — uygulandı (2026-12-27)

- **Değişecek dosyalar:**
  - Yeni migration `V15__geofence_altitude.sql` (taban, tavan, dayanak; K2: `deleted_at`)
  - `geofence` DTO, servis ve içe aktarma (OSM bölgeleri için varsayılan taban/tavan)
  - `js/geofences.js` (Bölgeler çekmecesinde TABAN / TAVAN alanları)
  - `js/view3d.js` (bölge hacimleri, koruma silindirleri, düşme noktası, RTL halkaları, tekrar kaynağının 3D'ye bağlanması: model tekrarda V14'teki `roll`/`pitch` ile yatar ve yunuslar; Cesium saati tekrar saatinden sürülür)
  - `docs/contracts` ve adaptör şeması (K6: `status.rtlAltitudeM`, geriye uyumlu)
- **Test:**
  - Gerçek PostGIS'e karşı geofence irtifa testleri (null taban/tavan, MSL/AGL, yumuşak silmenin tekrarda görünmesi).
  - `scene-logic` testleri: silindir boyutları ve eşiklerin ayardan gelmesi, tavanı olmayan hacim.
  - Başsız Edge kontrolü: çarpışma alarmı olan sentetik tekrarda silindir yalnız alarm aralığında görünür; normal durumda silindir ve düşme noktası çizilmez; 2D ve 3D'de aynı tekrar anı aynı konumu gösterir; sentetik telemetrideki bilinen bir sağ dönüşte (roll +25°) tekrar sırasında modelin yatışı bu değere eşit; `roll` boş olan eski satırlarda model düz ve "yatış bilinmiyor" yazılı.

## 9. Kapsam dışı (sonra)

- 3D'de bölge çizme ve görev noktalarını taşıma, silme (hedef seçme ve nokta ekleme Aşama 4'te geldi)
- Bölge taban ve tavanının alarmda, rotada ve otopilot sınırlarında dikkate alınması
- Tekrarın video ya da KML/CZML olarak dışa aktarılması
- İHA tipine göre farklı modeller (ilk sürümde bütün filo tek sabit kanatlı model)
- Kanatçık ve dümen gibi hareketli yüzeylerin canlandırılması
- Kendi arazi ve görüntü sunucusu (seçenek D)
- Tekrarda çarpışma tahmini ve düşme noktası (geometri saklanmıyor)
- **Sonraki iş: telemetri saklama politikası (K14).** Bugün veri hiç silinmiyor (722 MB / 2 ay). Örneğin 30 günden eski telemetri 1 Hz'e indirilip ham veri silinebilir. Tekrar bu durumda eski operasyonları 1 Hz ile oynatır.

## 10. Kararlar (onaylandı, 2026-12-27)

| # | Konu | Karar |
|---|---|---|
| K1 | Varsayılan arazi ve görüntü kaynağı | ion varsayılan (seçenek A). Token `.env`'deki `CESIUM_ION_TOKEN`'dan okunur. Token yoksa ya da ion'a ulaşılamazsa 4.3'teki otomatik düşüş: düz arazi + OSM (B), o da olmazsa NaturalEarthII (C). |
| K2 | Geofence irtifası ve geçmişi | V15'te `floor_m`, `ceiling_m`, `altitude_ref`; varsayılan dayanak **AGL**. OSM bölgeleri: taban 0, tavan yok. Silme `deleted_at` ile yumuşak silmeye döner. Tekrarda o andaki bölgeler (o an geçerli ve henüz silinmemiş olanlar) görünür. |
| K3 | V14 telemetri sütunları | `vn, ve, vd, roll, pitch, home_lat, home_lon, home_alt_msl, terrain_height, mission_seq, rtl_altitude_m`. Disk artışı (yaklaşık %20) kabul edildi. |
| K4 | Oynatma örneklemesi | Oynatma 2 Hz + ara değerleme. Genel bakış 1 / 0,2 Hz; 10 Hz yalnız istekle. Gzip sıkıştırması (`server.compression`) açılır (öneriyle kapatıldı; ayrıca sorulmadı). |
| K5 | Alarm işaretine tıklama | Olaydan 5 sn önceye git ve duraklat. |
| K6 | Gerçek sistemde RTL irtifası | Telemetri sözleşmesine geriye uyumlu `status.rtlAltitudeM` eklenir; adaptör `RTL_ALTITUDE`/`ALT_HOLD_RTL`'yi zaten okuyor. V14'teki `rtl_altitude_m` Aşama 1'den itibaren simülasyonda `simFaults.rtlAltitudeM`'den dolar. Aşama 4'ten beri adaptör alanı yayınlar, core okur; alan `edge-adapter/README.md` ve komut sözleşmesinde yazılıdır. |
| K7 | Arazi arkasındaki İHA | Soluk ama görünür, `(arazi arkasında)` etiketiyle. |
| K8 | Kısayollar | `V` 2D/3D, `C` kamera, tekrarda `P` oynat/duraklat, `←/→` ±10 sn (`Shift` ±60 sn), `[ ]` hız. `Space` canlı alarm onayında kalır. |
| K9 | Tahmini düşme noktası tekrarda | İlk sürümde yok (öneriyle kapatıldı; ayrıca sorulmadı). İstenirse `HOME_UNREACHABLE` alarmına nokta yazılması ayrı bir iştir. |
| K10 | Cesium'un yükleneceği yer | jsDelivr, sabit 1.148.1, mevcut kütüphaneler gibi. Çevrimdışı klasör sonra (öneriyle kapatıldı; ayrıca sorulmadı). |
| K11 | Tekrar sırasında canlı alarmlar | Alarm yığını ve rozet canlı kalır ("CANLI" etiketiyle), komutlar pasif (öneriyle kapatıldı; ayrıca sorulmadı). |
| K12 | 3D'de İHA'lar | Sabit kanatlı glTF modeli. Yön, yunuslama ve yatışla döner; 3 km'den uzakta simge, 30 km'den uzakta nokta (4.7). Model `Cesium_Air.glb` (CesiumJS deposu, commit `a6f0337f…`, Apache-2.0); kaynağı `static/models/KAYNAK.md`'ye yazılır. V14'te `roll` ve `pitch` saklanır; tekrarda da yatış görünür. |
| K13 | Yükseklik dayanağı | Home zeminine göre: `h_elipsoit = zemin_elipsoit(home) + alt_rel` (4.4). Geoit kontrol notu, S3 doğrulandıktan sonra eklenir. |
| K14 | Telemetri saklama süresi | Şimdilik yok. Sonraki iş olarak ayrıldı (bölüm 9, R7). |

Not: K4'teki sıkıştırma, K9, K10 ve K11 sorularda ayrıca sorulmadı; belgedeki önerileriyle kapatıldı. Değiştirilmek istenirse bu tabloda güncellenir.

### Aşama 1'de uygulanırken netleşenler

- **Alarm işaretinin türü.** `operation_event` ALARM satırları türü (oluştu, kritiğe yükseldi, onaylandı, kapandı) ayrı bir alanda tutmuyor; özet metninde tutuyor. Özeti üreten `OperationEventSummary`, bu metinden türü geri çıkaran bir çözümleyici de sunar. İkisi aynı sınıfta durur ve gidiş-dönüş testiyle birbirine bağlıdır. Böylece şema ve sözleşme değişmez.
  - Oluşma işaretinin seviyesi: tek İHA'lı alarmda özetten ("Kritik alarm" / "Uyarı") okunur. İki İHA'lı alarmda "oluştu (kritik)" KRİTİK demektir; bunu söylemeyen satırda (uyarı olarak açılan ya da bu ek gelmeden yazılmış alarm), sonradan kritiğe yükselme olayı varsa UYARI, yoksa alarmın kayıtlı seviyesi kullanılır.
- **Tekrarın bölgeleri** (`zones`) Aşama 4'e, V15 ile birlikte taşındı ve orada uygulandı. Bölgeleri tekrarda doğru göstermek `deleted_at` ve irtifa sütunları gerektiriyor (K2). Aşama 1 özeti bölge içermez.

### Aşama 3'te uygulanırken netleşenler

- **Model dokusu.** Gövde dokusunda kuyrukta ve burunda Cesium logosu ile marka boyası vardı. Doku kaldırıldı, gövde nötr açık gri oldu (`static/models/KAYNAK.md`). R11 kapandı.
- **Arazi ile görüntü ayrı ayrı düşer.** ion görüntüsü gelmezse arazi yine ion'dan kullanılır. ion arazisi, tek bir noktanın yüksekliği gerçekten okunabildiyse kullanılır; 10 sn'de okunamazsa düz araziye geçilir. ion'un hata metinleri token'lı adres taşıyabildiği için loglanmaz.
- **`/api/ui/config` alınamazsa** 3D tokensız gibi açılır ve sebebi yazar.
- **Kısayollar** `layout.js`'te değil `view3d.js`'tedir. Takip kamerası açıkken `Esc` önce takibi bırakır.
- **Görev düzenleme** de 3D'de pasiftir. Aşama 4'ten beri tekrar 3D'de de izlenir, hedef seçilir ve görev noktası eklenir; Aşama 3'te bunlar 3D'yi kapatıyordu.
- **Bölgeler ve uyarı çizgileri** Aşama 4'te eklendi. Hız vektörü 3D'de hâlâ yoktur.
- **Kalkış noktası bilinmeyen İHA** ilk görülen konumunun zeminine göre çizilir ve ekranda "yükseklik yaklaşık" notu çıkar.
- **Ölçülmeyenler.** RTX 3050'de fps ve bir saatlik bellek ölçümü yapılmadı. Gerçek ion arazisi ve uydu görüntüsü 2026-12-27'de üç İHA'lı canlı uçuşta, tümleşik GPU'da (Intel UHD) görüldü; README'deki 3D kareler oradandır.

### Aşama 4'te uygulanırken netleşenler

- **Taban ve tavan yalnız gösterilir.** Alarm, rota planlama ve otopilota yüklenen sınırlar bölgeyi her irtifada yasak saymaya devam eder; form ve API bunu söyler. İrtifaya göre alarm ayrı bir iştir ve bir güvenlik kararıdır.
- **MSL bölgeler.** Deniz seviyesinin elipsoit yüksekliği en yakın home'dan bulunur (`zemin(home) − home.altMsl`). Home bilinmiyorsa yalnız yerdeki çevre çizgisi çizilir ve sol üstte söylenir.
- **Hacmin tabanı araziyi izler.** AGL bölgelerde yükseklik tek bir merkezden değil, kenar boyunca en çok 150 m'de bir okunan araziden gelir. `PolygonGraphics` yerine duvar ve kapak geometrisi kullanılır.
- **Tekrarda pasif bölge.** `active` anahtarının geçmişi kaydedilmiyor; tekrar bugünkü değeri kullanır, pasif bölgeyi gri çizer ve bunu söyler.
- **3D'de hedef seçimi eklendi** (bölüm 6.4'ün ilk hâli bunu dışarıda bırakıyordu). NOKTAYA GİT ve görev noktası ekleme `globe.pick` ile araziden alınır; onay, rota önizlemesi ve çakışma uyarısı 2D ile aynı koddan geçer. Arazi verisi yoksa (düz arazi) pasiftir. Arazi karoları yüklenirken ya da gökyüzüne tıklanınca nokta alınmaz ve sebep yazılır. Bölge çizimi ile görev noktasını taşıma, silme ve irtifasını değiştirme 2D'de kalır.
- **`/api/ui/config` alınamazsa** çarpışma eşikleri bilinmez: silindir çizilmez, Katmanlar'da söylenir. Uyarı çizgisi ve etiketleri yine çizilir.
- **Etiketler çakışırsa** bölge ve RTL etiketleri gizlenir; çarpışma ve düşme etiketleri gizlenmez, yukarı ya da aşağı kayar.
- **`status.rtlAltitudeM`** adaptörden gelir; yoksa (eski adaptör) `simFaults.rtlAltitudeM` kullanılır. Kartta RTL irtifası, bilinmiyorsa "bilinmiyor" yazar.
