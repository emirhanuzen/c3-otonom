# OTONOM-C3

**Sabit kanatlı İHA filoları için gerçek zamanlı Komuta, Kontrol ve Haberleşme (C3) sistemi**

Fırat Üniversitesi Teknoloji Fakültesi, Yazılım Mühendisliği bitirme projesi · 2026–2027

OTONOM-C3, bir İHA filosunu canlı olarak izleyen, telemetriyi kaybetmeden kaydeden, sorunları kendisi tespit edip operatörü uyaran, yasak bölgeleri üç katmanda koruyan ve İHA'lara komut gönderip görev uçuran bir komuta-kontrol sistemidir.

Fiziksel İHA kullanılmaz. İHA'ları, gerçek İHA'larda da çalışan ArduPilot otopilot yazılımının simülasyon hali (ArduPlane SITL) uçurur. Yer sistemiyle haberleşme, gerçek İHA'larla aynı protokol olan MAVLink üzerinden yapılır. Operasyon bölgesi Elazığ'dır.
## Ekran görüntüleri

**Operatör arayüzü:** canlı filo, uçuş izleri ve yasak bölgeler

![Operatör arayüzü](docs/images/arayuz-genel.png)

**Aktif operasyon:** göreve çıkmış iki İHA; üst şeritte operasyon etiketi ve T+ sayacı

![Aktif operasyon](docs/images/operasyon-genel.png)

**Seçili İHA kartı:** yapay ufuk, pusula, yerden ve kalkışa göre irtifa, görev ilerlemesi, bağlı olduğu operasyon

![İHA kartı](docs/images/iha-karti.png)

**Rota planlama:** "Noktaya git" için yasak bölgeleri dolaşan A* rotası, gönderilmeden önce onaya sunulur

![Rota planlama](docs/images/rota-planlama.png)

**Görev planlama:** doğrulanmış çok noktalı görev, keskin dönüş uyarıları ve görevi uçan İHA'nın ilerlemesi

![Görev planlama](docs/images/gorev-planlama.png)

```
ArduPlane SITL ──MAVLink──► Kenar adaptörü ──► RabbitMQ ──► Core (Spring Boot) ──► PostGIS
   (İHA'lar)                (Python)              │           ├─ Kural motoru ve alarmlar
                                                  │           ├─ Yasak bölge, rota ve görev planlama
                                                  │           └─ REST API + WebSocket ──► Web arayüzü
                                                  │
        ◄──── MAVLink komutu ◄──── komut ◄────────┘◄──── komut ◄──── Operatör
```

- **Kenar adaptörü:** İHA'lardan MAVLink okur, sürümlü JSON'a çevirir, yerel tamponda tutar ve onaylı yayınla RabbitMQ'ya gönderir. Merkezden gelen komutları MAVLink'e çevirip uygular.
- **RabbitMQ:** Telemetri ve komut kanalları ayrıdır. Telemetride kayıt yolu (kayıpsız) ile canlı yol (sadece güncel veri) ayrılır; komutların 10 saniyelik ömrü vardır.
- **Core:** Telemetriyi tekrarsız olarak PostGIS'e kaydeder, İHA'ların canlı durumunu ve uçuş aşamasını tutar, kural motorunu çalıştırır, yasak bölge ve rota hesaplarını yapar, komutları doğrulayıp gönderir, operasyonları yönetir.
- **Web arayüzü:** Canlı harita, seçili İHA kartı (yapay ufuk, pusula, yerden ve kalkışa göre irtifa), alarm paneli, operasyon, görev ve bölge yönetimi.

Arayüz, komuta-kontrol yer istasyonlarının sakin ve veri yoğun ekran dilini izler: nötr grafit gri zemin, mavi vurgu, renk yalnızca anormal durumda, büyük harfli komut etiketleri ve üst şeritte tek lime etiket olarak aktif operasyon; kurallar [docs/DESIGN.md](docs/DESIGN.md) içindedir.

Mimari kararlar `docs/adr/`, mesaj sözleşmeleri `docs/contracts/`, arayüz tasarım rehberi `docs/DESIGN.md` içindedir.

## Özellikler

### Telemetri ve veri güvenilirliği
- İHA başına saniyede 10 telemetri mesajı; konum, irtifa, hız, batarya, GPS, mod, arazi ve navigasyon bilgisi.
- Kenar tamponu + onaylı yayın: 60 saniyelik kesintide bile veri kaybı yok.
- İHA, oturum ve sıra numarasıyla tekrarsız kayıt.
- 2 saniyeden eski veri kaydedilir ama canlı ekrana ve kararlara girmez.
- Bağlantı durumu: 3 sn altı çevrimiçi, 3–10 sn gecikmeli, 10 sn üstü kayıp.

