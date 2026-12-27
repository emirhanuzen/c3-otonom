# Edge Adapter

ArduPlane SITL filosundan MAVLink telemetrisini okur, her İHA için JSON anlık görüntüsüne çevirir ve RabbitMQ'daki `otonom.telemetry` topic exchange'ine yayınlar. Ters yönde `otonom.command` exchange'inden komut alır, İHA'ya MAVLink ile uygular ve sonucunu yayınlar.

## Gereksinimler

- WSL Ubuntu içinde Python 3.10 veya üstü
- Çalışan ArduPlane SITL filosu
- Çalışan RabbitMQ (proje kökündeki `docker-compose.yml`)
- Proje kökünde doldurulmuş bir `.env` dosyası (`.env.example` dosyasından kopyalanabilir)

## Kurulum

WSL Ubuntu terminalinde:

```sh
sudo apt install python3-venv          # venv modülü yoksa bir kez
cd /mnt/c/Users/Emirhan/Desktop/otonom-c3/edge-adapter
python3 -m venv ~/venv-edge
source ~/venv-edge/bin/activate
pip install -r requirements.txt
```

Sanal ortam, Windows dosya sistemindeki (`/mnt/c`) yavaşlık ve izin sorunlarından kaçınmak için WSL ev dizininde (`~/venv-edge`) tutulur.

## Çalıştırma

1. RabbitMQ'yu başlat (proje kökünde): `docker compose up -d rabbitmq`
2. SITL filosunu başka bir terminalde başlat: `sim_vehicle.py -v ArduPlane --count 10 --auto-sysid`
3. Adaptörü çalıştır:

```sh
cd /mnt/c/Users/Emirhan/Desktop/otonom-c3/edge-adapter
source ~/venv-edge/bin/activate
python -m edge_adapter.main
```

Durdurmak için Ctrl+C.

## Testler

Testler SITL ya da RabbitMQ gerektirmez. Geliştirme bağımlılıklarını bir kez kur, sonra `edge-adapter/` klasöründen çalıştır:

```sh
cd /mnt/c/Users/Emirhan/Desktop/otonom-c3/edge-adapter
source ~/venv-edge/bin/activate
pip install -r requirements-dev.txt
pytest                                   # bütün testler
pytest tests/test_schema.py              # tek dosya
pytest tests/test_mavlink_mapper.py -k heading   # adında "heading" geçen testler
```

## Katmanlar

```
mavlink_reader  ->  mavlink_mapper  ->  schema  ->  outbox          ->  publisher
(ham MAVLink)       (DroneTelemetry)    (JSON)      (yerel tampon)      (RabbitMQ)
```

- `telemetry.py`: protokolden bağımsız alan modeli (`DroneTelemetry`); dış kütüphane import etmez.
- `mavlink_mapper.py`: MAVLink'e özel bütün bilgi (birim dönüşümleri, 255/65535 "bilinmiyor" değerleri, uçuş modu ve armed çözümü).
- `schema.py`: `DroneTelemetry`'den JSON anlık görüntüsü üretir; MAVLink'i bilmez.

Komut yolu ters yöndedir:

```
command_channel  ->  command_schema  ->  command_executor  ->  mavlink_reader bağlantısı
(RabbitMQ)           (Command)           (MAVLink adımları)     (İHA)
```

- `command.py`: komut ve sonuç alan modeli, parametre doğrulama; dış kütüphane import etmez.
- `command_schema.py`: komut/sonuç JSON'u (sözleşme: `docs/contracts/command-v1.md`).
- `command_executor.py`: komutu MAVLink mesajlarına çevirir, `COMMAND_ACK` / `PARAM_VALUE` / `MISSION_REQUEST(_INT)` / `MISSION_ACK` cevaplarını bekleyen komutla eşleştirir, zaman aşımını izler; reddedilen kalkışın sebebi için `PreArm:` ile başlayan `STATUSTEXT` mesajlarını toplar. `FENCE_UPLOAD` yasak bölgeleri mission protokolüyle (`MAV_MISSION_TYPE_FENCE`) otopilota yükler; `ROUTE` bölgeleri dolaşan rotayı görev olarak yükler (önceki görevin yerine geçer) ve AUTO'ya alır.
- `command_channel.py`: ayrı bir RabbitMQ bağlantısıyla `edge.commands` kuyruğunu tüketir ve sonuçları yayınlar.

