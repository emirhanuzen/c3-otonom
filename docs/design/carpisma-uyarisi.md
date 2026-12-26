# İHA'lar Arası Çarpışma Uyarısı — Tasarım Belgesi

Durum: Kararlar verildi (bölüm 10), aşama 1–4 uygulandı; aşama 5 (SITL scripti) sırada
Dal: `feat/carpisma-uyarisi`

## 1. Amaç

Bugünkü alarmlar tek bir İHA'nın durumuna bakıyor: batarya, GPS, irtifa, yasak bölge. Hiçbiri İHA'ların **birbirine** göre nerede olduğuna bakmıyor. Aynı bölgede birden fazla sabit kanatlı uçarken, özellikle şu durumlarda gerçek bir çarpışma riski var:

- İki görevin rotaları kesişiyor ve İHA'lar aynı irtifada.
- Operasyon iptalinde ya da tamamlanmasında bütün İHA'lara RTL gidiyor. Hepsi aynı `ALT_HOLD_RTL` irtifasında, birbirinden 30 m uzaktaki evlerin çevresinde dönmeye başlıyor (SITL'de `--auto-offset-line 90,30`).
- Operatör bir İHA'yı GOTO ile başka bir İHA'nın bulunduğu yere gönderiyor.

Bu özellik havadaki her İHA çifti için önümüzdeki 30 sn'yi tahmin eder. İki İHA'nın tehlikeli biçimde yaklaşacağı görülünce, çift başına tek bir alarm verir. İlk sürüm **yalnızca uyarır**. Otomatik kaçınma manevrası açık bir karar olarak bölüm 10'da duruyor.

## 2. Mevcut durum

### 2.1 Alarm motoru (`alarm/service/AlarmEngine`)

- `otonom.alarm.evaluation-interval` (1 sn) aralığıyla çalışır. Her değerlendirmede önce `GeofenceChecker.check(states)` bütün İHA'ları **tek sorguda** yasak bölgelere karşı denetler. Ardından her `AlarmRule` bean'i her İHA'nın `DroneLiveState`'inde çalışır.
- Bir İHA'nın her türden en fazla bir etkin alarmı olur. Anahtar `AlarmKey(droneId, type)`:
  - Etkin alarmı olmayan bir koşul görülürse `AlarmService.raise` yeni alarm açar.
  - Koşulun seviyesi değişirse `updateSeverity` çağrılır. KRİTİK'e çıkışta onay silinir, operatör yeniden onaylar.
  - `clear-after` (3 sn) boyunca görülmeyen koşulun alarmı `clear` ile kapanır. Bu, mevcut tek histerezis.
- **Dondurma:** Bağlantısı ONLINE olmayan bir İHA'nın LINK dışındaki alarmları açılmaz, güncellenmez, kapanmaz; son görülme zamanları ileri kaydırılır. Bağlantı geri geldiği ilk değerlendirmede de donmuş sayılır. Böylece koşul, taze veriyle tam bir `clear-after` süresi almadan kapanmaz. `GeofenceChecker` sorgusu başarısız olursa yasak bölge alarmları da aynı biçimde tutulur.
- Onay ve kapanma birbirinden bağımsızdır (`acknowledged_at`, `cleared_at`). Her değişiklik `/topic/alarms` üzerinden yayılır ve `AlarmRaisedEvent` / `AlarmAcknowledgedEvent` / `AlarmClearedEvent` olayları yayınlanır. `OperationEventRecorder` bu olayları İHA'nın süren operasyonunun günlüğüne yazar. Bir alarmın KRİTİK'e çıkışı bir kez yazılır.
- Kurallar kendi durumlarını tutabilir. Örneğin `LowAltitudeRule` İHA başına bir "havada" bayrağı tutuyor.

### 2.2 Yasak bölge için 30 sn tahmini (`geofence/service/GeofenceChecker`)

- Bağlantısı ONLINE olan ve konumu geçerli her İHA için `position.heading` ve `velocity.groundSpeed` alınır. Yer hızı en az `MIN_PREDICTION_SPEED` (3 m/s) ve yön biliniyorsa, konumdan `ST_Project(point, speed * lookahead, radians(heading))` noktasına uzanan bir jeodezik çizilir (`otonom.alarm.geofence-lookahead` = 30 sn).
- Bu doğru parçası etkin bir bölgeyle kesişiyorsa `GEOFENCE_PREDICTED` (UYARI) verilir. İHA bölgenin içindeyse onun yerine `GEOFENCE_VIOLATION` gelir.
- Tahmin **sabit hız, sabit yön, düz çizgi** varsayar ve **dikeyi hesaba katmaz**. Haritadaki 30 sn'lik hız vektörü de aynı mantıkla çizilir (DESIGN.md bölüm 6).

### 2.3 Aynı mantık çiftlere nasıl uygulanır, ne eksik

Sabit hızlı doğrusal tahmin aynen kullanılabilir. Fark, bir İHA'nın sabit bir çokgene değil, **kendisi de hareket eden** başka bir İHA'ya göre denetlenmesi. Bu iki doğrusal yörüngenin göreli hareketine indirgenir (bölüm 3.3). Mevcut yapıda dört eksik var:

1. **Kurallar tek İHA'lık.** `AlarmRule.evaluate(DroneLiveState)` çift göremez. Gerekenler: filonun tamamına bakan bir kural arayüzü ve çifti tanıyan bir alarm anahtarı.
2. **Alarm tablosunda tek `drone_id` var.** Çift başına tek alarm için ikinci İHA'nın da tutulması gerekiyor. Bunun için yeni bir migration gerekir (bölüm 4.2).
3. **`position.heading` gövde yönü (yaw).** Kaynağı `GLOBAL_POSITION_INT.hdg`, yer izi değil. Rüzgârda sabit kanatlı yengeç açısıyla uçar: 22 m/s'de 10 m/s yan rüzgâr yaklaşık 27° sapma demek, 30 sn'de yaklaşık 300 m yanal hata. Yasak bölge tahmininde bu hata tolere ediliyor. Çarpışma için 150 m'lik eşiklerle tolere edilemez. `GLOBAL_POSITION_INT` yer hızını zaten `vx, vy, vz` olarak taşıyor ama adaptör bunları bugün göndermiyor (bölüm 3.1).
4. **Dikey hız.** `velocity.climbRate` (`VFR_HUD.climb`) var. İrtifa için `position.altMsl` kullanılmalı, `altRel` kullanılmamalı: `altRel` her İHA'nın kendi evine göre ölçülüyor ve evler farklı yükseklikte olabilir.

