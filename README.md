# OTONOM-C3

**Sabit kanatlı İHA filoları için gerçek zamanlı Komuta, Kontrol ve Haberleşme (C3) sistemi**

Fırat Üniversitesi Teknoloji Fakültesi, Yazılım Mühendisliği bitirme projesi · 2026–2027

OTONOM-C3, bir İHA filosunu 2D ve 3D haritada canlı izler, telemetriyi kaybetmeden kaydeder ve sorunları kendisi tespit edip operatörü uyarır. Yasak bölgeleri üç katmanda korur, İHA'lara komut gönderir ve onaylı operasyonlarla görev uçurur. Biten operasyon tekrar izlenebilir ve raporlanır.

Fiziksel İHA kullanılmaz. İHA'ları, gerçek İHA'larda da çalışan ArduPilot otopilot yazılımının simülasyon hali (ArduPlane SITL) uçurur. Yer sistemiyle haberleşme, gerçek İHA'larla aynı protokol olan MAVLink üzerinden yapılır. Operasyon bölgesi Elazığ'dır.

![2D genel görünüm: filo listesi, havadaki üç İHA, izleri, planlı rotaları ve yasak bölgeler](docs/images/genel-2d.png)

*Canlı 2D harita: "Harput Gözetleme" operasyonunda üç İHA görevde; filo listesi, uçuş izleri, planlı rotalar ve yasak bölgeler. Bu belgedeki görüntüler aynı SITL uçuşundandır (27.12.2026).*

## İçindekiler