Thread yoktur: komutlar da ana döngüde işlenir ve İHA'nın okunduğu bağlantının üzerinden gönderilir.

Başlama sırası önemli değil. Adaptör, açık olmayan İHA'lara 5 saniyede bir, RabbitMQ'ya ise artan aralıklarla (en fazla `RABBITMQ_MAX_BACKOFF_S`, varsayılan 5 saniye) yeniden bağlanmayı dener.

## Konfigürasyon

Değerler ortam değişkenlerinden okunur. Proje kökündeki `.env` dosyası otomatik yüklenir; kabukta tanımlı değişkenler `.env` dosyasındakileri ezer.

| Değişken | Varsayılan | Açıklama |
|---|---|---|
| `RABBITMQ_HOST` | `localhost` | RabbitMQ sunucusu |
| `RABBITMQ_PORT` | `5672` | AMQP portu |
| `RABBITMQ_USER` | (zorunlu) | RabbitMQ kullanıcısı |
| `RABBITMQ_PASSWORD` | (zorunlu) | RabbitMQ şifresi |
| `FLEET_SIZE` | `10` | İHA sayısı |
| `SITL_BASE_PORT` | `5762` | İlk SITL örneğinin SERIAL1 TCP portu |
| `SITL_PORT_STEP` | `10` | Ardışık SITL örnekleri arasındaki port farkı |
| `PUBLISH_RATE_HZ` | `10` | İHA başına saniyedeki anlık görüntü sayısı |
| `STALE_AFTER_S` | `3` | Bu kadar saniye veri gelmeyen İHA için yayın yapılmaz |
| `OUTBOX_MAX_MESSAGES` | `6000` | Yerel tamponun kapasitesi; dolunca en eski mesaj atılır |
| `OUTBOX_FLUSH_BATCH` | `200` | Tek döngüde tampondan gönderilecek en fazla mesaj |
| `RABBITMQ_MAX_BACKOFF_S` | `5` | RabbitMQ'ya yeniden bağlanma beklemesinin üst sınırı (saniye) |
| `ADAPTER_ONBOARD_TERRAIN` | `true` | Otopilotun arazi verisi ve takibi (`TERRAIN_ENABLE`, `TERRAIN_FOLLOW`); MAVProxy'siz SITL'de `false` olmalı (aşağıya bakın) |
| `ADAPTER_BATT_LOW_VOLT` | `10.5` | Düşük batarya koruma gerilimi (V), eve dönüş; 0'dan büyük olmalı |
| `ADAPTER_BATT_CRT_VOLT` | `10.0` | Kritik batarya koruma gerilimi (V), iniş; düşük eşikten küçük olmalı |
| `ADAPTER_RTL_ALT_BASE_M` | `100` | IHA-1'in eve dönüş irtifası (m); 20'den büyük olmalı |
| `ADAPTER_RTL_ALT_STEP_M` | `30` | Her sonraki İHA için eklenen irtifa (m); negatif olamaz |

## Mesaj formatı

Routing key `telemetry.<droneId>`, `content_type` `application/json`, mesajlar persistent.

Adaptör kuyruk tanımlamaz. Mesajlar `mandatory` ile gönderilir; exchange'e bağlı bir kuyruk yoksa RabbitMQ mesajı geri döndürür, adaptör bunu "unroutable" olarak sayar ve loglar, tekrar denemez.

## Teslim garantisi

Anlık görüntüler önce bellekteki sınırlı bir tampona (outbox) yazılır ve RabbitMQ onayladıktan (publisher confirms) sonra tampondan çıkar. RabbitMQ kapalıyken mesajlar tamponda bekler, bağlantı gelince sırayla gönderilir; geç giden mesajlar kendi `seq` ve `timestamp` değerlerini korur. Tampon dolarsa en eski mesajlar atılır. Adaptör süreci çökerse tampondaki mesajlar kaybolur. Ayrıntılar: `docs/adr/0001-kenar-adaptoru-ve-rabbitmq.md`.