### Kural motoru ve alarmlar
- Bağlantı kaybı, düşük batarya, GPS bozulması, alçak irtifa, araziye yakınlık, yasak bölge ihlali ve yaklaşma (30 sn tahmin), otopilot bölge koruması, rotadan sapma.
- ISA-18.2'ye uygun alarm yönetimi: onay ile kapanma ayrı; bağlantı yokken alarmlar dondurulur.
- Kritik bataryada havadaki İHA evde iner: her rota ve görevin sonunda bir iniş dizisi vardır ve otopilotun batarya koruması oraya atlar (bağlantı kopsa da çalışır). Core yedek olarak, ev yakınındaki ve henüz inmeyen İHA'ya bir kez iniş komutu gönderir.
- Bingo (dönüş enerjisi) koruması: eve dönüp inmek için gereken batarya, ölçülen tüketimle sürekli hesaplanır ve İHA kartında "Dönüş: %X" olarak görünür. Kalan, gerekene yaklaşınca uyarı, düşünce kritik alarm ve uçuş başına bir kez otomatik eve dönüş (RTL). Görev doğrulaması, görev + dönüş batarya menzilini aşıyorsa uyarır.

### Komuta ve kontrol
- Web arayüzünden havalan, bekle, noktaya git, göreve devam, eve dön, iniş, motoru kapat.
- Uçuş aşamasına göre (yerde, kalkıyor, havada, iniyor) tek bir kural tablosuyla komut izni; kullanılamayan her komutun sebebi gösterilir.
- Komutlar en fazla bir kez uygulanır; 10 saniyeden eski komut uygulanmaz.
- Otopilotun ret sebepleri (PreArm mesajları) Türkçe olarak gösterilir.

### Operasyon katmanı
Operasyon, birden fazla İHA'yı tek bir amaç altında toplar: ad ve amaç verilir, İHA'lar eklenir ve her birine uçacağı görev atanır (görevsiz İHA yedek olarak katılır). Operatör filoyu tek tek değil, operasyon üzerinden yönetir: başlat, duraklat, devam, tamamla, iptal.

```
Planlandı ──başlat──► Aktif ⇄ Duraklatıldı ──tamamla / iptal──► Tamamlandı / İptal
```

Tamamlama ve iptal hem aktif hem duraklatılmış operasyonda yapılabilir; biten operasyon geçmiş olarak kalır.

**Onay, saatli başlatma ve rapor:** operasyon başlatılmadan önce onaya gönderilir ve onaylanır (reddedilirse sebebiyle planlamaya döner). İsteğe bağlı planlanan başlangıç zamanı gelince sistem uçuş öncesi kontrol yapar ve operatöre geri sayımlı BAŞLAT onayı sorar; yalnız "otomatik başlat" seçiliyse kendisi başlatır. Biten operasyonun yazdırılabilir raporu vardır. Ayrıntı: [docs/design/saatli-operasyon.md](docs/design/saatli-operasyon.md).

- **Başlat:** görevi olan her İHA'nın görevi başlatılır (gerekirse kalkış, görev yükleme ve otomatik uçuş).
- **Duraklat:** süren görev başlatmaları iptal edilir, havadaki İHA'lar bekleme (LOITER) moduna geçer.
- **Devam:** havadaki İHA'lar görevlerine kaldıkları yerden döner; görevi henüz başlamamış İHA'nın görevi başlatılır.
- **Tamamla:** istenirse havadaki İHA'lar eve döner, istenmezse komut gönderilmez. **İptal:** havadaki İHA'lar eve döner (RTL).
- Bir İHA aynı anda en fazla bir aktif ya da duraklatılmış operasyonda olabilir. Ad ve amaç yalnızca planlama aşamasında değişir; İHA eklenip çıkarılması operasyon bitene kadar mümkündür, aktif operasyona eklenen İHA'nın görevi hemen başlatılır.
- **Güvenlik:** Operasyonun gönderdiği her komut tek tek İHA komutlarıyla aynı yoldan geçer; uçuş aşamasına dayalı kural tablosu (`CommandRules`) burada da geçerlidir. Bir İHA'nın reddi diğerlerini durdurmaz. Yerdeki, inen ya da eve dönen İHA'ya dokunulmaz: örneğin kritik batarya yüzünden otomatik olarak eve dönen bir İHA'ya duraklatmada bekleme ya da devamda göreve dönüş komutu gönderilmez.
- **Olay günlüğü:** Durum değişiklikleri, eklenen ve çıkarılan İHA'lar, gönderilen komutlar ve sonuçları, operasyondaki İHA'ların alarmları saat ve İHA etiketiyle kaydedilir ve WebSocket üzerinden canlı gösterilir. Atlanan ya da ertelenen komutlar uyarı, reddedilen ya da başarısız olanlar hata olarak işaretlenir.
- Arayüzde üst şerit aktif operasyonun adını ve T+ sayacını gösterir; İHA kartı İHA'nın hangi operasyonda olduğunu yazar.