[Özellikler](#özellikler) · [Mimari](#mimari) · [Teknolojiler](#teknolojiler) · [Kurulum](#kurulum) · [Roller](#roller) · [Testler](#testler) · [REST uç noktaları](#rest-uç-noktaları) · [Yol haritası](#yol-haritası)

## Özellikler

| Özellik | Kısaca |
| --- | --- |
| Kritik batarya ve bingo | Eve dönüş için gereken batarya sürekli hesaplanır; yetmeyecekse uyarı, sınırda otomatik RTL, kritikte evde iniş |
| Tahmini düşme noktası | Eve ulaşamayacak İHA'nın düşebileceği alan haritada gösterilir |
| Çarpışma uyarısı | Her İHA çifti için 30 sn'lik tahmin, komut öncesi çakışma kontrolü |
| GPS sahteciliği tespiti | GPS'in diğer sensörlerle çelişmesi beş belirtiyle izlenir |
| 3D görünüm | Gerçek arazi, uçak modeli, bölge hacimleri, üç kamera modu |
| Uçuş tekrarı | Zaman çubuğu, alarm işaretleri, ×1/×4/×10 hız; 2D ve 3D |
| Onay akışı ve saatli operasyon | Başlatmadan önce ikinci kişinin onayı, zamanı gelince uçuş öncesi kontrol |
| Operasyon raporu | Yol, irtifa, batarya, alarm ve komut özeti; yazdırılabilir |
| Rol tabanlı yetkilendirme (RBAC) | Dört rol, oturumla giriş, kimin ne yaptığının kaydı |

### Telemetri ve veri güvenilirliği
- İHA başına saniyede 10 telemetri mesajı; konum, irtifa, hız, batarya, GPS, mod, arazi ve navigasyon bilgisi.
- Kenar tamponu + onaylı yayın: 60 saniyelik kesintide bile veri kaybı yok.
- İHA, oturum ve sıra numarasıyla tekrarsız kayıt.
- 2 saniyeden eski veri kaydedilir ama canlı ekrana ve kararlara girmez.
- Bağlantı durumu: 3 sn altı çevrimiçi, 3–10 sn gecikmeli, 10 sn üstü kayıp.

### Kural motoru ve alarmlar
- Bağlantı kaybı, düşük batarya, GPS bozulması, alçak irtifa, araziye yakınlık, yasak bölge ihlali ve yaklaşma (30 sn tahmin), otopilot bölge koruması, rotadan sapma, bingo, eve ulaşamama, çarpışma riski, GPS sahteciliği.
- ISA-18.2'ye uygun alarm yönetimi: onay ile kapanma ayrı; bağlantı yokken alarmlar dondurulur.

### Kritik batarya, bingo ve düşme noktası
- **Bingo (dönüş enerjisi):** eve dönüp inmek için gereken batarya, ölçülen tüketimle sürekli hesaplanır ve havadaki İHA'nın kartında "Dönüş: %X" olarak görünür. Kalan, gerekene yaklaşınca uyarı, düşünce kritik alarm ve uçuş başına bir kez otomatik eve dönüş (RTL). Görev doğrulaması, görev + dönüş batarya menzilini aşıyorsa uyarır.
- **Kritik batarya:** her rota ve görevin sonunda bir iniş dizisi vardır; otopilotun batarya koruması oraya atlar ve bağlantı kopsa da çalışır. Core yedek olarak, ev yakınındaki ve henüz inmeyen İHA'ya bir kez iniş komutu gönderir.
- **Eve ulaşamaz:** kalan batarya açıkça yetmiyorsa ayrı bir kritik alarm verilir. Tahmini düşme noktası, belirsizlik çemberiyle haritada gösterilir; yasak bölgeye düşüyorsa alarmda yazar. Burada otomatik eylem yoktur, karar operatöründür.

### Çarpışma uyarısı
- Havadaki her İHA çiftinin önündeki 30 sn, dönüşler dahil tahmin edilir. Çift başına tek alarm açılır: 150 m / 20 m içine girilecekse uyarı, 15 sn içinde 50 m / 15 m içine girilecekse kritik.
- Noktaya git, rota, görev ve operasyon başlatmadan önce hedefler karşılaştırılır; çakışma onay kutusunda uyarı olarak görünür, komutu engellemez.
- Toplu eve dönüşte İHA'lar kademeli irtifalarda döner (100 m, 130 m, 160 m, …).
- Sistem yalnız uyarır, kaçınma manevrası göndermez. Ayrıntı: [docs/design/carpisma-uyarisi.md](docs/design/carpisma-uyarisi.md).

### GPS sahteciliği tespiti
- Beş belirti izlenir: konum sıçraması, yer/hava hızı uyumsuzluğu, GPS/barometre irtifa farkı, EKF'nin GPS'i reddetmesi, ani uydu ya da HDOP değişimi.
- Tek belirti en fazla uyarı verir ("şüphesi"); kritik alarm ("olası") için en az iki belirti aynı anda gerekir. Otomatik eylem yoktur. Ayrıntı: [docs/design/gps-sahteciligi.md](docs/design/gps-sahteciligi.md).

### 2D ve 3D görünüm
- **2D (Leaflet):** askerî semboloji (MIL-STD-2525) ya da basit ikon, uçuş izleri, 30 sn'lik hız vektörü, koyu ve açık tema.
- **3D (CesiumJS):** Cesium ion arazisi ve uydu görüntüsü, uçak modeli, yasak bölgelerin irtifalı hacimleri, rotalar, çarpışma koruma silindirleri. Kamera: SERBEST, TAKİP, TEPEDEN. Token yoksa düz arazi ve OpenStreetMap ile çalışır.
- Aynı görünümler uçuş tekrarında da kullanılır. Ayrıntı: [docs/design/3d-gorunum.md](docs/design/3d-gorunum.md).

![3D takip kamerası: IHA-1'in arkasından, önde Elazığ Havaalanı bölgesinin hacmi ve dağlar](docs/images/3d-takip.jpg)

*TAKİP kamerası: IHA-1'in arkasından canlı görünüm; önde Elazığ Havaalanı bölgesinin hacmi.*

![3D geniş açı: üç İHA, rotalar ve yasak bölge hacimleri](docs/images/3d-genis.jpg)

*SERBEST kamera, geniş açı: üç İHA, rotaları ve bölge hacimleri.*

![3D tepeden görünüm: üç İHA ve yasak bölgeler](docs/images/3d-tepeden.jpg)

*TEPEDEN kamera: aynı operasyon, yukarıdan.*

![Açık temada 2D genel görünüm](docs/images/acik-tema.png)

*Aynı görünüm açık temada.*

### Komuta ve kontrol
- Web arayüzünden havalan, bekle, noktaya git, göreve devam, eve dön, iniş, motoru kapat.
- Uçuş aşamasına göre (yerde, kalkıyor, havada, iniyor) tek bir kural tablosuyla komut izni; kullanılamayan her komutun sebebi gösterilir.
- Komutlar en fazla bir kez uygulanır; 10 saniyeden eski komut uygulanmaz.
- Otopilotun ret sebepleri (PreArm mesajları) Türkçe olarak gösterilir.

![Havadaki İHA'nın kartı: yapay ufuk, irtifa, batarya, dönüş bataryası, görev ve komut düğmeleri](docs/images/iha-karti.png)

*Seçili İHA kartı, IHA-1 görevdeyken: yapay ufuk, pusula, irtifa, hız, batarya ve eve dönüş için gereken pay ("Dönüş: %21"), görev ilerlemesi, otopilota yüklü bölgeler.*

### Operasyon katmanı
Operasyon, birden fazla İHA'yı tek bir amaç altında toplar: ad ve amaç verilir, İHA'lar eklenir ve her birine uçacağı görev atanır (görevsiz İHA yedek olarak katılır). Operatör filoyu tek tek değil, operasyon üzerinden yönetir.

```
Planlandı ──onaya gönder──► Onay bekliyor ──onayla──► Onaylandı ──başlat──► Aktif ⇄ Duraklatıldı ──► Tamamlandı / İptal
    ▲                             │                        │
    └────── reddet (sebep) ───────┴──── onayı geri al ─────┘
```

- **Onay akışı:** yalnız onaylı operasyon başlatılır. Gönderen, yönetici de olsa kendi operasyonunu onaylayamaz. Onaydan sonra görev değişirse onay düşer.
- **Saatli operasyon:** planlanan zaman gelince sistem uçuş öncesi kontrol yapar (batarya, GPS, bağlantı) ve operatöre geri sayımlı BAŞLAT onayı sorar. Yalnız "otomatik başlat" seçiliyse kendisi başlatır. 15 dakika içinde başlamayan operasyon "zamanı geçti" olarak işaretlenir.
- **Başlat:** görevi olan her İHA'nın görevi başlatılır (gerekirse kalkış, görev yükleme ve otomatik uçuş).
- **Duraklat:** süren görev başlatmaları iptal edilir, havadaki İHA'lar bekleme (LOITER) moduna geçer.
- **Devam:** havadaki İHA'lar görevlerine kaldıkları yerden döner; görevi henüz başlamamış İHA'nın görevi başlatılır.
- **Tamamla:** istenirse havadaki İHA'lar eve döner, istenmezse komut gönderilmez. **İptal:** havadaki İHA'lar eve döner (RTL).
- Bir İHA aynı anda en fazla bir aktif ya da duraklatılmış operasyonda olabilir. Ad ve amaç yalnızca planlama aşamasında değişir; İHA listesi planlamada, aktifken ve duraklatılmışken değişir, onaydaki ve onaylanmış operasyonda sabittir. Aktif operasyona eklenen İHA'nın görevi hemen başlatılır.
- **Güvenlik:** Operasyonun gönderdiği her komut tek tek İHA komutlarıyla aynı yoldan geçer; uçuş aşamasına dayalı kural tablosu (`CommandRules`) burada da geçerlidir. Bir İHA'nın reddi diğerlerini durdurmaz. Yerdeki, inen ya da eve dönen İHA'ya dokunulmaz: örneğin kritik batarya yüzünden otomatik olarak eve dönen bir İHA'ya duraklatmada bekleme ya da devamda göreve dönüş komutu gönderilmez.
- **Olay günlüğü:** Durum değişiklikleri, eklenen ve çıkarılan İHA'lar, gönderilen komutlar ve sonuçları, operasyondaki İHA'ların alarmları saat ve İHA etiketiyle kaydedilir ve WebSocket üzerinden canlı gösterilir. Atlanan ya da ertelenen komutlar uyarı, reddedilen ya da başarısız olanlar hata olarak işaretlenir.
- Ayrıntı: [docs/design/operasyon-katmani.md](docs/design/operasyon-katmani.md), [docs/design/saatli-operasyon.md](docs/design/saatli-operasyon.md).

![Operasyonlar çekmecesi: aktif, onay bekleyen, iptal edilmiş ve tamamlanmış operasyonlar](docs/images/operasyonlar.png)

*Operasyonlar çekmecesi: "Harput Gözetleme" aktif, "Gece Devriyesi" onay bekliyor; altta biten operasyonlar.*

### Uçuş tekrarı
- Başlatılmış her operasyon kayıttan izlenir; süren operasyon da geriye sarılabilir.
- Zaman çubuğunda alarmlar, duraklatmalar ve isteğe bağlı komut işaretleri vardır; bir işarete tıklayınca 5 sn öncesine gidilir.
- Tekrar sırasında komut verilemez; üst şeritte TEKRAR etiketi durur.

![Uçuş tekrarı: üç İHA'nın kayıttan konumları, zaman çubuğunda alarm işaretleri](docs/images/ucus-tekrari.png)

*"Harput Gözetleme" operasyonunun 2D tekrarı: IHA-1'in "yasak bölgeye yaklaşıyor" uyarısının hemen sonrası; zaman çubuğunda alarm işaretleri.*

### Operasyon raporu
Biten operasyonun raporu onay kaydını, İHA başına uçulan yolu, en yüksek irtifayı ve harcanan bataryayı, alarmları, komutları ve durum zaman çizelgesini verir. Tarayıcıdan yazdırılır ya da PDF olarak kaydedilir.

![Operasyon raporu: onay kaydı, İHA başına özet ve alarmlar](docs/images/operasyon-raporu.png)

*Aynı operasyonun raporu: gönderen ve onaylayan ayrı kişiler, üç İHA'nın özeti ve alarmlar.*

### Giriş ve yetkilendirme
Sistem oturumla çalışır; her istek ve WebSocket bağlantısı giriş ister. Beş hatalı denemede hesap 5 dakika kilitlenir. Komutlarda ve operasyon olaylarında işlemi yapan kaydedilir. Roller için [Roller](#roller) bölümüne bakın.

![Giriş sayfası](docs/images/giris.png)

*Giriş sayfası.*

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

### Simülasyon
- `sim` profilinde test sayfası ve arıza enjeksiyonu: batarya boşaltma, GPS kesme, GPS sahteciliği, bağlantı koparma, alçak irtifa.

## Mimari

```mermaid
flowchart LR
    SITL["ArduPlane SITL<br/>İHA filosu"]
    subgraph EDGE["Kenar adaptörü (Python)"]
        READ["MAVLink okuma<br/>ve eşleme"]
        OUTBOX["Yerel tampon<br/>onaylı yayın"]
        EXEC["Komut uygulama"]
    end
    subgraph MQ["RabbitMQ"]
        XT{{"otonom.telemetry"}}
        XC{{"otonom.command"}}
        QT[["core.telemetry<br/>kayıpsız kayıt"]]
        QL[["core.live<br/>ömür 5 sn"]]
        QE[["edge.commands<br/>ömür 10 sn"]]
        QR[["core.command.results"]]
        DLQ[["core.telemetry.dlq"]]
    end
    subgraph CORE["Core (Spring Boot)"]
        TEL["telemetry"]
        DRONE["drone<br/>canlı durum, uçuş aşaması"]
        RULES["alarm, conflict, bingo,<br/>landing, spoofing"]
        CMD["command<br/>uçuş aşaması kuralları"]
        PLAN["geofence, fence,<br/>route, mission"]
        OPS["operation, replay, report"]
        SEC["security, user<br/>oturum, CSRF, roller"]
        API["REST API<br/>WebSocket /ws"]
    end
    DB[("PostgreSQL + PostGIS<br/>Flyway")]
    subgraph UI["Web arayüzü"]
        MAP["2D harita<br/>Leaflet"]
        GLOBE["3D görünüm<br/>CesiumJS"]
        PANEL["Çekmeceler, tekrar,<br/>rapor"]
    end
    ION["Cesium ion<br/>arazi ve uydu görüntüsü"]

    SITL -- MAVLink --> READ --> OUTBOX --> XT
    XT --> QT --> TEL --> DB
    XT --> QL --> DRONE
    QT -. işlenemeyen mesaj .-> DLQ
    DRONE --> RULES
    RULES -- otomatik RTL / LAND --> CMD
    PLAN --> CMD
    OPS --> CMD
    CMD -- "command.#" --> XC --> QE --> EXEC -- MAVLink --> SITL
    EXEC -- "result.#" --> XC --> QR --> CMD
    CORE <--> DB
    API <-- "REST + STOMP" --> UI
    SEC --- API
    ION --> GLOBE
```

Core'un kutuları `com.otonomc3.core` altındaki paketlerdir; ortak `api` ve `config` paketleri çizilmedi.

- **Kenar adaptörü:** İHA'lardan MAVLink okur, sürümlü JSON'a çevirir, yerel tamponda tutar ve onaylı yayınla RabbitMQ'ya gönderir. Merkezden gelen komutları MAVLink'e çevirip uygular.
- **RabbitMQ:** Telemetri ve komut kanalları ayrıdır. Aynı telemetri iki kuyruğa düşer: `core.telemetry` kayıt yolu (kayıpsız; işlenemeyen mesaj `core.telemetry.dlq`'ya gider), `core.live` canlı yol (5 sn'den eski mesaj silinir, kuyruk 1000 mesajla sınırlıdır). Komutların 10 saniyelik ömrü vardır.
- **Core:** Telemetriyi tekrarsız olarak PostGIS'e kaydeder, İHA'ların canlı durumunu ve uçuş aşamasını tutar, kural motorunu çalıştırır, yasak bölge ve rota hesaplarını yapar, komutları doğrulayıp gönderir, operasyonları yönetir.
- **WebSocket:** STOMP, uç nokta `/ws`. Konular: `/topic/drones` (200 ms'de bir), `/topic/alarms`, `/topic/conflicts`, `/topic/commands`, `/topic/geofences`, `/topic/fence`, `/topic/missions`, `/topic/operations`. İstemci yalnız dinler; mesaj gönderemez.
- **Web arayüzü:** 2D/3D harita, İHA kartı, alarm paneli, operasyon, görev, bölge ve kullanıcı yönetimi, uçuş tekrarı, rapor. Derleme adımı yoktur; core'un statik dosyalarıdır, kütüphaneler sabit sürümle CDN'den gelir.

Arayüz, komuta-kontrol yer istasyonlarının sakin ve veri yoğun ekran dilini izler: nötr grafit gri zemin, mavi vurgu, renk yalnızca anormal durumda.

| Belge | İçerik |
| --- | --- |
| [docs/README.md](docs/README.md) | Bütün belgelerin dizini ve özetleri |
| [docs/adr/](docs/adr/) | Mimari kararlar |
| [docs/contracts/](docs/contracts/) | Komut ve operasyon olayı sözleşmeleri |
| [docs/design/](docs/design/) | Özelliklerin tasarım belgeleri |
| [docs/DESIGN.md](docs/DESIGN.md) | Arayüz tasarım rehberi |

## Teknolojiler

| Katman | Teknoloji |
| --- | --- |
| İHA simülasyonu | ArduPilot ArduPlane SITL, MAVLink 2 |
| Kenar adaptörü | Python, pymavlink, pika |
| Mesaj kuyruğu | RabbitMQ 4 |
| Core | Java 21, Spring Boot 4, Spring Security, Spring Data JPA, MapStruct, Flyway, WebSocket (STOMP), Swagger |
| Veritabanı | PostgreSQL 17, PostGIS 3.5, Hibernate Spatial, JTS |
| Arayüz | HTML/CSS/JavaScript, Leaflet, CesiumJS 1.148.1 (3D görünüm), STOMP.js, milsymbol (MIL-STD-2525) |
| Harita verisi | OpenStreetMap; 3D arazi ve uydu görüntüsü Cesium ion; yerden yükseklik otopilottan (`TERRAIN_REPORT`) |
| Altyapı ve test | Docker Compose, WSL2 (Ubuntu), JUnit, GraalJS (arayüz mantığı), pytest |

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
│   ├── README.md         Belge dizini
│   ├── adr/              Mimari karar kayıtları
│   ├── contracts/        Komut ve operasyon olayı sözleşmeleri
│   ├── design/           Özellik tasarım belgeleri
│   ├── DESIGN.md         Arayüz tasarım rehberi
│   └── images/           Ekran görüntüleri
├── experiments/          İlk denemeler
└── docker-compose.yml    RabbitMQ ve PostGIS
```

## Kurulum

Gereksinimler: Windows 11 + WSL2 (Ubuntu), Docker Desktop, Java 21 (JDK), Git, internet bağlantısı (harita karoları ve arayüz kütüphaneleri CDN'den gelir). Maven kurmak gerekmez, `core/` kendi wrapper'ını taşır.

### İlk kurulum (bir kez)

Depoyu Windows tarafında klonlayın. Sonra WSL (Ubuntu) terminalinde:

```bash
# 1. ArduPilot ve SITL derlemesi. install-prereqs, ~/venv-ardupilot sanal ortamını kurar
#    (eski Ubuntu sürümlerinde kurmaz; o zaman ortamı bu adla elle açın).
git clone --recurse-submodules https://github.com/ArduPilot/ardupilot.git ~/ardupilot
cd ~/ardupilot
Tools/environment_install/install-prereqs-ubuntu.sh -y
source ~/venv-ardupilot/bin/activate
./waf configure --board sitl && ./waf plane

# 2. Kenar adaptörünün sanal ortamı (<depo>: deponun /mnt/c/... altındaki yolu)
sudo apt install python3-venv
python3 -m venv ~/venv-edge
source ~/venv-edge/bin/activate
pip install -r <depo>/edge-adapter/requirements.txt      # testler için: requirements-dev.txt
```

`baslatma-scriptleri/` içindeki dosyalar WSL dağıtımının adını `Ubuntu`, sanal ortamları `~/venv-ardupilot` ve `~/venv-edge` varsayar. `adaptoru-baslat.bat` ve `ucur-arti.bat` içindeki depo yolunu (`/mnt/c/Users/...`) kendi yolunuzla değiştirin.

### Çalıştırma

1. **Ortam değişkenleri:** `.env.example` dosyasını `.env` olarak kopyalayıp değerleri doldurun.

   | Değişken | Zorunlu | Açıklama |
   | --- | --- | --- |
   | `RABBITMQ_USER`, `RABBITMQ_PASSWORD` | Evet | Mesaj kuyruğu hesabı |
   | `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | Evet | Veritabanı |
   | `OTONOM_ADMIN_USERNAME` | İlk açılışta | İlk yönetici: 3-50 karakter; a-z, 0-9, nokta, alt çizgi, tire |
   | `OTONOM_ADMIN_PASSWORD` | İlk açılışta | En az 8 karakter; `\`, `$` ve Türkçe karakter kullanmayın, dosya biçimi bunları değiştirebilir |
   | `CESIUM_ION_TOKEN` | Hayır | 3D arazi ve uydu görüntüsü. Boşsa düz arazi ve OpenStreetMap kullanılır |

   Kenar adaptörünün değişkenleri isteğe bağlıdır; verilmezse varsayılan kullanılır (ayrıntı: [edge-adapter/README.md](edge-adapter/README.md)):

   | Değişken | Varsayılan | Açıklama |
   | --- | --- | --- |
   | `RABBITMQ_HOST`, `RABBITMQ_PORT` | `localhost`, `5672` | RabbitMQ adresi |
   | `FLEET_SIZE` | `10` | İHA sayısı; başlatma dosyaları bunu 3 yapar |
   | `SITL_BASE_PORT`, `SITL_PORT_STEP` | `5762`, `10` | İlk SITL'in TCP portu ve İHA'lar arası port farkı |
   | `PUBLISH_RATE_HZ`, `STALE_AFTER_S` | `10`, `3` | Yayın hızı; bu kadar saniye susan İHA yayınlanmaz |
   | `OUTBOX_MAX_MESSAGES`, `OUTBOX_FLUSH_BATCH`, `RABBITMQ_MAX_BACKOFF_S` | `6000`, `200`, `5` | Yerel tampon ve yeniden bağlanma |
   | `ADAPTER_ONBOARD_TERRAIN` | `true` | Otopilotun arazi verisi. `adaptoru-baslat.bat` bunu `false` yapar; o zaman irtifalar kalkışa göredir |
   | `ADAPTER_BATT_LOW_VOLT`, `ADAPTER_BATT_CRT_VOLT` | `10.5`, `10.0` | Otopilotun batarya koruma gerilimleri (3S LiPo) |
   | `ADAPTER_RTL_ALT_BASE_M`, `ADAPTER_RTL_ALT_STEP_M` | `100`, `30` | Kademeli eve dönüş irtifası |

   Core, veritabanında hiç kullanıcı yokken ilk hesabı YONETICI rolüyle oluşturur; değerler boşsa sebebini söyleyip durur. Varsayılan parola yoktur. İlk girişten sonra bu iki satır okunmaz, parolayı `.env`'den silebilirsiniz.

   Cesium token'ını sayfayı açan herkes görebilir: ion'da yalnız `assets:read` kapsamı verin ve "Allowed URLs" ile sınırlayın.
2. **Altyapı:**
   ```bash
   docker compose up -d
   ```
3. **İHA'lar:** `baslatma-scriptleri/ihalari-baslat.bat` üç İHA'yı Yalnız köyü civarında, 30 m arayla başlatır (ya da WSL'de `sim_vehicle.py` ile `--count`, `--auto-sysid` ve `--custom-location`).
4. **Kenar adaptörü:** `baslatma-scriptleri/adaptoru-baslat.bat` (ya da `edge-adapter/` içinde `python -m edge_adapter.main`). İHA sayısı (`FLEET_SIZE`) 3. adımdakiyle aynı olmalıdır.
5. **Core:** `core/` içinde (PowerShell'de `./mvnw` yerine `.\mvnw.cmd`)
   ```bash
   ./mvnw spring-boot:run -Dspring-boot.run.profiles=sim
   ```
   Tabloları Flyway açılışta kurar. `sim` profili test sayfasını, arıza komutlarını ve OpenStreetMap bölgelerinin içe aktarılmasını açar; gerçek sistemde bu profil kullanılmaz.
6. **Arayüz:** `http://localhost:8080` (giriş sayfası açılır), API belgesi `http://localhost:8080/swagger-ui.html` (YONETICI), RabbitMQ paneli `http://localhost:15672`.
7. **Hesaplar:** diğer kullanıcıları arayüzde **KULLANICI** çekmecesinden ekleyin. Gönderen onaylayamadığı için onay akışı en az iki hesap ister.

Core düz HTTP sunar; yerel makine dışında kullanılacaksa önüne HTTPS konmalıdır.

## Roller

Her rol öncekinin yetkilerini içerir. Kurallar tek yerdedir (`security/AccessRules`); tabloda olmayan her yazma isteği YONETICI ister.

| İş | IZLEYICI | OPERATOR | ONAYLAYICI | YONETICI |
| --- | :-: | :-: | :-: | :-: |
| Canlı harita, uçuş tekrarı, rapor | ✓ | ✓ | ✓ | ✓ |
| İHA komutu, görev ve operasyon yönetimi, alarm onayı | | ✓ | ✓ | ✓ |
| Test sayfası ve arızalar (yalnız `sim` profili) | | ✓ | ✓ | ✓ |
| Operasyon onayı, reddi, onayı geri alma | | | ✓ | ✓ |
| Yasak bölge ekleme, değiştirme, silme | | | | ✓ |
| Kullanıcı yönetimi, Swagger, actuator | | | | ✓ |

Ayrıntı: [docs/design/yetkilendirme.md](docs/design/yetkilendirme.md).

## Testler

| Bölüm | Komut | Test sayısı (27.12.2026 koşuları) |
| --- | --- | --- |
| Core | `core/` içinde `./mvnw test` (PostGIS açık olmalı) | 1553 |
| Tek sınıf | `./mvnw test -Dtest=SinifAdi` | |
| RabbitMQ testleri | `./mvnw test -Dtest.excludedGroups= -Dgroups=rabbit` | varsayılan koşuda çalışmaz; şu an bu etikette test yok |
| Kenar adaptörü | `edge-adapter/` içinde `python -m pytest` | 378 |

Veritabanı testleri gerçek PostGIS'e karşı çalışır. Arayüzün JavaScript mantığı da core testlerinin içinde sınanır.

Core testleri RabbitMQ kullanmaz: `core/src/test/resources/config/application.properties` kuyruk dinleyicilerini hiç oluşturmaz (`otonom.rabbit.enabled=false`; `autoStartup=false` yetmez, önbellekteki test bağlamı `start()` ile yeniden başlatılınca durdurulmuş dinleyiciler de başlar), komutları gerçek kuyruğa değil kaydeden sahte bir yayıncıya (`FakeCommandPublisher`) verir ve zamanlanmış işleri kapatır (`otonom.scheduling.enabled=false`). Böylece testler, çalışan core ve adaptör açıkken bile kuyruklardan mesaj almaz ve İHA'lara komut göndermez. Dinleyici mantığı dinleyici elle oluşturulup `onMessage` doğrudan çağrılarak, zamanlanmış bir iş metodu doğrudan çağrılarak test edilir. Gerçek broker gerektiren bir test `@Tag("rabbit")` ile işaretlenir, kendi `@TestPropertySource`'unda `otonom.rabbit.enabled=true` ve `spring.rabbitmq.port=5672` verir ve varsayılan koşuda çalışmaz; bunlar `./mvnw test -Dtest.excludedGroups= -Dgroups=rabbit` ile çalıştırılır.

## REST uç noktaları

Tüm uç noktalar açıklamalarıyla Swagger'da (`/swagger-ui.html`) listelenir. Hatalar `ProblemDetail` ile Türkçe açıklamayla döner; izin verilmeyen durum geçişleri 409 alır.

Giriş dışında bütün uç noktalar oturum ister (401) ve role bakar (403); bkz. [Roller](#roller). Yazan istekler `X-XSRF-TOKEN` başlığı ister.

**Sistem**

| Yöntem | Yol | En düşük rol | Açıklama |
| --- | --- | --- | --- |
| GET | `/api/ui/config` | IZLEYICI | 3D görünümün ayarları: Cesium ion token'ı (yoksa `null`), arazi kaynağı, gösterim uzaklıkları, çarpışma eşikleri |
| GET | `/api/sim/status` | IZLEYICI | `sim` profili açık mı |

**Giriş ve kullanıcılar**

| Yöntem | Yol | En düşük rol | Açıklama |
| --- | --- | --- | --- |
| POST | `/login` | herkes | Giriş (form: `username`, `password`) |
| POST | `/logout` | oturum | Çıkış |
| GET | `/api/auth/me` | IZLEYICI | Oturumdaki kullanıcının adı ve rolü |
| GET | `/api/users` | YONETICI | Kullanıcılar |
| POST | `/api/users` | YONETICI | Kullanıcı ekle |
| PUT | `/api/users/{id}/role` | YONETICI | Rolü değiştir |
| PUT | `/api/users/{id}/enabled` | YONETICI | Etkinleştir ya da pasifleştir |
| PUT | `/api/users/{id}/password` | YONETICI | Parolayı sıfırla |

**İHA'lar ve komutlar**

| Yöntem | Yol | En düşük rol | Açıklama |
| --- | --- | --- | --- |
| GET | `/api/drones` | IZLEYICI | Bütün İHA'ların canlı durumu |
| GET | `/api/drones/{droneId}` | IZLEYICI | Tek İHA'nın canlı durumu |
| GET | `/api/drones/{droneId}/telemetry` | IZLEYICI | Telemetri geçmişi; `?from=&to=&limit=` (en çok 1 saat, 1–5000 kayıt, varsayılan 1000) |
| GET | `/api/drones/{droneId}/fence` | IZLEYICI | Otopilota yüklü bölgeler ve eşitleme durumu |
| GET | `/api/drones/{droneId}/commands` | IZLEYICI | İHA'nın komutları, yeniden eskiye |
| POST | `/api/drones/{droneId}/commands` | OPERATOR | Komut gönder; 202 ile `PENDING` döner. `FAULT_*` yalnız `sim` profilinde |
| POST | `/api/drones/{droneId}/route/preview` | OPERATOR | Hedefe gidilseydi uçulacak rota; komut göndermez |
| GET | `/api/commands/{commandId}` | IZLEYICI | Tek komutun güncel durumu |

**Alarmlar ve çakışmalar**

| Yöntem | Yol | En düşük rol | Açıklama |
| --- | --- | --- | --- |
| GET | `/api/alarms` | IZLEYICI | Alarmlar; `?active=&droneId=&limit=` (varsayılan etkin olanlar, 100 kayıt) |
| POST | `/api/alarms/{id}/ack` | OPERATOR | Alarmı onayla |
| GET | `/api/conflicts` | IZLEYICI | Etkin çarpışma uyarıları |

**Yasak bölgeler**

| Yöntem | Yol | En düşük rol | Açıklama |
| --- | --- | --- | --- |
| GET | `/api/geofences` | IZLEYICI | Bölgeler (GeoJSON); `?at=` verilen andaki etkinliği gösterir |
| POST | `/api/geofences` | YONETICI | Geçici ya da göreve özel bölge ekle |
| PATCH | `/api/geofences/{id}` | YONETICI | Etkinlik, geçerlilik süresi ve taban/tavan irtifası (kalıcı bölge değiştirilemez) |
| DELETE | `/api/geofences/{id}` | YONETICI | Bölgeyi sil; kaydı eski uçuşların tekrarı için saklanır |
| POST | `/api/geofences/import` | YONETICI | OpenStreetMap GeoJSON'unu kalıcı bölge olarak içe aktar (yalnız `sim`) |

**Görevler**

| Yöntem | Yol | En düşük rol | Açıklama |
| --- | --- | --- | --- |
| GET | `/api/missions` | IZLEYICI | Kayıtlı görevler |
| POST | `/api/missions` | OPERATOR | Görev oluştur |
| GET | `/api/missions/{id}` | IZLEYICI | Tek görev |
| PUT | `/api/missions/{id}` | OPERATOR | Ad, noktalar ve döngüyü değiştir |
| DELETE | `/api/missions/{id}` | OPERATOR | Görevi ve atamalarını sil |
| GET | `/api/missions/assignments` | IZLEYICI | İHA'lara atanmış görevler ve ilerleme |
| GET | `/api/missions/launches` | IZLEYICI | Her İHA'nın son görev başlatması |
| GET | `/api/missions/settings` | IZLEYICI | Görev uçuş ayarları (irtifa dayanağı, dönüş yarıçapı) |
| POST | `/api/missions/import` | OPERATOR | QGC `.waypoints` dosyasını içe aktar |
| POST | `/api/missions/validate` | OPERATOR | Kaydedilmemiş görevi doğrula |
| POST | `/api/missions/autofix` | OPERATOR | Kaydedilmemiş görevi düzelt (önizleme) |
| POST | `/api/missions/{id}/validate` | OPERATOR | Kayıtlı görevi bölgelere ve menzile göre doğrula; `?droneId=` |
| POST | `/api/missions/{id}/autofix` | OPERATOR | Engellenen bacaklara ara nokta ekle; `?save=true` kaydeder |
| POST | `/api/missions/{id}/assign` | OPERATOR | Havadaki İHA'ya ata ve yükle |
| POST | `/api/missions/{id}/reload` | OPERATOR | Düzenlenen görevi kaldığı noktadan yeniden yükle |
| POST | `/api/missions/{id}/launch` | OPERATOR | Tek tuşla başlat: gerekirse kalkış, yükleme, AUTO |

**Operasyonlar**

| Yöntem | Yol | En düşük rol | Açıklama |
| --- | --- | --- | --- |
| GET | `/api/operations` | IZLEYICI | Operasyonlar; `?status=ACTIVE` gibi tek duruma göre süzülebilir |
| POST | `/api/operations` | OPERATOR | Operasyon oluştur (ad, amaç, isteğe bağlı planlanan zaman); Planlandı durumunda başlar |
| GET | `/api/operations/{id}` | IZLEYICI | Tek operasyon, İHA'ları ve görevleriyle |
| PUT | `/api/operations/{id}` | OPERATOR | Düzenle (yalnız Planlandı) |
| DELETE | `/api/operations/{id}` | OPERATOR | Sil (yalnız Planlandı) |
| GET | `/api/operations/{id}/events` | IZLEYICI | Olay günlüğü, yeniden eskiye; `?limit=` (1–1000, varsayılan 200) |
| GET | `/api/operations/{id}/conflicts` | IZLEYICI | Başlatmadan önceki çakışma uyarıları |
| GET | `/api/operations/{id}/replay` | IZLEYICI | Tekrar özeti: pencere, İHA'ların katılım aralıkları, duraklatmalar, işaretler, rotalar, home'lar, bölgeler. Başlatılmamışsa 409 |
| GET | `/api/operations/{id}/replay/track` | IZLEYICI | Örneklenmiş izler (sütunlu); `?from=&to=` (ISO 8601, `[from, to)`), `?hz=` (0.2, 1, 2, 10; varsayılan 2). En çok 100 000 örnek, fazlası 400 |
| GET | `/api/operations/{id}/report` | IZLEYICI | Rapor (yalnız Tamamlandı / İptal; değilse 409) |
| POST | `/api/operations/{id}/submit` | OPERATOR | Onaya gönder: Planlandı → Onay bekliyor |
| POST | `/api/operations/{id}/approve` | ONAYLAYICI | Onayla; gönderen kendisi onaylayamaz |
| POST | `/api/operations/{id}/reject` | ONAYLAYICI | Reddet ya da onayı geri al; gövdede `reason` |
| POST | `/api/operations/{id}/start` | OPERATOR | Başlat: Onaylandı → Aktif; isteğe bağlı `altOffsetsM` (yalnız bu uçuş için İHA başına ek irtifa, en çok 100 m) |
| POST | `/api/operations/{id}/pause` | OPERATOR | Duraklat: Aktif → Duraklatıldı |
| POST | `/api/operations/{id}/resume` | OPERATOR | Devam: Duraklatıldı → Aktif |
| POST | `/api/operations/{id}/complete` | OPERATOR | Tamamla; gövdede `returnHome` ile havadaki İHA'lar eve döner |
| POST | `/api/operations/{id}/abort` | OPERATOR | İptal; havadaki İHA'lar eve döner |
| POST | `/api/operations/{id}/drones` | OPERATOR | İHA ekle (`droneId`, isteğe bağlı `missionId`) |
| DELETE | `/api/operations/{id}/drones/{droneId}` | OPERATOR | İHA'yı çıkar; İHA'ya komut gönderilmez |

Operasyonun `start`, `pause`, `resume`, `complete` ve `abort` uçları her İHA için sonucu da döner (gönderildi, atlandı, ertelendi, reddedildi ve sebebi).

## Yol haritası

- [x] Kenar adaptörü, kayıpsız telemetri iletimi ve PostGIS'e kayıt
- [x] Canlı harita ve WebSocket
- [x] Kural motoru ve alarm yönetimi
- [x] Komut kanalı ve uçuş aşamasına dayalı komut kuralları
- [x] Yasak bölgeler: tahmin, otopilot koruması, A* rota planlama
- [x] Görev planlama, doğrulama, otomatik düzeltme ve tek tuşla başlatma
- [x] Arazi takipli irtifa ve rotadan sapma takibi
- [x] Komuta-kontrol arayüzü (koyu ve açık tema, uçuş göstergeleri, askerî semboloji)
- [x] Operasyon katmanı: İHA ve görev atama, toplu komut dağıtımı, canlı olay günlüğü
- [x] Kritik batarya inişi, bingo koruması ve tahmini düşme noktası
- [x] İHA'lar arası çarpışma uyarısı
- [x] GPS sahteciliği tespiti
- [x] Uçuş tekrarı: zaman çubuğu, hız, alarm işaretleri
- [x] 3D görünüm (canlı ve tekrar)
- [x] Onay akışı, saatli operasyon ve operasyon raporu
- [x] Kullanıcı girişi ve rol tabanlı yetkilendirme
- [x] Üç İHA'lı operasyonun SITL'de uçtan uca uçuşu: onay, kalkış, görev, toplu RTL, iniş, rapor (27.12.2026)
- [ ] GPS sahteciliği tespitinin SITL'de elle denenmesi
- [ ] Çarpışma senaryosu için SITL script'i
- [ ] 10+ İHA ile ölçeklenebilirlik ve ağ bozulması deneyleri

## Akademik bilgi

- **Öğrenci:** Emirhan Uzen
- **Danışman:** Prof. Dr. Engin Avcı
- **Bölüm:** Fırat Üniversitesi, Teknoloji Fakültesi, Yazılım Mühendisliği