PostGIS gerekmez. Filo küçük: 10 İHA için 45 çift. Hesap birkaç kilometrelik ölçekte yerel düz düzlemde, bellekte yapılır.

## 3. Hesap

### 3.1 Girdiler

Her İHA için, değerlendirme anında:

| Büyüklük | Kaynak | Not |
|---|---|---|
| Konum (enlem, boylam) | `position.lat/lon` | |
| İrtifa | `position.altMsl` | Bütün İHA'larda aynı referans (MSL) |
| Yatay yer hızı vektörü (kuzey, doğu) | **Yeni:** `velocity.vn`, `velocity.ve` (m/s; `GLOBAL_POSITION_INT.vx/vy`) | Yoksa `groundSpeed` ve `heading` ile kurulur. Bu durumda rüzgâr hatası kalır (2.3) |
| Dikey hız | **Yeni:** `velocity.vd` (m/s, aşağı pozitif; `GLOBAL_POSITION_INT.vz`) | Yoksa `climbRate` kullanılır |
| Veri yaşı | `DroneLiveState.age` | En fazla 2 sn; daha eskisi zaten canlı değil |

Telemetriye eklenen `vn/ve/vd` alanları isteğe bağlıdır. `terrain` ve `navigation`'da olduğu gibi şema sürümü değişmez, eski adaptörlerde alanlar `null` gelir ve geri dönüş yolu kullanılır. Bu, CLAUDE.md'deki "alan eklemek geriye uyumlu olmalı" kuralına uyar.

**Yaş düzeltmesi:** İki İHA'nın son mesajları farklı anlara ait. Her İHA'nın konumu kendi hızıyla değerlendirme anına taşınır: `p(now) = p + v · age`. 22 m/s'de 1,5 sn'lik fark 33 m eder. Bu düzeltme olmadan çiftin göreli konumu tutarsız olur.

### 3.2 Koordinatlar

Her çift, iki İHA'nın orta noktasında kurulan yerel düz düzlemde hesaplanır (eşdikdörtgen izdüşüm):

```
x (doğu)  = Δboylam · cos(orta enlem) · R
y (kuzey) = Δenlem · R          R = 6 371 000 m
z (yukarı) = altMsl
```

10 km altındaki mesafelerde hata binde birden küçüktür. Ön eleme: anlık yatay mesafe `warn-horizontal-m + (|v1| + |v2|) · ufuk` değerinden büyükse çift hiç hesaplanmaz. Örneğin iki 22 m/s'lik İHA için bu sınır yaklaşık 1,5 km.

### 3.3 En yakın yaklaşma noktası (CPA) ve ayrılık kaybı

İHA-1'e göre İHA-2'nin göreli konumu `r = p2 − p1`, göreli hızı `v = v2 − v1`. Yatayda (x, y):

```
t_cpa = clamp( −(r · v) / |v|² , 0 , T )          T = ufuk (30 sn)
d_h   = | r + v · t_cpa |                           CPA'daki yatay mesafe
d_v   = | (z2 − z1) + (vz2 − vz1) · t_cpa |         CPA anındaki dikey mesafe
```

`|v|² ≈ 0` ise (paralel, aynı hızda uçuş) `t_cpa = 0` alınır, yani anlık mesafe geçerlidir. `t_cpa = 0` aynı zamanda "zaten uzaklaşıyorlar" anlamına gelir.

Yalnız CPA'ya bakmak yetmez. Yatayda en yakın an ile dikeyde en yakın an farklı olabilir: biri tırmanırken diğerinin altından geçebilir. Bu yüzden karar için **koruma silindiri** kullanılır. Yatay yarıçapı H, yarı yüksekliği V olan bu silindirin içine `[0, T]` aralığında herhangi bir anda girilip girilmediğine bakılır:

- Yatay aralık: `|r + v t|² < H²`, t'ye göre ikinci derece eşitsizlik.
- Dikey aralık: `|Δz + Δvz t| < V`, birinci derece eşitsizlik.
- İkisinin `[0, T]` ile kesişimi boş değilse risk vardır. Kesişimin başı `t_los` (ayrılık kaybı zamanı) olur.

Bu hesap iki eşik çifti için ayrı ayrı yapılır (3.4). Alarm mesajında ve haritada gösterilen değerler `t_cpa`, `d_h`, `d_v` ve iki İHA'nın `t_cpa` anındaki tahmini konumlarıdır.

**Sınır:** Sabit kanatlı bir uçak dönüşteyken doğrusal tahmin yanılır. Bekleme dairesi (loiter) yarıçapı 60–120 m olduğundan, dönen bir İHA için 30 sn sonrası anlamını yitirir. Bunun sonuçları yanlış alarm ya da kaçırılan risk olabilir. Histerezis (4.4) yanlış alarmların gidip gelmesini önler. Dönüş hızını hesaba katan, eğri yörüngeli bir tahmin açık soru olarak bırakıldı (10, soru 6).

### 3.4 Eşikler

Önerilen başlangıç değerleri (22 m/s seyir, SITL ArduPlane için):

| Seviye | Yatay | Dikey | Zaman | Anlamı |
|---|---|---|---|---|
| UYARI | 150 m | 20 m (karar 3; taslakta 30 m) | `t_los` ≤ 30 sn | Önümüzdeki 30 sn'de koruma silindirine girecekler |
| KRİTİK | 50 m | 15 m | `t_los` ≤ 15 sn | 15 sn içinde çarpışma mesafesine girecekler |

