# İHA'lar Arası Çarpışma Uyarısı — Tasarım Belgesi

Durum: Aşama 1–4 uygulandı (kararlar bölüm 10'da). 2026-12-26 SITL kaydının analizinden sonra (bölüm 11) RTL irtifası parametre adı düzeltildi, kapılı dönüş tahmini (3.6) ve komut öncesi çakışma kontrolü (3.7) eklendi. Aşama 5 kısmen yapıldı: üç İHA'lı uçuşta canlı denendi (8.4); tekrarlanabilir SITL script'i (`carpisma_demo.py`) henüz yok.

## 1. Amaç

Bu özellikten önceki alarmlar tek bir İHA'nın durumuna bakıyordu: batarya, GPS, irtifa, yasak bölge. Hiçbiri İHA'ların **birbirine** göre nerede olduğuna bakmıyordu. Aynı bölgede birden fazla sabit kanatlı uçarken, özellikle şu durumlarda gerçek bir çarpışma riski var:

- İki görevin rotaları kesişiyor ve İHA'lar aynı irtifada.
- Operasyon iptalinde ya da tamamlanmasında bütün İHA'lara RTL gidiyor. Hepsi aynı RTL irtifasında, birbirinden 30 m uzaktaki evlerin çevresinde dönmeye başlıyordu (SITL'de `--auto-offset-line 90,30`); artık irtifalar kademelidir (karar 2).
- Operatör bir İHA'yı GOTO ile başka bir İHA'nın bulunduğu yere gönderiyor.

Bu özellik havadaki her İHA çifti için önümüzdeki 30 sn'yi tahmin eder. İki İHA'nın tehlikeli biçimde yaklaşacağı görülünce, çift başına tek bir alarm verir. Sistem **yalnızca uyarır**; otomatik kaçınma manevrası yoktur (karar 1).

## 2. Dayandığı yapı

Bölüm 2.3, özellikten önceki eksikleri ve nasıl kapatıldıklarını anlatır.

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

Sabit hızlı doğrusal tahmin aynen kullanılabilir. Fark, bir İHA'nın sabit bir çokgene değil, **kendisi de hareket eden** başka bir İHA'ya göre denetlenmesi. Bu iki doğrusal yörüngenin göreli hareketine indirgenir (bölüm 3.3). Başlangıçta dört eksik vardı; dördü de kapatıldı:

1. **Kurallar tek İHA'lık.** `AlarmRule.evaluate(DroneLiveState)` çift göremez. Filonun tamamına bakan `FleetAlarmRule` ve çifti tanıyan `AlarmKey` eklendi.
2. **Alarm tablosunda tek `drone_id` vardı.** Çift başına tek alarm için ikinci İHA `peer_drone_id` sütununda tutulur (V13, bölüm 4.2).
3. **`position.heading` gövde yönü (yaw).** Kaynağı `GLOBAL_POSITION_INT.hdg`, yer izi değil. Rüzgârda sabit kanatlı yengeç açısıyla uçar: 22 m/s'de 10 m/s yan rüzgâr yaklaşık 27° sapma demek, 30 sn'de yaklaşık 300 m yanal hata. Yasak bölge tahmininde bu hata tolere ediliyor. Çarpışma için 150 m'lik eşiklerle tolere edilemez. `GLOBAL_POSITION_INT` yer hızını `vx, vy, vz` olarak taşır; adaptör bunları artık `vn/ve/vd` olarak gönderir (bölüm 3.1).
4. **Dikey hız.** `velocity.climbRate` (`VFR_HUD.climb`) var. İrtifa için `position.altMsl` kullanılmalı, `altRel` kullanılmamalı: `altRel` her İHA'nın kendi evine göre ölçülüyor ve evler farklı yükseklikte olabilir.

PostGIS gerekmez. Filo küçük: 10 İHA için 45 çift. Hesap birkaç kilometrelik ölçekte yerel düz düzlemde, bellekte yapılır.

## 3. Hesap

### 3.1 Girdiler

Her İHA için, değerlendirme anında:

| Büyüklük | Kaynak | Not |
|---|---|---|
| Konum (enlem, boylam) | `position.lat/lon` | |
| İrtifa | `position.altMsl` | Bütün İHA'larda aynı referans (MSL) |
| Yatay yer hızı vektörü (kuzey, doğu) | `velocity.vn`, `velocity.ve` (m/s; `GLOBAL_POSITION_INT.vx/vy`) | Yoksa `groundSpeed` ve `heading` ile kurulur. Bu durumda rüzgâr hatası kalır (2.3) |
| Dikey hız | `velocity.vd` (m/s, aşağı pozitif; `GLOBAL_POSITION_INT.vz`) | Yoksa `climbRate` kullanılır |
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

**Sınır:** Sabit kanatlı bir uçak dönüşteyken doğrusal tahmin yanılır. Bekleme dairesi (loiter) yarıçapı 60–120 m olduğundan, dönen bir İHA için 30 sn sonrası anlamını yitirir. Bunun sonuçları yanlış alarm ya da kaçırılan risk olabilir; 2026-12-26 kaydında ikisi de görüldü (bölüm 11). Histerezis (4.4) yanlış alarmların gidip gelmesini önler. Soru 6'nın cevabı olarak dönen İHA'lar artık kapılı bir dönüş hızı modeliyle, yay boyunca tahmin edilir (3.6); dönmeyen çiftlerde bu bölümdeki doğrusal hesap aynen geçerlidir.

### 3.4 Eşikler

Kullanılan değerler (22 m/s seyir, SITL ArduPlane için):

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