**Operasyon listesi:** duruma göre süzme, İHA sayısı ve geçen süre

![Operasyon listesi](docs/images/operasyon-liste.png)

**Operasyon detayı:** amaç, İHA ve görev atamaları, eylemler ve canlı olay günlüğü

![Operasyon detayı](docs/images/operasyon-detay.png)

**Duraklatılan operasyon:** üst şeritte etiket yanında DURAKLATILDI rozeti; İHA'ya giden bekleme komutu ve kabulü günlükte

![Duraklatılan operasyon](docs/images/operasyon-duraklatildi.png)

### Yasak bölgeler (üç katman)
1. **Tespit ve tahmin:** Tüm filo için tek PostGIS sorgusuyla ihlal ve 30 saniyelik rota tahmini.
2. **Otopilot koruması:** Bölgeler sadeleştirilip MAVLink fence protokolüyle İHA'ya yüklenir; bağlantı kopsa bile uçak bölgeye girmez.
3. **Rota planlama:** Düz yol bölgeden geçiyorsa A* algoritmasıyla bölgeleri dolaşan en kısa güvenli rota hesaplanır.

Kalıcı bölgeler (havalimanı, askerî alanlar) OpenStreetMap'ten içe aktarılır; geçici (saatli) ve göreve özel bölgeler tanımlanabilir.

### Görev planlama
- Haritada çok noktalı görev çizme, kaydetme, `.waypoints` (QGC) dosyası içe aktarma.
- Her bacağın yasak bölgelere göre doğrulanması; otomatik düzeltme ve keskin köşe yumuşatma.
- Tek tuşla görev başlatma: gerekirse kalkış, görev yükleme ve otomatik uçuş.
- Mesafeye dayalı ilerleme yüzdesi; araya girilen komuttan sonra kaldığı yerden devam.
- Uçarken değiştirilen görev için sürüm kontrolü ve yeniden yükleme.

### Arazi takibi
- Yerden yükseklik otopilotun kendi arazi verisinden (MAVLink `TERRAIN_REPORT`) gelir; görevler "yerden" irtifayla uçulur.
- Otopilotta arazi verisi yoksa sistem otomatik olarak kalkışa göre irtifaya geçer ve bunu bildirir.

### Simülasyon ve test
- `sim` profilinde test sayfası ve arıza enjeksiyonu: batarya boşaltma, GPS kesme, bağlantı koparma, alçak irtifa.
- 1100'ü aşkın otomatik test (core 846, adaptör 271); veritabanı testleri gerçek PostGIS'e karşı çalışır.

## Teknolojiler

| Katman | Teknoloji |
| --- | --- |
| İHA simülasyonu | ArduPilot ArduPlane SITL, MAVLink 2 |
| Kenar adaptörü | Python, pymavlink |
| Mesaj kuyruğu | RabbitMQ |
| Core | Java 21, Spring Boot 4, Spring Data JPA, Flyway, WebSocket (STOMP), Swagger |
| Veritabanı | PostgreSQL, PostGIS, Hibernate Spatial, JTS |
| Arayüz | HTML/CSS/JavaScript, Leaflet, CesiumJS (3D görünüm), milsymbol (MIL-STD-2525) |
| Harita verisi | OpenStreetMap; arazi yüksekliği otopilottan (`TERRAIN_REPORT`) |
| Altyapı ve test | Docker Compose, WSL2 (Ubuntu), JUnit, pytest |

## Klasör yapısı

```
otonom-c3/
├── core/                 Spring Boot uygulaması (API, kural motoru, arayüz)
├── edge-adapter/         Python kenar adaptörü
├── sim/
│   ├── missions/         Örnek görevler ve demo script'leri
│   └── zones/            OpenStreetMap'ten alınmış kalıcı yasak bölgeler
├── baslatma-scriptleri/  Windows için tek tıkla başlatma dosyaları
├── docs/
│   ├── adr/              Mimari karar kayıtları
│   ├── contracts/        Telemetri ve komut mesaj sözleşmeleri
│   ├── DESIGN.md         Arayüz tasarım rehberi
│   └── images/
├── experiments/          İlk denemeler
└── docker-compose.yml    RabbitMQ ve PostGIS
```