Ayrıca anlık mesafe KRİTİK silindirin içindeyse, tahminden bağımsız olarak KRİTİK verilir. UYARI silindirinin içindeyse en az UYARI verilir.

Gerekçe:
- Kafa kafaya 22 + 22 m/s'de kapanma hızı 44 m/s. 30 sn ufuk 1,3 km'den, 15 sn ise yaklaşık 660 m'den haber verir.
- 45° yatışla dönüş yarıçapı v²/(g·tan45°) ≈ 49 m. 90° dönüş yaklaşık 3,5 sn, 15 m irtifa değişikliği 3–5 m/s tırmanma hızıyla 3–5 sn sürer. 15 sn, operatörün durumu görmesi, karar vermesi, komutun gitmesi (10 sn ömür, 1 sn gecikme) ve manevranın etkisini göstermesi için yeterli bir pay bırakır. Daha azı bırakmaz.
- Yatay 50 m'lik kritik eşikte GPS hatası (yaklaşık ±3 m) ve yaş düzeltmesindeki hata (1 sn'lik veri, ±yaklaşık 10 m) pay olarak hesaba katıldı. Dikey 15 m'lik eşik de baro ve GPS irtifa hatası ile uçağın irtifa tutma salınımını (yaklaşık ±5 m) kapsıyor.

Not: Görev planlamada İHA'lar arasında 20 m irtifa farkı bırakılıyor (`arti_ciz.py`'de `ALT_STEP = 20`). Taslaktaki 30 m'lik dikey eşikle bu fark UYARI üretiyordu. Karar 3 ile dikey UYARI eşiği 20 m oldu: planlı 20 m ayrım silindirin sınırındadır (`|Δz| < V` sağlanmaz) ve alarm üretmez. Ayrım 20 m'nin altına inerse UYARI gelir.

### 3.5 Ayarlar

Yeni `@ConfigurationProperties("otonom.conflict")` record'u `ConflictProperties` ve yeni özellik paketi `conflict` (`service`, `dto`, `api`). `application.properties`'e eklenecekler:

```properties
# Collision warning between drones (docs/design/carpisma-uyarisi.md)
otonom.conflict.enabled=true
otonom.conflict.lookahead=30s
otonom.conflict.warn-horizontal-m=150
otonom.conflict.warn-vertical-m=20
otonom.conflict.critical-horizontal-m=50
otonom.conflict.critical-vertical-m=15
otonom.conflict.critical-time=15s
# Hysteresis: an active alarm is kept until the pair is outside threshold x release-factor
otonom.conflict.release-factor=1.25
# A WARNING is raised after this many evaluations in a row (CRITICAL immediately)
otonom.conflict.raise-confirmations=2
otonom.conflict.clear-after=5s
```

Record'un kurucusu şunları doğrular: kritik eşikler uyarı eşiklerinden küçük olmalı, `critical-time` ≤ `lookahead` olmalı, `release-factor` ≥ 1 olmalı, süreler pozitif olmalı. Hatalı yapılandırmada uygulama, `AlarmProperties`'teki gibi açılışta durur.

## 4. Alarm

### 4.1 Tür

`AlarmType.COLLISION_RISK`: havadaki iki İHA'nın önümüzdeki `lookahead` içinde koruma silindirine gireceği tahmin ediliyor. UYARI ya da KRİTİK olabilir. Arayüzdeki adı "Çarpışma riski".

### 4.2 Çift başına tek alarm

- **Çift anahtarı:** `DronePair(low, high)`, küçük id her zaman önde. (1,2) ile (2,1) aynı çifttir.
- **Şema:** Yeni migration `V13__alarm_peer_drone.sql`. `alarm` tablosuna boş bırakılabilir `peer_drone_id integer` sütunu ve `idx_alarm_peer_cleared (peer_drone_id, cleared_at)` dizini eklenir. Çift alarmında `drone_id = low`, `peer_drone_id = high` olur. Diğer bütün alarmlarda sütun `null` kalır. V2 değiştirilmez.
- **Motor:** `AlarmKey(droneId, type)` yerine `AlarmKey(droneId, Integer peerDroneId, type)` kullanılır. Tek İHA'lık alarmlar `peerDroneId = null` ile bugünkü gibi çalışır.
- **Kural arayüzü:** Yeni `FleetAlarmRule`, imzası `Map<DronePair, AlarmCondition> evaluate(List<DroneLiveState> states)`. Motor her değerlendirmede bunları tek İHA'lık kurallardan sonra çalıştırır. `CollisionRiskRule`, hesabı `conflict/service/ConflictDetector`'a bırakır. `GeofenceChecker`'da olduğu gibi, değerlendirmenin sonucu (çatışma listesi) arayüze yayınlanmak üzere saklanır (bölüm 5.1).
- **Sorgu:** `GET /api/alarms?droneId=2`, `drone_id = 2` **veya** `peer_drone_id = 2` olan alarmları döner. İHA listesindeki en yüksek alarm seviyesi sütunu çift alarmını iki İHA'da da gösterir.
- **DTO:** `AlarmDto`'ya `peerDroneId` eklenir (tek İHA'lık alarmlarda `null`). Eklenen bu alanı yok sayan istemciler etkilenmez.

### 4.3 Seviye ve mesaj

Kayıtlı mesaj, alarmın açıldığı ya da KRİTİK'e çıktığı andaki durumu söyler:
`18 sn içinde 35 m yatay, 5 m dikey yaklaşacak (şu an 790 m / 6 m)`.

Saniye sayacı her saniye değişir. Bu yüzden kayıtlı mesajda tutulmaz, canlı çatışma yayınından gelir (5.1). Mesaj yalnız seviye değiştiğinde güncellenir. Bu, bugünkü `updateSeverity` davranışıyla aynı.