10 saniyelik özet log satırı, İHA başına yayınlanan mesajların yanında tamponda bekleyen, taşma yüzünden atılan ve unroutable olan mesaj sayılarını gösterir.

```json
{
  "schemaVersion": 2,
  "droneId": 1,
  "sessionId": "0b6f1c2e-5d4a-4e8b-9a37-2f1d6c8e4b90",
  "seq": 42,
  "timestamp": "2026-10-24T12:34:56.789Z",
  "position": {"lat": 38.6063, "lon": 39.2914, "altMsl": 1012.3, "altRel": 100.2, "heading": 87.5},
  "velocity": {"groundSpeed": 22.1, "airSpeed": 21.8, "climbRate": 0.3, "vn": 21.9, "ve": 2.6, "vd": -0.3},
  "battery": {"percent": 97, "voltage": 12.58},
  "gps": {"fixType": 3, "satellites": 10, "lat": 38.6063, "lon": 39.2914, "altMsl": 1013.1, "groundSpeed": 22.0,
          "hdop": 0.79},
  "status": {"mode": "AUTO", "armed": true, "fenceBreached": false, "fenceBreachCount": 0, "missionSeq": 3,
             "rtlAltitudeM": 130.0},
  "home": {"lat": 38.6061, "lon": 39.2912, "altMsl": 912.0},
  "attitude": {"roll": -12.3, "pitch": 3.1},
  "terrain": {"terrainHeight": 1012.3, "agl": 85.1, "terrainStatus": "OK"},
  "navigation": {"xtrackError": -12.3, "wpDist": 640.0},
  "ekf": {"flags": 831, "velocityVariance": 0.052, "posHorizVariance": 0.031, "posVertVariance": 0.018},
  "wind": {"speed": 3.2, "direction": 271.0},
  "simFaults": {"batteryDrain": true, "batteryDrainFactor": 4.0, "batteryCapacityLimited": false,
                "batteryCapacityAh": 0.0, "gpsLoss": false, "lowRtlAltitude": false, "rtlAltitudeM": 100.0,
                "gpsSpoofing": false}
}
```

