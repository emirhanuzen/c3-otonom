# OTONOM-C3

**Sabit kanatlı İHA filoları için gerçek zamanlı Komuta, Kontrol ve Haberleşme (C3) sistemi**

Fırat Üniversitesi Teknoloji Fakültesi, Yazılım Mühendisliği bitirme projesi · 2026–2027

OTONOM-C3, bir İHA filosunu canlı olarak izleyen, telemetriyi kaybetmeden kaydeden, sorunları kendisi tespit edip operatörü uyaran, yasak bölgeleri üç katmanda koruyan ve İHA'lara komut gönderip görev uçuran bir komuta-kontrol sistemidir.

Fiziksel İHA kullanılmaz. İHA'ları, gerçek İHA'larda da çalışan ArduPilot otopilot yazılımının simülasyon hali (ArduPlane SITL) uçurur. Yer sistemiyle haberleşme, gerçek İHA'larla aynı protokol olan MAVLink üzerinden yapılır. Operasyon bölgesi Elazığ'dır.
## Ekran görüntüleri

**Operatör arayüzü:** canlı filo, uçuş izleri ve yasak bölgeler

![Operatör arayüzü](docs/images/arayuz-genel.png)

**Seçili İHA kartı:** yapay ufuk, pusula, yerden ve kalkışa göre irtifa, görev ilerlemesi

![İHA kartı](docs/images/iha-karti.png)

**Rota planlama:** yasak bölgeyi dolaşan A* rotası

![Rota planlama](docs/images/rota-planlama.png)

**Görev planlama:** doğrulanmış çok noktalı görev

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
- **Core:** Telemetriyi tekrarsız olarak PostGIS'e kaydeder, İHA'ların canlı durumunu ve uçuş aşamasını tutar, kural motorunu çalıştırır, yasak bölge ve rota hesaplarını yapar, komutları doğrulayıp gönderir.
- **Web arayüzü:** Canlı harita, seçili İHA kartı (yapay ufuk, pusula, yerden ve kalkışa göre irtifa), alarm paneli, görev ve bölge yönetimi.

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
- Kritik bataryada havadaki İHA otomatik olarak eve döndürülür.

### Komuta ve kontrol
- Web arayüzünden havalan, bekle, noktaya git, göreve devam, eve dön, iniş, motoru kapat.
- Uçuş aşamasına göre (yerde, kalkıyor, havada, iniyor) tek bir kural tablosuyla komut izni; kullanılamayan her komutun sebebi gösterilir.
- Komutlar en fazla bir kez uygulanır; 10 saniyeden eski komut uygulanmaz.
- Otopilotun ret sebepleri (PreArm mesajları) Türkçe olarak gösterilir.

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
- SRTM arazi verisiyle yerden yükseklik; görevler "yerden" irtifayla uçulur.
- Arazi verisi yoksa sistem otomatik olarak kalkışa göre irtifaya geçer ve bunu bildirir.

### Simülasyon ve test
- `sim` profilinde test sayfası ve arıza enjeksiyonu: batarya boşaltma, GPS kesme, bağlantı koparma, alçak irtifa.
- 800'ü aşkın otomatik test (core ~590, adaptör ~230); veritabanı testleri gerçek PostGIS'e karşı çalışır.

## Teknolojiler

| Katman | Teknoloji |
| --- | --- |
| İHA simülasyonu | ArduPilot ArduPlane SITL, MAVLink 2 |
| Kenar adaptörü | Python, pymavlink |
| Mesaj kuyruğu | RabbitMQ |
| Core | Java 21, Spring Boot 4, Spring Data JPA, Flyway, WebSocket (STOMP), Swagger |
| Veritabanı | PostgreSQL, PostGIS, Hibernate Spatial, JTS |
| Arayüz | HTML/CSS/JavaScript, Leaflet, milsymbol (MIL-STD-2525) |
| Harita verisi | OpenStreetMap, SRTM arazi verisi |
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

1. **Ortam değişkenleri:** `.env.example` dosyasını `.env` olarak kopyalayıp değerleri doldurun.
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
6. **Arayüz:** `http://localhost:8080`, API belgesi `http://localhost:8080/swagger-ui.html`, RabbitMQ paneli `http://localhost:15672`.

Testler: `core/` içinde `./mvnw test` (PostGIS ve RabbitMQ açık olmalı), `edge-adapter/` içinde `python -m pytest`.

## Mevcut durum

- [x] Kenar adaptörü, kayıpsız telemetri iletimi ve PostGIS'e kayıt
- [x] Canlı harita ve WebSocket
- [x] Kural motoru ve alarm yönetimi
- [x] Komut kanalı ve uçuş aşamasına dayalı komut kuralları
- [x] Yasak bölgeler: tahmin, otopilot koruması, A* rota planlama
- [x] Görev planlama, doğrulama, otomatik düzeltme ve tek tuşla başlatma
- [x] Arazi takipli irtifa ve rotadan sapma takibi
- [x] Komuta-kontrol arayüzü (koyu tema, uçuş göstergeleri, askerî semboloji)
- [ ] Operasyon planlama katmanı (saatli operasyonlar, onay akışı, operasyon raporu)
- [ ] İHA'lar arası çarpışma uyarısı
- [ ] GPS sahteciliği tespiti
- [ ] Uçuş tekrar oynatma ve analiz
- [ ] Kullanıcı girişi ve yetkilendirme
- [ ] 10+ İHA ile ölçeklenebilirlik ve ağ bozulması deneyleri

## Akademik bilgi

- **Öğrenci:** Emirhan Uzen
- **Danışman:** Prof. Dr. Engin Avcı
- **Bölüm:** Fırat Üniversitesi, Teknoloji Fakültesi, Yazılım Mühendisliği