## Çalıştırma

Gereksinimler: Docker Desktop, Java 21, WSL2 (Ubuntu) içinde ArduPilot ve Python sanal ortamları.

1. **Ortam değişkenleri:** `.env.example` dosyasını `.env` olarak kopyalayıp değerleri doldurun. `CESIUM_ION_TOKEN` isteğe bağlıdır: boşsa 3D görünüm düz arazi ve OpenStreetMap ile açılır.
   **İlk kurulum, ilk yönetici:** `.env` içine `OTONOM_ADMIN_USERNAME` (3-50 karakter: a-z, 0-9, nokta, alt çizgi, tire) ve `OTONOM_ADMIN_PASSWORD` (en az 8 karakter; `\`, `$` ve Türkçe karakter kullanmayın, dosya biçimi bunları değiştirebilir) yazın. Core, veritabanında hiç kullanıcı yokken bu hesabı YONETICI rolüyle oluşturur; değerler boşsa sebebini söyleyip durur. Varsayılan parola yoktur. İlk girişten sonra bu iki satır artık okunmaz, parolayı `.env`'den silebilirsiniz. Diğer hesapları arayüzde **KULLANICI** çekmecesinden ekleyin: operasyonu gönderen onaylayamadığı için onay akışı en az iki hesap ister.
2. **Altyapı:**
   ```bash
   docker compose up -d
   ```
3. **İHA'lar:** `baslatma-scriptleri/ihalari-baslat.bat` (ya da WSL'de `sim_vehicle.py` ile `--count` ve `--custom-location`).
4. **Kenar adaptörü:** `baslatma-scriptleri/adaptoru-baslat.bat` (ya da `edge-adapter/` içinde `python -m edge_adapter.main`).
5. **Core:** `core/` içinde
   ```bash
   ./mvnw spring-boot:run -Dspring-boot.run.profiles=sim
   ```
6. **Arayüz:** `http://localhost:8080` (giriş sayfası açılır), API belgesi `http://localhost:8080/swagger-ui.html` (YONETICI), RabbitMQ paneli `http://localhost:15672`.

Testler: `core/` içinde `./mvnw test` (PostGIS açık olmalı), `edge-adapter/` içinde `python -m pytest`.

Core testleri RabbitMQ kullanmaz: `core/src/test/resources/config/application.properties` kuyruk dinleyicilerini hiç oluşturmaz (`otonom.rabbit.enabled=false`; `autoStartup=false` yetmez, önbellekteki test bağlamı `start()` ile yeniden başlatılınca durdurulmuş dinleyiciler de başlar), komutları gerçek kuyruğa değil kaydeden sahte bir yayıncıya (`FakeCommandPublisher`) verir ve zamanlanmış işleri kapatır (`otonom.scheduling.enabled=false`). Böylece testler, çalışan core ve adaptör açıkken bile kuyruklardan mesaj almaz ve İHA'lara komut göndermez. Dinleyici mantığı dinleyici elle oluşturulup `onMessage` doğrudan çağrılarak, zamanlanmış bir iş metodu doğrudan çağrılarak test edilir. Gerçek broker gerektiren bir test `@Tag("rabbit")` ile işaretlenir, kendi `@TestPropertySource`'unda `otonom.rabbit.enabled=true` ve `spring.rabbitmq.port=5672` verir ve varsayılan koşuda çalışmaz; bunlar `./mvnw test -Dtest.excludedGroups= -Dgroups=rabbit` ile çalıştırılır.

## REST uç noktaları

Tüm uç noktalar açıklamalarıyla Swagger'da (`/swagger-ui.html`) listelenir. Hatalar `ProblemDetail` ile Türkçe açıklamayla döner; izin verilmeyen durum geçişleri 409 alır.

Bütün uç noktalar giriş ister (401) ve role bakar (403): IZLEYICI görüntüler; OPERATOR komut verir, görev ve operasyon yönetir; ONAYLAYICI ayrıca operasyon onaylar; YONETICI ayrıca bölgeleri ve kullanıcıları yönetir, Swagger ve actuator'ı açar. Yazan istekler `X-XSRF-TOKEN` başlığı ister. Ayrıntı: [docs/design/yetkilendirme.md](docs/design/yetkilendirme.md).

| Yöntem | Yol | Açıklama |
| --- | --- | --- |
| POST | `/login`, `/logout` | Giriş (form: `username`, `password`) ve çıkış |
| GET | `/api/auth/me` | Oturumdaki kullanıcının adı ve rolü |
| GET, POST | `/api/users` | Kullanıcılar; ekle (YONETICI) |
| PUT | `/api/users/{id}/role`, `/enabled`, `/password` | Rol, etkin/pasif, parola sıfırlama (YONETICI) |
| GET | `/api/ui/config` | 3D görünümün ayarları: Cesium ion token'ı (yoksa `null`), arazi kaynağı, gösterim uzaklıkları, çarpışma eşikleri |
| GET | `/api/operations` | Operasyonlar; `?status=ACTIVE` gibi tek duruma göre süzülebilir |
| POST | `/api/operations` | Operasyon oluştur (ad, amaç); Planlandı durumunda başlar |
| GET | `/api/operations/{id}` | Tek operasyon, İHA'ları ve görevleriyle |
| PUT | `/api/operations/{id}` | Ad ve amacı düzenle (yalnızca Planlandı) |
| DELETE | `/api/operations/{id}` | Operasyonu sil (yalnızca Planlandı) |
| GET | `/api/operations/{id}/events` | Olay günlüğü, yeniden eskiye; `?limit=` (1–1000, varsayılan 200) |
| GET | `/api/operations/{id}/replay` | Uçuş tekrarı özeti: pencere, İHA'ların operasyonda oldukları aralıklar, duraklatmalar, alarm/durum işaretleri, rotalar, home'lar ve o aralıktaki yasak bölgeler. Başlatılmamış operasyonda 409 |
| GET | `/api/operations/{id}/replay/track` | Sütunlu, örneklenmiş izler; `?from=&to=` (ISO 8601, `[from, to)`), `?hz=` (0.2, 1, 2 ya da 10; varsayılan 2). Yanıt başına en fazla 100 000 örnek, fazlası 400 |
| POST | `/api/operations/{id}/start` | Başlat: Planlandı → Aktif |
| POST | `/api/operations/{id}/pause` | Duraklat: Aktif → Duraklatıldı |
| POST | `/api/operations/{id}/resume` | Devam: Duraklatıldı → Aktif |
| POST | `/api/operations/{id}/complete` | Tamamla; gövdede `returnHome` ile havadaki İHA'lar eve döner |
| POST | `/api/operations/{id}/abort` | İptal; havadaki İHA'lar eve döner |
| POST | `/api/operations/{id}/drones` | İHA ekle (`droneId`, isteğe bağlı `missionId`) |
| DELETE | `/api/operations/{id}/drones/{droneId}` | İHA'yı operasyondan çıkar; İHA'ya komut gönderilmez |

Durum değiştiren uç noktalar her İHA için sonucu da döner (gönderildi, atlandı, ertelendi, reddedildi ve sebebi).

## Mevcut durum

- [x] Kenar adaptörü, kayıpsız telemetri iletimi ve PostGIS'e kayıt
- [x] Canlı harita ve WebSocket
- [x] Kural motoru ve alarm yönetimi
- [x] Komut kanalı ve uçuş aşamasına dayalı komut kuralları
- [x] Yasak bölgeler: tahmin, otopilot koruması, A* rota planlama
- [x] Görev planlama, doğrulama, otomatik düzeltme ve tek tuşla başlatma
- [x] Arazi takipli irtifa ve rotadan sapma takibi
- [x] Komuta-kontrol arayüzü (koyu tema, uçuş göstergeleri, askerî semboloji)
- [x] Operasyon katmanı: İHA ve görev atama, durum akışı, toplu komut dağıtımı, canlı olay günlüğü
- [ ] Saatli operasyonlar, onay akışı ve operasyon raporu
- [ ] İHA'lar arası çarpışma uyarısı
- [ ] GPS sahteciliği tespiti
- [x] Uçuş tekrarı (2D): zaman çubuğu, hız, alarm işaretleri
- [ ] 3D görünüm ve uçuş analizi
- [ ] Kullanıcı girişi ve yetkilendirme
- [ ] 10+ İHA ile ölçeklenebilirlik ve ağ bozulması deneyleri

## Akademik bilgi

- **Öğrenci:** Emirhan Uzen
- **Danışman:** Prof. Dr. Engin Avcı
- **Bölüm:** Fırat Üniversitesi, Teknoloji Fakültesi, Yazılım Mühendisliği