### 4.4 Gidip gelmeyi önleyen histerezis

Çift başına kural durumu (`CollisionRiskRule` içinde, `LowAltitudeRule`'daki gibi) ve motorun kapanma gecikmesi birlikte çalışır:

| Geçiş | Koşul |
|---|---|
| Yok → UYARI | UYARI koşulu `raise-confirmations` (2) değerlendirme üst üste görüldü. Tek bir gürültülü örnek alarm açmaz. 44 m/s kapanmada bunun bedeli 1 sn, yani 44 m |
| Yok/UYARI → KRİTİK | KRİTİK koşulu **tek değerlendirmede** yeter. Kritikte gecikme kabul edilmez |
| KRİTİK → UYARI | KRİTİK koşulu, `release-factor` ile genişletilmiş eşiklerle (62,5 m / 18,75 m / 18,75 sn) `clear-after` (5 sn) boyunca görülmedi |
| UYARI → kapanma | UYARI koşulu, genişletilmiş eşiklerle (187,5 m / 25 m) `clear-after` boyunca görülmedi |

Çıkış eşiklerinin girişten geniş olması, sınırda uçan bir çiftin (ör. 148–152 m arası salınan) alarmının kapanıp yeniden açılmasını önler. CPA geçildikten sonra `t_cpa = 0` olur ve İHA'lar uzaklaşmaya başlar. Mesafe 187,5 m'yi aşınca 5 sn sayılır, ardından alarm kapanır.

`clear-after` motorda bugün tüm türler için ortak (3 sn). Çift alarmı için türe özgü bir değer gerekiyor. Bunun yerine kural, koşulu genişletilmiş eşikler ve kendi zamanlayıcısıyla raporlamayı sürdürürse motor değişmeden kalır. Bu ikinci yol tercih edilir: motor sade kalır, histerezisin tamamı tek yerde ve test edilebilir olur.

### 4.5 ISA-18.2 uyumu

- **Onay ve kapanma ayrı.** Mevcut `AlarmService` davranışı aynen kullanılır. Onaylanan alarm etkin kalır ve yanıp sönmeyi bırakır. Koşul geçince alarm kapanır, onaylanıp onaylanmadığından bağımsız. KRİTİK'e çıkış onayı siler ve operatörden yeniden onay ister.
- **Çift başına tek alarm.** Aynı olay için iki ayrı alarm (IHA-1'de ve IHA-2'de) açılmaz. Bu, ISA-18.2'nin aynı kök neden için birden fazla alarm üretmeme (alarm sel/tekrar) ilkesine uyar. Onay iki İHA'dan herhangi birinin kartından ya da alarm yığınından tek sefer verilir.
- **Öncelik.** KRİTİK, kalkış ve batarya kritikleriyle aynı en üst öncelikte. Yığında süreye göre sıralanır, mevcut kural değişmez.
- **Kapanmış ama onaylanmamış alarm.** ISA-18.2'deki "normale döndü, onaylanmadı" (RTN unack) durumu. Bugün arayüz kapanan alarmı yığından kaldırıyor. Çarpışma riski 10–20 sn içinde geçip gidebileceği için operatör hiç görmeden kapanabilir. Olay günlüğüne yine de yazılır (bölüm 6). Kapanan ama onaylanmamış KRİTİK çift alarmının yığında soluk, "geçti" etiketiyle onaylanana kadar kalması (mandallı alarm) önerilir; bkz. 10, soru 4.

### 4.6 Hangi İHA'lar hesaba girer

| Durum | Davranış |
|---|---|
| İki İHA da ONLINE ve havada (`FlightPhaseResolver.isAirborne`: armed ve ≥10 m yükseklik ya da ≥8 m/s hız; TAKING_OFF ve LANDING aşamaları da bu koşulu sağladığı sürece dahil) | Hesaplanır |
| Biri yerde (GROUND_SAFE, GROUND_ARMED) ya da UNKNOWN | Çift hesaplanmaz. Pistte yan yana duran İHA'lar ve kalkış öncesi alarm vermez. Etkin bir çift alarmının İHA'sı inip motoru kapatınca alarm histerezisle kapanır |
| Biri STALE ya da LOST | **Yeni alarm açılmaz** (bayat veri kural motoruna girmez). **Etkin alarm tutulur**: motorun dondurma kuralı çifte de uygulanır; çiftin herhangi bir İHA'sı donmuşsa alarm açılmaz, güncellenmez, kapanmaz. Bağlantı geri gelince taze veriyle tam bir `clear-after` beklenir. Bu arada LINK alarmı zaten açıktır |
| `altMsl` bilinmiyor | Çift hesaplanmaz. Bilinmeyen değer alarm tetiklemez. Bu durum İHA başına bir kez loglanır |
| Hız bilinmiyor (`vn/ve` yok, `groundSpeed` ya da `heading` da yok) | Tahmin yapılmaz, yalnız anlık mesafe denetlenir (konum bilinen bir değer). Anlık mesafe silindirin içindeyse alarm verilir |
| Hız 3 m/s altında | Hız sıfır kabul edilir (`GeofenceChecker.MIN_PREDICTION_SPEED` ile aynı). Sabit kanatlıda havada pratikte olmaz |

Havadaki bir İHA'nın yerdeki bir İHA'nın üzerinden alçaktan geçmesi (ör. iniş yaklaşmasında pistte duran İHA) bu özelliğin kapsamında değil (10, soru 7).

### 4.7 Yapılmayan

Bu sürümde core hiçbir komut göndermez. `BingoReturn` ve kritik batarya inişinden farklı olarak otomatik eylem yoktur. Kayıtlı mesaj bunu açıkça söylemez, çünkü alarm kartı zaten operatöre bırakılmış bir kararı gösteriyor. Kaçınma bölüm 10'da, soru 1.

## 5. Arayüz (DESIGN.md'ye göre)

### 5.1 Veri: canlı çatışma yayını

Haritadaki çizgi ve CPA noktası her saniye değiştiği için alarm kaydında tutulmaz. Alarm kaydı kalıcıdır, geometri geçicidir. Bunun için:

- **Yeni WebSocket konusu `/topic/conflicts`:** Her değerlendirmede (1 Hz), etkin alarmı olan çiftlerin listesi yayınlanır. Liste boşaldığında tek bir boş mesaj gönderilir, sonra bir şey gönderilmez.
- **Yeni REST uç noktası `GET /api/conflicts`:** Sayfa açılışı ve yeniden bağlanma için aynı liste. Swagger açıklamalıdır.
- **`ConflictDto` alanları:** `droneId`, `peerDroneId`, `alarmId`, `severity`, `tCpaS`, `tLosS`, `horizontalM`, `verticalM` (anlık), `cpaHorizontalM`, `cpaVerticalM`, `cpa1` / `cpa2` (iki İHA'nın `t_cpa` anındaki tahmini konumları, enlem/boylam/altMsl), `stale` (çiftten biri ONLINE değilse `true`; değerler son taze hesaptan gelir), `computedAt`.
- Yalnız **etkin alarmı olan** çiftler yayınlanır. Bu, "çizgi yalnız risk varken" kuralını core'da garanti eder. Histerezis sırasında (koşul geçti ama alarm henüz kapanmadı) çift listede kalır, `tCpaS = 0` olur.

### 5.2 Alarm kartı

DESIGN.md bölüm 5'teki "Alarm kartı" yapısına uyar: `--bg-1` zemin, 12 px köşe, sol kenarda seviye renginde 3 px şerit, ONAYLA hayalet butonu.

```
▌ ⚠ IHA-1 ↔ IHA-2 · Çarpışma riski 18 sn                KRİTİK
▌ Şu an 790 m / 6 m · en yakın 35 m yatay, 5 m dikey       00:07   [ONAYLA]
```

- **Başlık:** `IHA-1 ↔ IHA-2 · Çarpışma riski 18 sn`. Saniye canlı çatışma yayınından gelir ve mono, tabular yazılır. CPA geçilince (`tCpaS = 0`) `· geçiyor` yazılır, alarm kapanınca kart gider. Yayın gelmezse (bağlantı kopması) başlık saniyesiz `Çarpışma riski` olur. Eski saniye canlıymış gibi gösterilmez (ilke 6).
- **Detay satırı:** anlık ve CPA mesafeleri canlı yayından gelir. Yayın yoksa kayıtlı mesaj gösterilir. Tam metin tooltip'te.
- **Bayat:** `stale = true` ise detay satırı soluklaşır (opacity 0.5) ve `son veri: 6 sn önce` yazar.
- **Başlığa tıklama:** iki İHA'yı birlikte kadraja alır (`fitBounds`) ve küçük id'li İHA'yı seçer. Tek İHA'lık alarmlarda bugünkü davranış sürer.
- **Yanıp sönme:** yalnız onaylanmamış KRİTİK, bugünkü kurala göre. `Space` seçili kritik alarmı onaylar.
- **İHA listesi satırı** ve **seçili İHA kartı:** çift alarmı her iki İHA'nın alarm sütununda görünür. Seçili İHA kartında, alarm varken telemetri kutucuklarının altında tek satır gösterilir: `Çarpışma riski: IHA-2 · 18 sn` (seviye renginde metin, `--warn-text` / `--crit-text`). Alarm yokken bu satır hiç yer kaplamaz.

### 5.3 Harita

DESIGN.md bölüm 6'ya "Tahmini düşme noktası" maddesinin benzeri olarak bir madde eklenir:

- **Yalnız çiftin etkin alarmı varken çizilir.** Normal durumda haritada hiçbir şey görünmez (ilke 1).
- **İki İHA arası çizgi:** 1,5 px düz çizgi, renk seviyeye göre `--warn` ya da `--crit`. Ortasında mono etiket, anlık yatay ve dikey mesafe: `790 m · Δ6 m`.
- **Tahmini yaklaşma:** Her İHA'dan kendi `cpa` konumuna seviye renginde kesikli çizgi. İki `cpa` konumunun orta noktasında, seviye renginde içi boş eşkenar dörtgen (◇). Düşme noktasının X'iyle karışmasın diye farklı şekil seçildi. Yanında mono etiket: `Tahmini yaklaşma 18 sn · 35 m / 5 m`. "Tahmini" kelimesi hiç düşmez.
- **Geçiyor:** `tCpaS = 0` olduğunda kesikli çizgiler ve ◇ kaldırılır, yalnız iki İHA arasındaki çizgi kalır.
- **Bayat:** `stale = true` ise çizim soluklaşır ve etikete `son veri: 6 sn önce` eklenir.
- **Gerekmeyen:** Yanıp sönme yok (yalnız alarm kartı yanıp söner), dolgu yok, animasyon yok. Aynı anda üç çiftten fazla risk varsa hepsi çizilir. Çizgiler ince olduğu için harita okunur kalır.

### 5.4 DESIGN.md değişiklikleri (uygulama aşamasında)

- Bölüm 5, "Alarm kartı": çift alarmı başlığı (`IHA-1 ↔ IHA-2 · …`) ve canlı saniye.
- Bölüm 5, "Seçili İHA kartı": çarpışma riski satırı.
- Bölüm 6: çarpışma riski çizgisi ve tahmini yaklaşma noktası (◇) maddesi.

## 6. Operasyon olay günlüğü

- `OperationEventRecorder` bugün alarmı `alarm.droneId`'nin süren operasyonuna yazıyor. Çift alarmında **iki İHA'nın** süren operasyonlarına yazılır. İkisi aynı operasyondaysa tek satır olur, farklı operasyonlardaysa her birine bir satır.
- `drone_id`, o operasyondaki İHA'dır. İkisi de aynı operasyondaysa küçük id kullanılır. `ref_id` alarmın id'sidir.
- **Özet (`OperationEventSummary`):**
  - Oluşma: `IHA-1 ↔ IHA-2: Çarpışma riski oluştu: 18 sn içinde 35 m yatay, 5 m dikey yaklaşacak`
  - KRİTİK'e çıkış: `IHA-1 ↔ IHA-2: Çarpışma riski kritik: …` (bugünkü gibi alarm başına bir kez)
  - Onay ve kapanma: bugünkü kalıpla. Kapanma satırına çiftin ulaştığı en küçük mesafe eklenir: `… kapandı (en yakın 41 m / 4 m)`. Bu değer, kuralın alarm boyunca tuttuğu en küçük anlık mesafedir ve sonradan inceleme için en değerli bilgi.
- **Önem:** Olay günlüğünün önemi (INFO/WARN/ERROR) komutlar için tanımlı (V12). Alarm satırları bugünkü gibi INFO yazılır. Kritik bir alarmın günlükte öne çıkması gerekip gerekmediği ayrı bir konudur, bu özellikte değiştirilmez.
- `docs/contracts/operation-events-v1.md`'ye özet kalıbı eklenir. Yeni bir olay türü gelmez (ALARM kullanılır), bu yüzden değişiklik geriye uyumludur.

## 7. Sözleşme ve şema etkileri

| Ne | Değişiklik | Geriye uyum |
|---|---|---|
| Telemetri (`schema.py`, `TelemetryMessageDto.Velocity`) | `vn`, `ve`, `vd` (m/s, NED), isteğe bağlı | Şema sürümü değişmez; eski adaptörde `null` |
| `alarm` tablosu | V13: `peer_drone_id` | Mevcut satırlarda `null` |
| `AlarmDto` | `peerDroneId` | Ek alan |
| `/api/alarms?droneId=` | Çiftin ikinci İHA'sı da eşleşir | Tek İHA'lık alarmlarda sonuç aynı |
| `/topic/conflicts`, `GET /api/conflicts` | Yeni | Yeni |
| `operation-events-v1.md` | Çift alarmı özet kalıbı | Yeni tür yok |

## 8. Test

### 8.1 Birim testleri (core, veritabanısız)

`ConflictGeometryTest`, saf hesap:
- Kafa kafaya, aynı irtifa, 1320 m ara, 22 + 22 m/s: `t_cpa = 30 sn`, `d_h ≈ 0`, KRİTİK `t_los` doğru.
- Aynı hat, 25 m irtifa farkı: risk yok (karar 3, dikey UYARI 20 m). 18 m farkı: yalnız UYARI.
- 90° kesişme, 100 m kaçırma mesafesi: UYARI var, KRİTİK yok.
- Uzaklaşan çift: `t_cpa = 0`, anlık mesafe büyükse risk yok.
- Paralel, aynı hız (`|v| ≈ 0`): yalnız anlık mesafe.
- Tırmanarak diğerinin irtifasına giren İHA: yatay CPA anında dikey ayrım büyük olsa da silindir kesişimi bulunur (CPA'nın tek başına yetmediği durum).
- Ufkun ötesindeki CPA: risk yok.
- Yaş düzeltmesi: 1,5 sn eski mesajın konumu ileri taşınır.
- `vn/ve` yokken `heading`/`groundSpeed`'e geri dönüş. Hiç hız yokken yalnız anlık mesafe.
- Eşdikdörtgen izdüşüm: 5 km'de bilinen jeodezik mesafeye göre hata < %0,1.

`CollisionRiskRuleTest`, kural ve histerezis:
- Yerdeki, UNKNOWN, STALE ya da `altMsl`'i bilinmeyen İHA içeren çift değerlendirilmez.
- (1,2) ve (2,1) aynı anahtar. Üç İHA'da üç ayrı çift.
- UYARI iki değerlendirme ister, KRİTİK hemen gelir.
- 148–152 m arası salınan çift tek alarmda kalır (genişletilmiş çıkış eşiği).
- KRİTİK → UYARI düşüşü 5 sn bekler. Kapanma `clear-after` bekler.
- En küçük mesafe alarm boyunca doğru tutulur.

`ConflictPropertiesTest`: hatalı eşik sıralaması açılışta reddedilir.

### 8.2 Bileşen testleri

- `AlarmEngineTest`: çift alarmı tek alarm olarak açılır. Çiftten biri donunca alarm tutulur, bağlantı dönünce tam `clear-after` bekler. Tek İHA'lık alarmlar değişmez (mevcut testlerin hepsi geçer).
- `AlarmService` / `AlarmRepository` (gerçek PostGIS, Flyway V13 dahil): `peer_drone_id` yazılır ve okunur. `droneId=2` sorgusu çift alarmını döner.
- `AlarmControllerTest`: `peerDroneId` JSON'da görünür.
- `ConflictControllerTest`: `GET /api/conflicts` yalnız etkin alarmlı çiftleri döner.
- `OperationEventRecorderTest`: aynı operasyondaki çift tek satır, farklı operasyonlardaki çift iki satır. KRİTİK'e çıkış bir kez yazılır.
- Kenar adaptörü (`pytest`): `GLOBAL_POSITION_INT.vx/vy/vz` cm/s → `vn/ve/vd` m/s dönüşümü. Mesaj yoksa `null`.
- Arayüz mantığı: yeni `conflict-logic.js` ve `ConflictLogicJsTest` (mevcut `ImpactLogicJsTest` düzeninde). Kapsam: başlık metni, saniye biçimi, "geçiyor", çizimin yalnız etkin alarmda yapılması, bayat gösterim.
- Ekran: Edge ve Playwright ile başsız ekran görüntüsü. Koyu ve açık temada kart ve harita çizimi, 1366×768.

### 8.3 SITL senaryosu

Yeni script `sim/missions/carpisma_demo.py`. `arti_ciz.py` gibi pymavlink'le SERIAL2'den bağlanır, ama hareket komutlarını **core üzerinden** (REST, GOTO) verir; böylece zincirin tamamı denenir. `ihalari-baslat.bat` `FLEET_SIZE=2` ile başlatılır.

1. **Hazırlık:** İki İHA 100 m'ye kalkar. IHA-1 spawn noktasının 1 km batısındaki A noktasında, IHA-2 1 km doğusundaki B noktasında bekleme dairesine girer. Aynı irtifa: 100 m MSL farkı 0.
2. **Kafa kafaya:** IHA-1 B'nin 1 km ötesine, IHA-2 A'nın 1 km ötesine gönderilir, aynı irtifada. Beklenen akış:
   - CPA'dan yaklaşık 30 sn önce UYARI açılır (2 değerlendirme sonra).
   - Yaklaşık 15 sn önce KRİTİK'e çıkar, onay silinir.
   - Haritada çizgi ve ◇ görünür, saniye geri sayar.
   - SITL'de çarpışma fiziği yoktur, İHA'lar birbirinin içinden geçer. Geçişte `· geçiyor` yazar, mesafe 187,5 m'yi aşınca 5 sn sonra alarm kapanır.
   - Olay günlüğünde oluşma, kritik ve kapanma satırları görünür, kapanma satırında en küçük mesafe yazar.
3. **Değişkenler:**
   - 18 m irtifa farkı: yalnız UYARI.
   - 25 m fark: alarm yok (karar 3).
   - 90° kesişme.
   - 200 m arayla paralel uçuş: alarm yok.
   - Yaklaşma sırasında `FAULT_LINK_DROP`: alarm tutulur, yeni alarm açılmaz, bağlantı dönünce taze veriyle devam eder.
4. **Toplu RTL:** İki İHA'ya aynı anda Eve dön verilir. Evler 30 m aralıklı. Karar 2'den önce irtifalar aynıydı ve beklenen KRİTİK'ti. Kademeli RTL irtifasıyla (100 m / 130 m) dikey ayrım 30 m olduğundan alarm beklenmez; bu, kararın SITL'deki doğrulamasıdır.
5. **Kabul ölçütü:** Script, telemetri tablosundan iki İHA'nın gerçek en küçük yatay ve dikey mesafesini ve zamanını hesaplar, ilk UYARI ve KRİTİK alarmların açıldığı anlarla karşılaştırır. İlk UYARI gerçek CPA'dan en az 25 sn, ilk KRİTİK en az 12 sn önce açılmalı. Tahmin edilen ile gerçekleşen CPA mesafesi arasındaki fark raporlanır. Rüzgârsız SITL'de bu fark 10 m altında olmalı. `SIM_WIND_SPD=10` ile bir tur daha koşulur ve `vn/ve` kullanımıyla `heading` geri dönüşü karşılaştırılır.

## 9. Uygulama aşamaları

| Aşama | İçerik | Bitti sayılması için |
|---|---|---|
| 1. Telemetri | Adaptörde `vn/ve/vd`, `TelemetryMessageDto.Velocity` alanları | pytest ve core DTO testleri geçer, eski mesaj okunur |
| 2. Hesap | `conflict` paketi, `ConflictProperties`, `ConflictGeometry`, `ConflictDetector` | 8.1 hesap testleri geçer; henüz alarm yok |
| 3. Alarm | V13, `AlarmKey` çift desteği, `FleetAlarmRule`, `CollisionRiskRule`, histerezis, sorgu, `AlarmDto.peerDroneId`, olay günlüğü | 8.1 kural ve 8.2 core testleri geçer; mevcut alarm testlerinin hepsi değişmeden geçer |
| 4. Arayüz | `/topic/conflicts`, `GET /api/conflicts`, alarm kartı, harita, liste ve kart satırı, DESIGN.md güncellemesi | JS testleri, Playwright görüntüleri, DESIGN.md kabul listesi |
| 5. SITL doğrulama | `carpisma_demo.py`, senaryolar, eşik ayarı | 8.3 kabul ölçütleri, sonuçlar bu belgeye eklenir |
| 6. Kaçınma (karara bağlı) | Bölüm 10, soru 1'deki seçime göre | Ayrı tasarım eki |

Her aşama tek başına çalışır durumda kalır. 1 ve 2 kullanıcıya bir şey göstermez ama hiçbir şeyi de bozmaz.

## 10. Açık sorular (senin kararın)

### Kararlar (2026-12-26)

| Soru | Karar | Uygulamadaki karşılığı |
|---|---|---|
| 1. Kaçınma | **A, yalnız uyarı.** B (operatör onaylı önerilen manevra) sonraki aşama | Core hiçbir komut göndermez (4.7). Aşama 6 ayrı tasarım eki olarak kalır |
| 2. Toplu RTL | **Evet, RTL irtifaları kademeli** | Adaptör kurulumda her İHA'ya `ALT_HOLD_RTL = taban + adım × (droneId − 1)` yazar (taban 100 m, adım 30 m; `ADAPTER_RTL_ALT_BASE_M`, `ADAPTER_RTL_ALT_STEP_M`) ve `PARAM_VALUE` ile doğrular. `FAULT_LOW_ALTITUDE_OFF` ve `FAULT_RESET` bu kademeli değere döndürür. Ayrıntı: `docs/contracts/command-v1.md`, "Kademeli eve dönüş irtifası" |
| 3. Dikey UYARI eşiği | **20 m** | `otonom.conflict.warn-vertical-m=20`. Planlı 20 m ayrım (`ALT_STEP = 20`) UYARI üretmez; tam sınırdaki salınım histerezisle (25 m çıkış) tek alarmda kalır |
| 4. Kapanmış ama onaylanmamış KRİTİK | **Evet, yalnız çarpışma alarmında** | Alarm boyunca bir kez KRİTİK olmuş, onaylanmadan kapanmış `COLLISION_RISK` alarmı yığında soluk ve `GEÇTİ` etiketiyle onaylanana kadar kalır (mandallı gösterim). Diğer türler değişmez. Sayfa yeniden yüklenince sunucudan son 1 saatte kapanmış ve son seviyesi KRİTİK olanlar geri alınır (KRİTİK→UYARI→kapandı zinciri yeniden yüklemede bilinemez) |
| 5. Başlıktaki saniye | **`t_cpa`** | Kart başlığı ve haritadaki ◇ aynı saniyeyi gösterir |
| 6. Dönüşteki İHA'lar | **İlk sürümde doğrusal tahmin** | Eğri yörünge, aşama 5'teki SITL ölçümünden sonra yeniden değerlendirilir |
| 7. Kapsam dışı kalanlar | **Kapsam dışı** | Havadaki–yerdeki İHA ve insanlı trafik (ADS-B) yok |
| 8. Bayat veriyle tahmin | **Hayır** | Bayat veriyle yeni alarm açılmaz; etkin alarm motorun dondurma kuralıyla tutulur (4.6) |

Bölüm 3.4 ve 3.5'teki dikey UYARI eşiği bu karar gereği 30 m değil 20 m'dir (çıkış eşiği 25 m).

**1. Yalnız uyarı mı, otomatik kaçınma da mı?**

| Seçenek | Ne yapar | Artısı | Eksisi |
|---|---|---|---|
| A. Yalnız uyarı | Bu belge | Basit, öngörülebilir, yanlış manevra riski yok | Karar ve tepki süresi operatörde; 15 sn dar olabilir |
| B. Önerilen manevra, operatör onaylı | KRİTİK'te kart bir öneri gösterir (ör. "IHA-1 +40 m tırman, IHA-2 −40 m alçal") ve tek tuşla, iki adımlı onayla (ilke 4) iki komutu birlikte gönderir | Operatör yetkisi korunur, tepki süresi kısalır; mevcut komut kanalı ve `CommandRules` kullanılır | İrtifa değişikliği için AUTO'dan GUIDED/GOTO'ya geçmek görevi bozar; görevi devam ettirmek ayrı bir adım olur. Önerinin kendisi de yeni bir çatışma yaratmamalı (başka İHA'lara karşı denetlenmeli) |
| C. Core'dan otomatik manevra | KRİTİK ve `t_los` ≤ N sn iken operatör bir şey yapmadıysa core B'deki komutları kendisi gönderir (`otonom.conflict.auto-avoid=false` varsayılan). Projede `BingoReturn` ve kritik batarya inişi gibi örnekleri var | En hızlı tepki | Komut gecikmesi ve 10 sn ömür; bağlantı kopukken çalışmaz; yanlış alarmda gereksiz manevra; iki İHA'ya giden komutlardan biri reddedilirse yarım manevra kalır; sertifikasyonu ve test yükü en ağır olan |
| D. Otopilotun kendi kaçınması | Adaptör diğer İHA'ların konumlarını her otopilota `ADSB_VEHICLE` olarak besler, ArduPilot'un `AP_Avoidance` (`AVD_*`) özelliği karar verir | Karar uçakta verilir, core'un gecikmesi yok | Yine adaptörün bağlantısına bağlı; `AVD_*` davranışının ArduPlane SITL'de doğrulanması gerekir (bu belge için denenmedi); core ve otopilot aynı anda farklı karar verebilir |

**Önerim:** Önce A ile başla (aşama 1–5). SITL'de ölçülen tepki sürelerine bakarak B'yi aşama 6 olarak ekle. C'yi yalnız B SITL'de güvenilir çıkarsa ve bayrak arkasında düşün. D, bitirme projesi kapsamında ayrı bir araştırma konusu olarak değerli ama ilk sürüm için önerilmez.

**2. Toplu RTL çakışması.** Operasyon iptal ya da tamamlanınca bütün İHA'lar aynı irtifada evlerine dönüyor ve evler 30 m aralıklı. Bu özellik bunu doğru biçimde KRİTİK olarak gösterecek, ama kök nedeni çözmez. RTL irtifaları İHA başına kademelendirilsin mi (ör. `ALT_HOLD_RTL` + 30 m × sıra)? Bu, bu özellikten bağımsız ama daha önce yapılması gereken bir iş olabilir.

**3. Dikey UYARI eşiği.** 30 m mi (20 m planlı ayrımı olan kesişen İHA'lara UYARI verir), yoksa 20 m mi (planlı ayrımı "güvenli" sayar)?

**4. Kapanmış ama onaylanmamış KRİTİK** (ISA-18.2 RTN unack). Yığında soluk ve "geçti" etiketiyle onaylanana kadar kalsın mı (önerim), yoksa diğer alarmlar gibi kapanınca gitsin mi? Kalırsa bu yalnız çift alarmına mı, bütün KRİTİK alarmlara mı uygulanmalı?

**5. Başlıktaki saniye.** CPA'ya kalan süre mi (`t_cpa`, haritadaki ◇ ile tutarlı; önerim), yoksa koruma silindirine girişe kalan süre mi (`t_los`, birkaç saniye daha erken)?

**6. Dönüşteki İHA'lar.** İlk sürümde doğrusal tahmin yeterli mi? Bekleme dairesindeki ya da yol noktası dönüşündeki İHA'lar için sabit dönüş hızı modeli (yön değişim hızından) ya da bir sonraki yol noktasına göre tahmin istenir mi? Bu, yanlış alarm oranını SITL'de ölçtükten sonra karar verilecek bir konu olabilir.

**7. Kapsam dışında kalanlar.** Havadaki İHA ile yerdeki İHA (iniş yaklaşması) ve İHA ile insanlı trafik (gerçek ADS-B) bu sürümde yok. İleride istenir mi?

**8. Bayat veriyle tahmin.** STALE (3–10 sn) bir İHA'nın konumu son hızıyla ileri taşınarak (dead reckoning) **yeni** alarm açılabilsin mi? Şu anki proje kuralı (bayat veri kural motoruna girmez) bunu yasaklıyor. Değiştirmek bilinçli bir istisna olur.