- Birimler: metre, m/s, derece, volt.
- Henüz gelmemiş ya da otopilotun "bilinmiyor" olarak bildirdiği alanlar `null` olur.
- `fixType`, MAVLink `GPS_FIX_TYPE` değeridir (0 GPS yok, 1 fix yok, 2 2D, 3 3D, ...).
- `gps.lat`/`lon`/`altMsl`/`groundSpeed`/`hdop` alıcının ham ölçümüdür (`GPS_RAW_INT`; konum, irtifa ve hız yalnızca 3D fix varken), `position` ise EKF'in birleşik tahmini. `ekf` (`EKF_STATUS_REPORT`, 0,5 sn'de bir istenir) ve `wind` (`WIND`, saniyede bir) ile birlikte core'un GPS sahteciliği tespitine girer (`docs/design/gps-sahteciligi.md`).
- `fenceBreached` / `fenceBreachCount`, otopilotun kendi fence'inin (`FENCE_UPLOAD` ile yüklenen bölgeler) MAVLink `FENCE_STATUS` mesajından gelir; otopilot fence etkin değilken bu mesajı göndermez, o zaman ikisi de `null` olur. Adaptör mesajı ilk heartbeat'te `MAV_CMD_SET_MESSAGE_INTERVAL` ile saniyede bir ister.
- `velocity.vn`, `velocity.ve`, `velocity.vd` (m/s), MAVLink `GLOBAL_POSITION_INT.vx/vy/vz`'den (cm/s -> m/s) gelen yere göre hızdır: kuzey, doğu ve **aşağı** (alçalırken pozitif). Gövde yönünden (`heading`) farklı olarak rüzgârdaki yengeç açısını da içerir; core'un İHA'lar arası çarpışma tahmini bunu kullanır. Mesaj gelmediyse `null`. Şema sürümü değişmeden eklendi.
- `attitude` (`roll`, `pitch`, derece), MAVLink `ATTITUDE` mesajından gelir (radyan -> derece); şema sürümü değişmeden geriye uyumlu olarak eklendi. Bilinmiyorsa `null`.
- `terrain` MAVLink `TERRAIN_REPORT`'tan gelir: `terrainHeight` zeminin MSL yüksekliği, `agl` zeminden yükseklik, `terrainStatus` `OK` / `PENDING` (bloklar yükleniyor, yükseklikler `null`) / `UNAVAILABLE` (rapor yok). `navigation` `NAV_CONTROLLER_OUTPUT`'tan gelir: `xtrackError` çizgiden sapma (m, işaretli), `wpDist` yol noktasına uzaklık (m). İkisi de şema sürümü değişmeden eklendi.
- `status.rtlAltitudeM` İHA'nın eve dönüş irtifasıdır (m, home'a göre): adaptörün gördüğü son `RTL_ALTITUDE` (eski firmware'de `ALT_HOLD_RTL`, cm'den çevrilir) `PARAM_VALUE`'su. Gerçek uçakta da doludur. Henüz okunmadıysa ya da parametre negatifse (`-1`: İHA bulunduğu irtifada döner) `null`. Geriye uyumlu eklendi, `schemaVersion` 2 kalır.
- `simFaults` SITL'de açık arıza enjeksiyonlarıdır (FAULT_* komutları). Adaptör `SIM_BATT_CAP_AH`, `BATT_AMP_PERVLT`, GPS anahtarı ve eve dönüş irtifasını (`RTL_ALTITUDE`, yoksa `ALT_HOLD_RTL`) bağlantı her açıldığında (SITL yeniden başlasa da) ve her `FAULT_*` komutundan sonra okur; arızalar kapatılana kadar (her biri kendi `FAULT_*_OFF` komutuyla ya da hepsi `FAULT_RESET` ile) açık kalır. Cevap vermeyen parametrenin alanı `null`, hiçbiri okunamazsa (SITL değil) `simFaults` `null` olur. Şema sürümü değişmeden eklendi; ayrıntı: `docs/contracts/command-v1.md`.
- `terrainStatus`, `spacing` = 0 ve `pending` = 0 olan raporda da `UNAVAILABLE` olur. ArduPilot `TERRAIN_ENABLE` = 0 iken de `TERRAIN_REPORT` gönderir, ama yükseklikleri 0'dır; bu `OK` ve `agl` = 0 sayılmaz.
- Adaptör her İHA'yı ilk duyduğunda `TERRAIN_ENABLE` ve `TERRAIN_FOLLOW`'u ayarlar ve arazi verisi eksik ya da yükleniyorsa uyarı loglar (`terrain_watch.py`). `ADAPTER_ONBOARD_TERRAIN` = `true` (varsayılan) ise ikisi de 1, `false` ise 0 olur. Otopilotun arazi bloklarını (`TERRAIN_REQUEST` -> `TERRAIN_DATA`) bir yer istasyonu (MAVProxy) karşılar, adaptör karşılamaz. MAVProxy'siz SITL'de `true` bırakılırsa İHA `PreArm: Waiting for terrain data` ile hiç arm edilemez; bu yüzden SITL'de `false` kullanılır (`baslatma-scriptleri/adaptoru-baslat.bat` öyle başlatır). O zaman çekirdek eve göre irtifa kullanır.
- Ardından her İHA'da `RTL_AUTOLAND` = 3 ayarlanır ve eve dönüş irtifası kademelendirilir: `RTL_ALTITUDE` (m; ArduPlane 4.5 öncesinde `ALT_HOLD_RTL`, cm; adaptör önce `RTL_ALTITUDE`'u sorar, cevap yoksa `ALT_HOLD_RTL`'ye düşer ve cevap vereni İHA başına hatırlar) = `ADAPTER_RTL_ALT_BASE_M` + `ADAPTER_RTL_ALT_STEP_M` × (droneId − 1) (varsayılan 100 m + 30 m × sıra; IHA-1 100 m, IHA-2 130 m), `PARAM_VALUE` ile doğrulanır. Böylece toplu eve dönüşte İHA'lar aynı irtifada tur atmaz. EEPROM'da kalmış alçak irtifa arızası (0–20 m) korunur; `FAULT_LOW_ALTITUDE_OFF` ve `FAULT_RESET` İHA'nın kendi kademeli değerine döndürür. `DO_LAND_START`'lı görev (`LAND`'in bıraktığı iniş görevi ve çekirdeğin iniş dizili `ROUTE` / `MISSION_UPLOAD` görevleri), `RTL_AUTOLAND` = 0 iken sonraki kalkışı engeller (`PreArm: DO_LAND_START set and RTL_AUTOLAND disabled`); 3 bu kontrolü geçer ve RTL'yi değiştirmez (RTL evin üstünde tur atar). Sonra batarya failsafe'i kurulur: düşük seviye `BATT_FS_LOW_ACT` = 1 (RTL), kritik seviye `BATT_FS_CRT_ACT` = 2 (Land). Eşikler hem kalan kapasite (`BATT_LOW_MAH` / `BATT_CRT_MAH`, `BATT_CAPACITY`'nin %30 / %15'i) hem gerilimdir (`BATT_LOW_VOLT` / `BATT_CRT_VOLT`, `ADAPTER_BATT_LOW_VOLT` / `ADAPTER_BATT_CRT_VOLT`, varsayılan 3S için 10.5 / 10.0 V): yüzde yanlış olsa da gerilim çökünce failsafe devreye girer. Land, görevin sonundaki iniş dizisine atlar: önce home'un üstüne (RTL irtifası, `RTL_ALTITUDE` / `ALT_HOLD_RTL`), sonra yaklaşma noktasına, sonra inişe; bağlantı kopsa da çalışır. Ayrıca `TAKEOFF` önce İHA'daki görevi okur; yalnızca `DO_LAND_START` içeriyorsa (iniş görevi ya da iniş dizili görev) ya da `ADAPTER_ONBOARD_TERRAIN=false` iken arazi frame'li öğe içeriyorsa (arazi kapalıyken `PreArm: terrain disabled` verir) siler, başka görevlere dokunmaz. Ayrıntı: `docs/contracts/command-v1.md`.
- `sessionId`, adaptör her başladığında bir kez üretilen rastgele UUID'dir; adaptör çalıştığı sürece değişmez.
- `seq` her adaptör oturumunda her İHA için 0'dan başlar ve mesaj üretilirken atanır; tampon taşması ya da unroutable yüzünden kaybolan mesajlar tüketicide `seq` boşluğu olarak görünür.