Ayarlar `@ConfigurationProperties("otonom.conflict")` record'u `ConflictProperties`'tedir; özellik paketi `conflict` (`service`, `dto`, `api`). `application.properties` içindeki değerler:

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
# An alarm that went CRITICAL stays CRITICAL until its widened critical condition is gone this long (4.4)
otonom.conflict.critical-hold=10s
# Gated turn prediction (3.6); false: straight lines only, as before
otonom.conflict.turn-prediction=true
otonom.conflict.turn-rate-deg-s=5
otonom.conflict.turn-confirmations=2
otonom.conflict.turn-limit-deg=180
# Check before a command (3.7)
otonom.conflict.command-check-m=150
otonom.conflict.loiter-radius-m=80
otonom.conflict.command-check-raise-m=30
```

Record'un kurucusu şunları doğrular: kritik eşikler uyarı eşiklerinden küçük olmalı, `critical-time` ≤ `lookahead` olmalı, `release-factor` ≥ 1 olmalı, süreler pozitif olmalı; `turn-rate-deg-s` > 0, `turn-confirmations` ≥ 1, `turn-limit-deg` 0'dan büyük ve en çok 360, `command-check-m` ve `command-check-raise-m` > 0, `loiter-radius-m` ≥ 0 olmalı. Hatalı yapılandırmada uygulama, `AlarmProperties`'teki gibi açılışta durur.

### 3.6 Kapılı dönüş hızı tahmini (soru 6'nın cevabı)

`TurnRateEstimator` her değerlendirmede (saniyede bir) tahmine giren her İHA'nın yer hızı yönünü (`vn/ve`, yoksa `heading` + `groundSpeed`) alır:

- **Ham dönüş hızı:** iki ardışık mesajın yön farkı (±180°'ye sarılmış) bölü mesaj zamanları arası süre. Aynı mesaj ikinci kez gelirse hiçbir şey değişmez.
- **Yumuşatma:** ham hızların üstel ortalaması (yeni örneğin ağırlığı 0,5). Tek bir sıçrama (ör. 12°'lik tek örnek) eşiği bir kez aşar, ikinci örnekte düşer.
- **Kapı:** yumuşatılmış hız **ardışık 2 örnekte** `turn-rate-deg-s` (5 °/s) üstünde ve aynı yönde olmalı; değilse dönüş hızı 0'dır ve İHA doğrusal tahmin edilir (yedek). Yön değişince sayım baştan başlar.
- **Sıfırlama:** 3 m/s altı hız, mesajlar arası 3 sn'den uzun boşluk ya da tahmine girmeyen bir değerlendirme geçmişi siler.
- **Yörünge:** dönen İHA sabit hızla, yönü dönüş hızıyla değişerek bir yay üstünde ilerler; yay en çok `turn-limit-deg` (180°) dönünce biter, sonrası düz çizgidir. 180° sınırı, bekleme dairesinin ötesini "sonsuza kadar dönüyor" diye varsaymaz: daireden çıkan İHA en geç yarım turda yeniden doğrusal tahmine döner. Yaş düzeltmesi de aynı yayla yapılır.
- **Hesap:** çiftten biri dönüyorsa iki İHA ufuk boyunca 0,25 sn adımla örneklenir (`ConflictGeometry.path`): en yakın yaklaşma en küçük yatay mesafeli örnek, ayrılık kaybı her iki eşiğin birlikte sağlandığı ilk örnektir (44 m/s kapanma hızında adım 11 m; kritik yarıçap 50 m). Hiçbiri dönmüyorsa 3.3'teki kesin çözüm kullanılır, sonuç değişmez.
- **Açma/kapama:** `otonom.conflict.turn-prediction=false` yalnız doğrusal tahmine döner (eski davranış).
- **Kapanma:** çiftten biri dönerken etkin alarmı tutan çıkış seviyesi yayın ve doğrusal tahminin büyüğüdür; alarm ancak ikisi de güvenli derse kapanır (4.4).

Doğrulama: 2026-12-26 kaydının yeniden oynatılması (`CollisionReplayTest`, bölüm 11.3).

### 3.7 Komut öncesi çakışma kontrolü

GOTO (haritadan "Noktaya git"; bölgeleri dolaşan ROUTE dahil), görev atama ve başlatma (`MISSION_UPLOAD`) ve operasyon başlatma gönderilmeden önce `CommandConflictChecker` hedefi havadaki diğer İHA'ların hedefleriyle karşılaştırır. **Komutu engellemez:** iki adımlı onayın metninde açık uyarı çıkar ve onay kutusu "+30 M İRTİFAYLA GÖNDER" seçeneği sunar.

- **Gönderilen İHA'nın hedefi:** GOTO'da tıklanan nokta ve seçilen irtifa; görevde açık görevin son noktası. Döngülü görevin hedefi yoktur, uyarı çıkmaz (karar: "Hedef/daire yok, atla").
- **Diğer İHA'ların hedefi** (havada, bağlantısı LOST olmayan): GUIDED'da en son görev değiştiren komut PENDING/ACCEPTED bir GOTO ya da ROUTE ise onun hedefi (ROUTE'ta son nokta), yoksa bulunduğu yer; AUTO'da yüklü ROUTE'un ya da açık `MISSION_UPLOAD`'un son noktası (döngü atlanır); RTL'de home, `simFaults.rtlAltitudeM` biliniyorsa home + RTL irtifasında, bilinmiyorsa şu anki irtifada; LOITER'de bulunduğu yer. Diğer modlar karşılaştırılmaz.
- **İrtifa:** karşılaştırma deniz seviyesine göredir: eve göre irtifa + İHA'nın home irtifası (HOME_POSITION, yoksa `altMsl − altRel`). TERRAIN çerçeveli hedefler ve home irtifası bilinmeyenler uyarı üretmez (bilinmeyen değer alarm tetiklemez).
- **Kural:** irtifa farkı UYARI dikey eşiğinin (`warn-vertical-m`, 20 m) altındaysa: hedefler arası mesafe `command-check-m`'den (150 m) azsa "IHA-2'nin hedefine 90 m, aynı irtifa"; değilse daire kenarları arası mesafe (`max(0, d − 2 × loiter-radius-m)`, yarıçap 80 m: SITL'in `WP_LOITER_RAD`'ı) 150 m'den azsa "IHA-2'nin bekleme dairesine 40 m, aynı irtifa". 5 m altı fark "aynı irtifa", üstü "irtifa farkı N m" yazılır. İyelik eki sayının okunuşuna göredir (IHA-1'in, IHA-2'nin, IHA-4'ün).
- **+30 m:** her uyarı, hedef `command-check-raise-m` (30 m) yukarıda olsaydı çakışmanın kalkıp kalkmayacağını (`raisedClear`) söyler; kalkmayanlar onay kutusunda "+30 m ile de IHA-4 aynı irtifa bandında kalır" diye yazılır. Düğme GOTO'da hedef irtifasını 30 m artırır (en çok 500 m). Görev ve operasyonda (karar: "Tüm görev +30 m, tek sefer") uyarı alan İHA'nın görevindeki bütün noktalar bu gönderimde 30 m yükseltilir, kalkıştaki ilk irtifa dahil; kayıtlı görev değişmez, sonraki bir RESUME_MISSION yüklemesi kayıtlı irtifaları kullanır.
- **Operasyon:** görevi olan bütün İHA'ların hedefleri hem havadaki diğer İHA'larla hem de listede kendinden önceki operasyon İHA'larıyla karşılaştırılır (uyarı sonrakine yazılır, +30 m onu yükseltir). Görevli İHA'lar havadaki İHA olarak karşılaştırılmaz (başlatma uçtuklarını değiştirir); yedek (görevsiz) İHA'lar karşılaştırılır.
- **API (geriye uyumlu, hepsi isteğe bağlı):** `POST /api/drones/{id}/route/preview` cevabına `conflicts`; `POST /api/missions/{id}/validate?droneId=` ve `POST /api/missions/validate?droneId=` cevabına `conflicts`; `POST /api/missions/{id}/launch`, `/assign` ve `/reload` gövdesine `altOffsetM` (0–100); yeni `GET /api/operations/{id}/conflicts`; `POST /api/operations/{id}/start` için isteğe bağlı gövde `{"altOffsetsM": {"2": 30}}`. `CommandConflictDto`: `droneId`, `peerDroneId`, `kind` (TARGET / CIRCLE), `distanceM`, `verticalM`, `raiseM`, `raisedClear`, `message`. Komut mesajlarının biçimi değişmez (`docs/contracts/command-v1.md`).
- **Arayüz:** uyarılar onay metninin hemen altında, her biri bir satır, `--warn-text` renginde ("Çakışma uyarısı: …"; operasyonda İHA adıyla). Eylemin birincil düğmesi yerinde kalır; "+30 M İRTİFAYLA GÖNDER" çerçeveli (ikincil) düğme olarak yanına gelir, VAZGEÇ hayalet kalır. Uyarı yoksa ne satır ne düğme görünür. Kontrol cevap vermezse onay uyarısız açık kalır; kontrol hiçbir zaman komutu bekletmez. Yerler: kartın onay kutusu (GOTO), görev düzenleyicinin ATA ve BAŞLAT onayı, listedeki BAŞLAT satırı, operasyonun BAŞLAT onayı.

### 3.8 Dikey hız yalnız sürüyorsa ileriye uzatılır

**Kayıt (2026-12-27, alarm 15756, IHA-2 ↔ IHA-3, saatler UTC).** IHA-2 ve IHA-3 eve dönmüş, 130 m ve 160 m'de (kademeli RTL irtifası, 30 m ara) daire çiziyordu. Süren operasyon yoktu: 3003 "Harput Gözetleme" 16:36:01'de tamamlanmıştı; alarm bu yüzden hiçbir operasyon günlüğünde yoktur. 16:39:05,7'de IHA-2'ye LAND verildi. Otopilot AUTO'ya geçip iniş dizisine dönerken bir saniyelik bir yunuslama yaptı:

| Değerlendirme | IHA-2 dikey hız | Yatay ayrım | Dikey ayrım | Olan |
|---|---|---|---|---|
| 16:39:06,967 | −0,6 m/s | ≈ 194 m | 30,2 m | — |
| 16:39:07,967 | **+2,25 m/s** | 182 m | 29,3 m | KRİTİK açıldı: "9 sn içinde 3 m yatay, 10 m dikey yaklaşacak" |
| 16:39:08,967 | −1,6 m/s | ≈ 167 m | 28,7 m | koşul yok; `critical-hold` alarmı KRİTİK tutuyor |
| 16:39:12,967 | −1,0 m/s | ≈ 135 m (en yakın) | 34,5 m | — |
| 16:39:17,967 | −1,5 m/s | 243 m | 40 m | UYARI'ya indi |

Gerçekte dikey ayrım **28,7 m'nin altına hiç inmedi** (UYARI yarı yüksekliği 20 m, KRİTİK 15 m). Tek örnekteki +2,25 m/s 30 sn boyunca uzatılınca 30 m'lik ayrım kâğıt üzerinde kapandı.

**Kural (`VerticalRateEstimator`).** İleriye uzatılan dikey hız, bu ve önceki örneğin ikisi de aynı yöndeyse (ikisi de tırmanış ya da ikisi de alçalış) mutlak değeri küçük olanıdır, değilse 0'dır. İlk kez görülen ya da mesajları arasında 3 sn'den uzun boşluk olan İHA kendi değeriyle alınır. Aynı mesaj ikinci kez gelirse bir şey değişmez.

**Gerçek yaklaşma neden gizlenmez:**
- Şu anki konum ve irtifa her zaman olduğu gibi kullanılır: silindirin içindeki çift, hızlar ne olursa olsun alarmdır.
- Yatay tahmin (3.3, 3.6) değişmez. Aynı irtifada kesişen iki iniş, 3. İHA 30 m aşağıda varsayılan aynı kayıtla sınanır ve alarm verir.
- Süren bir alçalış ya da tırmanış ikinci örnekten itibaren kullanılır. Bedeli en çok bir örnek (1 sn) gecikmedir; KRİTİK yine tek değerlendirmede açılır.
- Yalnız iniş moduna bakan bir istisna **yoktur**: "iniyor" diye eşik gevşetmek gerçek bir yaklaşmayı gizlerdi. Kural her uçuş evresinde aynıdır; ani tırmanış sıçraması kalkışta ve mod değişiminde de olur.

**Kalan sınır:** İki örnekten uzun süren bir manevra (ör. 3 sn'lik tırmanış sonra düzleşme) yine uzatılır. Yatayda dönüş yayı bu kayıtta "3 m" diyordu (gerçekte 135 m); yanlış alarmı önleyen dikey ayrımdır, iki İHA aynı irtifada olsaydı alarm doğru olarak (silindire 150 m'den girdikleri için) çıkardı.

## 4. Alarm

### 4.1 Tür

`AlarmType.COLLISION_RISK`: havadaki iki İHA'nın önümüzdeki `lookahead` içinde koruma silindirine gireceği tahmin ediliyor. UYARI ya da KRİTİK olabilir. Arayüzdeki adı "Çarpışma riski".

### 4.2 Çift başına tek alarm

- **Çift anahtarı:** `DronePair(low, high)`, küçük id her zaman önde. (1,2) ile (2,1) aynı çifttir.
- **Şema:** `V13__alarm_peer_drone.sql`. `alarm` tablosuna boş bırakılabilir `peer_drone_id integer` sütunu ve `idx_alarm_peer_cleared (peer_drone_id, cleared_at)` dizini eklenir. Çift alarmında `drone_id = low`, `peer_drone_id = high` olur. Diğer bütün alarmlarda sütun `null` kalır. V2 değiştirilmez.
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
| KRİTİK → UYARI | KRİTİK koşulu, `release-factor` ile genişletilmiş eşiklerle (62,5 m / 18,75 m / 18,75 sn) `critical-hold` (10 sn; önceden `clear-after`, 5 sn) boyunca görülmedi. KRİTİK'e çıkmış alarm koşul geçtikten sonra en az bu kadar KRİTİK kalır |
| UYARI → kapanma | UYARI koşulu, genişletilmiş eşiklerle (187,5 m / 25 m) `clear-after` boyunca görülmedi |

Genişletilmiş (çıkış) koşulu, çiftten biri dönerken **iki tahminden biri** görüyorsa görülmüş sayılır (`ConflictAssessment.releaseLevel`, doğrusal ve yay tahmininin büyüğü): etkin bir alarm ancak ikisi aynı anda güvenli derse kapanır ya da düşer. Açılış ve KRİTİK'e çıkış yalnız seçili tahminle (dönen İHA'da yay) yapılır. Amaç ISA-18.2'deki titreşen (chattering) alarmı önlemek: tek bir yaklaşma tek alarmdır; tahmin modeli kısa bir an güvenli dediği için kapanıp yeniden açılmaz.

Çıkış eşiklerinin girişten geniş olması, sınırda uçan bir çiftin (ör. 148–152 m arası salınan) alarmının kapanıp yeniden açılmasını önler. CPA geçildikten sonra `t_cpa = 0` olur ve İHA'lar uzaklaşmaya başlar. Mesafe 187,5 m'yi aşınca 5 sn sayılır, ardından alarm kapanır.

`clear-after` motorda tüm türler için ortaktır (3 sn). Çift alarmının türe özgü süresi motora eklenmedi; kural, koşulu genişletilmiş eşikler ve kendi zamanlayıcısıyla raporlamayı sürdürür: motor sade kalır, histerezisin tamamı tek yerde ve test edilebilir olur.

### 4.5 ISA-18.2 uyumu

- **Onay ve kapanma ayrı.** Mevcut `AlarmService` davranışı aynen kullanılır. Onaylanan alarm etkin kalır ve yanıp sönmeyi bırakır. Koşul geçince alarm kapanır, onaylanıp onaylanmadığından bağımsız. KRİTİK'e çıkış onayı siler ve operatörden yeniden onay ister.
- **Çift başına tek alarm.** Aynı olay için iki ayrı alarm (IHA-1'de ve IHA-2'de) açılmaz. Bu, ISA-18.2'nin aynı kök neden için birden fazla alarm üretmeme (alarm sel/tekrar) ilkesine uyar. Onay iki İHA'dan herhangi birinin kartından ya da alarm yığınından tek sefer verilir.
- **Öncelik.** KRİTİK, kalkış ve batarya kritikleriyle aynı en üst öncelikte. Yığında süreye göre sıralanır, mevcut kural değişmez.
- **Kapanmış ama onaylanmamış alarm.** ISA-18.2'deki "normale döndü, onaylanmadı" (RTN unack) durumu. Arayüz diğer türlerde kapanan alarmı yığından kaldırır. Çarpışma riski 10–20 sn içinde geçip gidebileceği için operatör hiç görmeden kapanabilir. Olay günlüğüne yine de yazılır (bölüm 6). Bu yüzden kapanan ama onaylanmamış KRİTİK çift alarmı yığında soluk ve `GEÇTİ` etiketiyle onaylanana kadar kalır (mandallı alarm; bölüm 10, karar 4).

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

- `OperationEventRecorder` tek İHA'lık alarmı `alarm.droneId`'nin süren operasyonuna yazar. Çift alarmında **iki İHA'nın** süren operasyonlarına yazılır. İkisi aynı operasyondaysa tek satır olur, farklı operasyonlardaysa her birine bir satır.
- `drone_id`, o operasyondaki İHA'dır. İkisi de aynı operasyondaysa küçük id kullanılır. `ref_id` alarmın id'sidir.
- **Özet (`OperationEventSummary`):**
  - Oluşma: `IHA-1 ↔ IHA-2: Çarpışma riski oluştu: 18 sn içinde 35 m yatay, 5 m dikey yaklaşacak`
  - Doğrudan KRİTİK açılma: `IHA-1 ↔ IHA-2: Çarpışma riski oluştu (kritik): …`
  - KRİTİK'e çıkış: `IHA-1 ↔ IHA-2: Çarpışma riski kritik: …` (bugünkü gibi alarm başına bir kez)
  - Onay ve kapanma: bugünkü kalıpla. Kapanma satırına çiftin ulaştığı en küçük mesafe eklenir: `… kapandı (en yakın 41 m / 4 m)`. Bu değer, kuralın alarm boyunca tuttuğu en küçük anlık mesafedir ve sonradan inceleme için en değerli bilgi.
- **Önem:** Olay günlüğünün önemi (INFO/WARN/ERROR) komutlar için tanımlı (V12). Alarm satırları bugünkü gibi INFO yazılır. Kritik bir alarmın günlükte öne çıkması gerekip gerekmediği ayrı bir konudur, bu özellikte değiştirilmez.
- `docs/contracts/operation-events-v1.md`'ye özet kalıbı eklendi. Yeni bir olay türü gelmedi (ALARM kullanılır), bu yüzden değişiklik geriye uyumludur.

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
- KRİTİK → UYARI düşüşü `critical-hold` (10 sn) bekler; süre içinde dönen KRİTİK aynı alarmdır. Kapanma `clear-after` bekler.
- En küçük mesafe alarm boyunca doğru tutulur.

`VerticalRateEstimatorTest` (3.8): tek örneklik yunuslama 0 sayılır; süren alçalışın küçük değeri alınır; aynı mesaj, boşluk ve unutulan İHA; süren bir alçalışla diğerinin üstüne inen İHA yine risktir.

`ConflictPropertiesTest`: hatalı eşik sıralaması ve dönüş/komut öncesi kontrol ayarları açılışta reddedilir.

`TurnRateEstimatorTest` (3.6): sürekli dönüş ikinci örnekten sonra kullanılır; sola dönüş negatif; 3 °/s doğrusal kalır; tek sıçrama yumuşatmayla elenir; yön değişince sayım baştan; kuzeyden geçişte sarma; yavaşlama, 3 sn'lik boşluk ve unutulan İHA sıfırlar; aynı mesaj bir şey değiştirmez.

`ConflictGeometryTest` (eğri): yay üstünde çeyrek ve yarım tur, sınırdan sonra düz çizgi, parça parça ilerletmeyle aynı yer; yan yana dönen iki İHA teğetleri buluşsa da çakışmaz; doğrusal tahminin kaçırdığı, dönerek diğerinin yoluna giren İHA UYARI verir (≈71 m).

`CommandConflictCheckerTest` (3.7): daire 40 m (CIRCLE), hedef 100 m (TARGET), bant dışı ve uzak daireler, +30 m'nin 15 m yukarıdaki İHA'yı kurtarmaması, AUTO'da açık görevin son noktası, döngü ve TERRAIN atlanır, RTL'de home + RTL irtifası, LOITER'de bulunduğu yer, yerdeki/LOST/başka moddaki İHA'lar, bilinmeyen home irtifası, birlikte gönderilen hedefler, kapalı ayar, iyelik eki.

`CollisionReplayTest`: 2026-12-26 kaydının yeniden oynatılması (bölüm 11.3), "tek geçiş tek alarm" doğrulaması dahil; 2026-12-27 iniş kaydı (`sitl-2026-12-27-1939.csv`, 3.8): alarm çıkmaz, IHA-3 30 m aşağıda varsayılan aynı kayıtta çıkar.

### 8.2 Bileşen testleri

- `AlarmEngineTest`: çift alarmı tek alarm olarak açılır. Çiftten biri donunca alarm tutulur, bağlantı dönünce tam `clear-after` bekler. Tek İHA'lık alarmlar değişmez (mevcut testlerin hepsi geçer).
- `AlarmService` / `AlarmRepository` (gerçek PostGIS, Flyway V13 dahil): `peer_drone_id` yazılır ve okunur. `droneId=2` sorgusu çift alarmını döner.
- `AlarmControllerTest`: `peerDroneId` JSON'da görünür.
- `ConflictControllerTest`: `GET /api/conflicts` yalnız etkin alarmlı çiftleri döner.
- `OperationEventRecorderTest`: aynı operasyondaki çift tek satır, farklı operasyonlardaki çift iki satır. KRİTİK'e çıkış bir kez yazılır.
- Kenar adaptörü (`pytest`): `GLOBAL_POSITION_INT.vx/vy/vz` cm/s → `vn/ve/vd` m/s dönüşümü. Mesaj yoksa `null`.
- Arayüz mantığı: yeni `conflict-logic.js` ve `ConflictLogicJsTest` (mevcut `ImpactLogicJsTest` düzeninde). Kapsam: başlık metni, saniye biçimi, "geçiyor", çizimin yalnız etkin alarmda yapılması, bayat gösterim.
- Ekran: Edge ve Playwright ile başsız ekran görüntüsü. Koyu ve açık temada kart ve harita çizimi, 1366×768.

### 8.3 SITL senaryosu (plan, script henüz yazılmadı)

Planlanan script `sim/missions/carpisma_demo.py`. `arti_ciz.py` gibi pymavlink'le SERIAL2'den bağlanır, ama hareket komutlarını **core üzerinden** (REST, GOTO) verir; böylece zincirin tamamı denenir. `ihalari-baslat.bat` `FLEET_SIZE=2` ile başlatılır.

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

### 8.4 Canlı uçuş gözlemi (2026-12-27)

Üç İHA'lı "Harput Gözetleme" operasyonunda (100, 140 ve 180 m'de ayrı rotalar) görülenler:

- **Eş zamanlı kalkış:** evler 30 m aralıklı olduğundan üç çiftin üçünde de `COLLISION_RISK` açıldı ve KRİTİK oldu (ikisi doğrudan KRİTİK açıldı, IHA-1 ↔ IHA-3 altı saniye sonra yükseldi); en yakın geçiş 18 m yatay / 7 m dikeydi. İHA'lar ayrılınca 30–46 sn'de kapandılar. Uyarı doğrudur ama her toplu kalkışta beklenmelidir; kalkışları aralıklı yapmak açık bir iştir.
- **Görev sırasında** çarpışma alarmı açılmadı.
- **Toplu RTL:** operasyon tamamlanınca üç İHA 100, 130 ve 160 m'ye geçti ve evin çevresinde dönerken (yaklaşık 3 dk) çarpışma alarmı açılmadı (karar 2'nin doğrulaması).
- **İnişe geçiş:** IHA-2'ye 130 m'de `LAND` verilince İHA kısa süre 2 m/s ile tırmandı; bu tırmanma 30 sn ileri taşınınca 160 m'deki IHA-3 ile UYARI açıldı (19:39:07), İHA alçalınca 16 sn sonra kapandı. Gerçek dikey ayrım 29 m'nin altına inmedi: kısa dikey hız sıçramasından doğan bir yanlış alarm. Dikey hız yumuşatılmıyor; bu da açık bir iştir.

Ölçülmeyenler: kafa kafaya ve kesişen geçişlerde uyarının ne kadar erken geldiği, rüzgârlı koşu, bağlantı kopması sırasında yaklaşma (8.3).

## 9. Uygulama aşamaları

| Aşama | İçerik | Bitti sayılması için |
|---|---|---|
| 1. Telemetri | Adaptörde `vn/ve/vd`, `TelemetryMessageDto.Velocity` alanları | pytest ve core DTO testleri geçer, eski mesaj okunur |
| 2. Hesap | `conflict` paketi, `ConflictProperties`, `ConflictGeometry`, `ConflictDetector` | 8.1 hesap testleri geçer; henüz alarm yok |
| 3. Alarm | V13, `AlarmKey` çift desteği, `FleetAlarmRule`, `CollisionRiskRule`, histerezis, sorgu, `AlarmDto.peerDroneId`, olay günlüğü | 8.1 kural ve 8.2 core testleri geçer; mevcut alarm testlerinin hepsi değişmeden geçer |
| 4. Arayüz | `/topic/conflicts`, `GET /api/conflicts`, alarm kartı, harita, liste ve kart satırı, DESIGN.md güncellemesi | JS testleri, Playwright görüntüleri, DESIGN.md kabul listesi |
| 5. SITL doğrulama (**kısmen**, 8.4) | `carpisma_demo.py`, senaryolar, eşik ayarı | 8.3 kabul ölçütleri, sonuçlar bu belgeye eklenir |
| 6. Kaçınma (yapılmadı) | Bölüm 10, karar 1'deki B seçeneği | Ayrı tasarım eki |

Aşama 1–4 bitti.

## 10. Kararlar (2026-12-26)

| Soru | Karar | Uygulamadaki karşılığı |
|---|---|---|
| 1. Kaçınma | **A, yalnız uyarı.** B (operatör onaylı önerilen manevra) sonraki aşama | Core hiçbir komut göndermez (4.7). Aşama 6 ayrı tasarım eki olarak kalır |
| 2. Toplu RTL | **Evet, RTL irtifaları kademeli** | Adaptör kurulumda her İHA'ya RTL irtifası = taban + adım × (droneId − 1) yazar (`RTL_ALTITUDE` m; ArduPlane 4.5 öncesinde `ALT_HOLD_RTL` cm; hangisi cevap verdiyse İHA başına hatırlanır, 11.2) (taban 100 m, adım 30 m; `ADAPTER_RTL_ALT_BASE_M`, `ADAPTER_RTL_ALT_STEP_M`) ve `PARAM_VALUE` ile doğrular. `FAULT_LOW_ALTITUDE_OFF` ve `FAULT_RESET` bu kademeli değere döndürür. Ayrıntı: `docs/contracts/command-v1.md`, "Kademeli eve dönüş irtifası" |
| 3. Dikey UYARI eşiği | **20 m** | `otonom.conflict.warn-vertical-m=20`. Planlı 20 m ayrım (`ALT_STEP = 20`) UYARI üretmez; tam sınırdaki salınım histerezisle (25 m çıkış) tek alarmda kalır |
| 4. Kapanmış ama onaylanmamış KRİTİK | **Evet, yalnız çarpışma alarmında** | Alarm boyunca bir kez KRİTİK olmuş, onaylanmadan kapanmış `COLLISION_RISK` alarmı yığında soluk ve `GEÇTİ` etiketiyle onaylanana kadar kalır (mandallı gösterim). Diğer türler değişmez. Sayfa yeniden yüklenince sunucudan son 1 saatte kapanmış ve son seviyesi KRİTİK olanlar geri alınır (KRİTİK→UYARI→kapandı zinciri yeniden yüklemede bilinemez) |
| 5. Başlıktaki saniye | **`t_cpa`** | Kart başlığı ve haritadaki ◇ aynı saniyeyi gösterir |
| 6. Dönüşteki İHA'lar | İlk sürümde doğrusal tahmindi. **2026-12-26 kaydından sonra: kapılı dönüş hızı tahmini** | Yumuşatılmış yön değişim hızı, ardışık 2 örnekte 5 °/s üstü, en çok 180° yay, sonra düz; kapı açılmazsa doğrusal tahmin yedektir; `otonom.conflict.turn-prediction` ile kapatılabilir (3.6, 11.3) |
| 7. Kapsam dışı kalanlar | **Kapsam dışı** | Havadaki–yerdeki İHA ve insanlı trafik (ADS-B) yok |
| 8. Bayat veriyle tahmin | **Hayır** | Bayat veriyle yeni alarm açılmaz; etkin alarm motorun dondurma kuralıyla tutulur (4.6) |
| 9. Komut öncesi kontrol (B) | **Uyarı, engel yok; +30 m seçeneği** | Hedef ya da bekleme dairesi havadaki başka bir İHA'nınkine aynı irtifa bandında 150 m'den yakınsa onay metninde uyarı ve "+30 M İRTİFAYLA GÖNDER" (3.7) |
| 10. +30 m görevde | **Tüm görev +30 m, tek sefer** | Görev, başlatma ve operasyon başlatmada uyarı alan İHA'nın görevindeki bütün noktalar yalnız bu gönderimde yükselir; kayıtlı görev değişmez (`altOffsetM`, `altOffsetsM`) |
| 11. Döngülü görev | **Hedef/daire yok, atla** | Döngülü görev ne gönderilen ne de havadaki İHA olarak karşılaştırılır; yalnız bekleme dairesiyle biten hedefler (GOTO, ROUTE, açık görevin son noktası, RTL'de home, LOITER) |

Bölüm 3.4 ve 3.5'teki dikey UYARI eşiği karar 3 gereği 30 m değil 20 m'dir (çıkış eşiği 25 m).

### Karar 1'in seçenekleri

| Seçenek | Ne yapar | Artısı | Eksisi |
|---|---|---|---|
| A. Yalnız uyarı | Bu belge | Basit, öngörülebilir, yanlış manevra riski yok | Karar ve tepki süresi operatörde; 15 sn dar olabilir |
| B. Önerilen manevra, operatör onaylı | KRİTİK'te kart bir öneri gösterir (ör. "IHA-1 +40 m tırman, IHA-2 −40 m alçal") ve tek tuşla, iki adımlı onayla (ilke 4) iki komutu birlikte gönderir | Operatör yetkisi korunur, tepki süresi kısalır; mevcut komut kanalı ve `CommandRules` kullanılır | İrtifa değişikliği için AUTO'dan GUIDED/GOTO'ya geçmek görevi bozar; görevi devam ettirmek ayrı bir adım olur. Önerinin kendisi de yeni bir çatışma yaratmamalı (başka İHA'lara karşı denetlenmeli) |
| C. Core'dan otomatik manevra | KRİTİK ve `t_los` ≤ N sn iken operatör bir şey yapmadıysa core B'deki komutları kendisi gönderir (`otonom.conflict.auto-avoid=false` varsayılan). Projede `BingoReturn` ve kritik batarya inişi gibi örnekleri var | En hızlı tepki | Komut gecikmesi ve 10 sn ömür; bağlantı kopukken çalışmaz; yanlış alarmda gereksiz manevra; iki İHA'ya giden komutlardan biri reddedilirse yarım manevra kalır; sertifikasyonu ve test yükü en ağır olan |
| D. Otopilotun kendi kaçınması | Adaptör diğer İHA'ların konumlarını her otopilota `ADSB_VEHICLE` olarak besler, ArduPilot'un `AP_Avoidance` (`AVD_*`) özelliği karar verir | Karar uçakta verilir, core'un gecikmesi yok | Yine adaptörün bağlantısına bağlı; `AVD_*` davranışının ArduPlane SITL'de doğrulanması gerekir (bu belge için denenmedi); core ve otopilot aynı anda farklı karar verebilir |

Seçilen A'dır. B, SITL'de ölçülecek tepki sürelerine göre aşama 6 olarak eklenebilir. C ancak B güvenilir çıkarsa ve ayar arkasında düşünülür. D ayrı bir araştırma konusudur.

## 11. 2026-12-26 SITL kaydının analizi (22:47–22:51)

Kaynak: o akşamki SITL uçuşunun telemetri ve alarm tabloları (yerel 22:46:30–22:51:30, UTC 19:46:30–19:51:30), üç İHA (IHA-1 yerde, MANUAL). Saatler UTC'dir (yerel = UTC + 3).

### 11.1 Ne oldu

| Alarm | Açılış | Mesaj | Gerçekte |
|---|---|---|---|
| 5902 | 19:46:45 | Kalkış, 67 m / 20 m | Kalkış sırasında yan yana; bu analizin konusu değil |
| 5903 (UYARI) | 19:48:02.8 | kayıtlı son mesajı "Şu an 195 m yatay, 0 m dikey ayrımda; yaklaşmıyorlar" | IHA-3 GOTO hedefine dönüp bekleme dairesine girdi; kuzeye (6°) uçan IHA-2 dairenin içinden geçti. Gerçek en yakın geçiş **≈35 m, 19:48:08**. Uyarı geçişten yalnız ≈5,7 sn önce geldi: IHA-3 dönerken doğrusal tahmin onu yanlış yöne uzatıyordu |
| 5904 (UYARI → KRİTİK) | 19:48:40.8 | "21 sn içinde 71 m yatay, 0 m dikey yaklaşacak (şu an 208 m / 0 m)" | İki İHA yan yana iki bekleme dairesinde (≈13,3 °/s, 23,4 m/s, etkin yarıçap ≈100 m) dönüyordu; gerçek mesafe hiç **159 m'nin altına inmedi**. Doğrusal tahmin teğetleri birbirine uzattı: **yanlış alarm** |
| 5905 (UYARI) | 19:50:10.8 | "148 m … yaklaşmıyorlar" | İkisi de RTL'de, **aynı 100 m'de** evlerinin çevresinde: gerçek yakınlaşma 148 m |

Diğer bulgular:
- 19:48:50'den sonra iki İHA RTL'de `alt_rel` 100 m'deydi: kademeli RTL irtifası (karar 2) **hiç uygulanmamıştı**. Sebep 11.2.
- 19:47:12'den önceki bütün telemetri geç (late) gelmişti (outbox birikmesi); canlı duruma girmedi, analiz 19:47:13.8'den başlar.
- Rüzgâr yoktu: yer izi ile yaw arasındaki fark 1°'nin altında (ör. 185,72° / 186,45°).

### 11.2 RTL irtifası parametresi

`~/ardupilot`'taki SITL "ArduPlane V4.8.0-dev". ArduPlane 4.5'te `ALT_HOLD_RTL` (cm, tamsayı) `RTL_ALTITUDE` (m, ondalıklı) oldu (ArduPilot `Parameters.cpp`: "PARAMETER_CONVERSION - Added: Dec-2023 for ArduPlane-4.5"; değişiklik 2024-01-18). Eski ad okunduğunda otopilot cevap vermez; adaptör yalnız `ALT_HOLD_RTL`'yi denediği için kademeli kurulum, `FAULT_LOW_ALTITUDE` aç/kapat, `FAULT_RESET`, iniş dizisi ve `simFaults` 4.5 ve sonrasında çalışmıyordu. Artık her yer önce `RTL_ALTITUDE`'u, cevap yoksa `ALT_HOLD_RTL`'yi dener ve çalışanı İHA başına hatırlar (`docs/contracts/command-v1.md`, "RTL irtifası parametresi"). Bingo ve operasyon RTL'i irtifa taşımadığı için otopilotun kendi değerini, yani kademeli değeri kullanır.

Adaptörün kullandığı diğer parametreler 4.8.0-dev'de aynı adla duruyor: `TKOFF_ALT`, `WP_RADIUS`, `NAVL1_PERIOD`, `TERRAIN_ENABLE`, `TERRAIN_FOLLOW`, `RTL_AUTOLAND`, kullandığı bütün `BATT_*` (`FS_LOW_ACT`, `FS_CRT_ACT`, `CAPACITY`, `LOW_MAH`, `CRT_MAH`, `LOW_VOLT`, `CRT_VOLT`, `AMP_PERVLT`, `LOW_TIMER`), `FENCE_ACTION/TYPE/ENABLE`, `SIM_BATT_CAP_AH`, `SIM_GPS1_ENABLE`. `WP_LOITER_RAD` da duruyor (varsayılan 60, SITL `plane.parm` 80; adaptör kullanmıyor, 3.7'deki yarıçap ayardan gelir). `SIM_GPS_DISABLE` artık yok; adaptör zaten `SIM_GPS1_ENABLE`'a düşüyordu. Aynı dönüşüm bloğundaki öbür yeniden adlandırmalar (ör. yunuslama trimi → `PTCH_TRIM_DEG`, seyir hızı, en küçük yer hızı, irtifa ve yatış sınırları) adaptörü etkilemiyor.

### 11.3 Yeniden oynatma (`CollisionReplayTest`)

Fikstür `core/src/test/resources/conflict/sitl-2026-12-26-2247.csv`: alarm motorunun o akşam gördüğü gibi, her değerlendirme anında (saniyede bir, alarmların açıldığı .823'te) her İHA'nın o ana kadar alınmış ve geç olmayan en yeni mesajı. Telemetri tablosunda `vn/ve/vd` sütunu olmadığından hızlar 10 Hz konumların ±0,1 sn merkezî farkıdır (rüzgârsız SITL'de yer hızıyla aynı). Gerçek alarm motoru ve `CollisionRiskRule` bu satırlarla sürülür.

"O akşamki çekirdek" sütunu doğrusal tahmin ve 5 sn'lik KRİTİK→UYARI ile (o akşamki ayarlar) oynatılır; diğer ikisi bugünkü ayarlarla (`critical-hold` 10 sn, çıkışta iki tahminin büyüğü).

| | O akşamki çekirdek | Doğrusal tahmin, bugünkü histerezis | Kapılı dönüş tahmini (varsayılan) |
|---|---|---|---|
| Geçiş (5903) | 19:48:02.8 UYARI (gerçekteki anla aynı), 19:48:04.8 KRİTİK; geçişten 5,7 sn önce | Aynı açılış; KRİTİK 19:48:20.8'e kadar, 19:48:30.8 kapandı | **19:47:43.8 KRİTİK** ("13 sn içinde 44 m"; geçişten 24,7 sn önce: IHA-3'ün hedefe dönüşü yay boyunca IHA-2'ye uzanıyor). 10 sn KRİTİK kaldı, 19:47:54.8 UYARI'ya indi, **aynı alarm** 19:47:59.8'de yeniden KRİTİK ("9 sn içinde 42 m"; IHA-3 daireye girdi), 19:48:27.8'de UYARI |
| Yan yana daireler (5904) | 19:48:41.8 yeni UYARI ("20 sn içinde 67 m"), 19:48:43.8 KRİTİK ("19 sn içinde 34 m"): yanlış alarm | Aynı yanlış alarm (19:48:41.8 / 19:48:43.8), 19:48:58.8 kapandı | **Yeni alarm yok, KRİTİK yok.** Geçiş alarmı daireler 159–187 m aradayken (çıkış silindiri 150 × 1,25 = 187,5 m) UYARI olarak sürdü, 19:48:56.8'de kapandı (doğru davranış) |
| RTL (5905) | Açılmadı: yeniden oynatmada en yakın 150,9 m (gerçekte 148 m) | Açılmadı | 19:50:01.8 UYARI ("11 sn içinde 76 m") |

Sonuç: 5903'ün uyarısı belirgin biçimde erken gelir, 5904'ün ayrı yanlış alarmı çıkmaz ve **tek geçiş tek alarmdır** (`onePassIsOneAlarm`: geçiş boyunca bir açılış, bir kapanış, geçiş anında KRİTİK, hiçbir KRİTİK dönemi `critical-hold`'dan kısa değil). Önceki sürümde ilk KRİTİK 19:47:54.8'de kapanıp 19:47:59.8'de ikinci bir alarm olarak açılıyordu (titreşen alarm); artık kapanmıyor.

Kalan nokta: aynı alarmın içinde seviye 19:47:54.8'de UYARI'ya inip 5 sn sonra yeniden KRİTİK'e çıkıyor. Bu, ilk tahmindeki 10 sn'lik KRİTİK'ten sonraki 5 sn'lik boşluk; `critical-hold` 15 sn yapılırsa kalkar.

Toplu RTL'deki 5905 kök nedenle (aynı 100 m) ilgilidir; kademeli RTL irtifası artık 4.8'de de uygulanıyor ve 2026-12-27'de üç İHA'yla denendi: 100/130/160 m'deki toplu RTL'de çarpışma alarmı açılmadı (8.4; sonraki iniş komutunda yanlış bir alarm açıldı, 3.8).