## Komutlar

Sözleşmenin tamamı: `docs/contracts/command-v1.md`.

- Adaptör `otonom.command` exchange'ini ve `edge.commands` kuyruğunu (durable, `x-message-ttl` 10 sn, `command.#`) tanımlar ve telemetriden ayrı bir bağlantıyla tüketir. Bağlantı koparsa telemetri yayıncısıyla aynı backoff ile yeniden bağlanır.
- Mesaj alınır alınmaz ack edilir, sonra uygulanır (at-most-once): adaptör çökerse komut ikinci kez çalışmaz.
- `issuedAt` 10 saniyeden eskiyse komut uygulanmaz ve `EXPIRED` döner. Tanımsız tip, eksik parametre ya da bilinmeyen İHA `REJECTED` döner. İHA 5 saniye içinde cevap vermezse `TIMEOUT` döner.
- Sonuçlar `result.<droneId>` routing key'iyle publisher confirms kullanılarak yayınlanır.
- Her komut tek satır loglanır:

```
Command 3f2b8c1e-... drone=3 type=RTL status=ACCEPTED: MAV_CMD_NAV_RETURN_TO_LAUNCH accepted
```

`FAULT_LINK_DROP` İHA'ya bir şey göndermez; adaptör o İHA'nın anlık görüntülerini istenen süre boyunca üretmez, böylece çekirdek bağlantı kopmasını görür. Bu sırada `seq` ilerlemez.
