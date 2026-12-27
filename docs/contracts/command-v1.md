# Komut sözleşmesi, sürüm 1

Çekirdekten İHA'ya giden komutların ve adaptörün döndürdüğü sonuçların RabbitMQ sözleşmesi. Uygulayan taraf: `edge-adapter` (`command_schema.py`, `command_executor.py`, `command_channel.py`).

## Topoloji

| Öğe | Değer |
|---|---|
| Exchange | `otonom.command`, `topic`, durable |
| Komut routing key | `command.<droneId>` |
| Sonuç routing key | `result.<droneId>` |
| Adaptörün kuyruğu | `edge.commands`, durable, `x-message-ttl` = 10000 ms, `command.#` ile bağlı |

- Adaptör exchange'i ve `edge.commands` kuyruğunu kendisi tanımlar. Kuyruğu başka biri tanımlayacaksa argümanları aynı olmalıdır, yoksa RabbitMQ tanımı reddeder.
- Sonuç kuyruğunu çekirdek tanımlar: `core.command.results`, durable, `result.#` ile bağlı. Sonuçlar `mandatory` ile gönderilir; bağlı kuyruk yoksa sonuç loglanır ve atılır.
- Bütün mesajlar UTF-8 JSON'dır, `content_type` `application/json`. Sonuçlar persistent'tır.

## Komut mesajı

```json
{
  "schemaVersion": 1,
  "commandId": "3f2b8c1e-7d4a-4b6e-9f10-2a3b4c5d6e7f",
  "droneId": 3,
  "type": "GOTO",
  "params": {"lat": 38.6063, "lon": 39.2914, "alt": 120},
  "issuedAt": "2026-11-05T12:00:00.000Z"
}
```

| Alan | Tür | Açıklama |
|---|---|---|
| `schemaVersion` | int | Her zaman `1` |
| `commandId` | UUID metni | Komutun kimliği; sonuç bu kimlikle döner |
| `droneId` | pozitif int | Hedef İHA (MAVLink System ID) |
| `type` | metin | Aşağıdaki tiplerden biri |
| `params` | nesne | Tipe göre parametreler; parametresiz tiplerde `{}` veya hiç yazılmaz. Bilinmeyen ek alanlar yok sayılır |
| `issuedAt` | ISO 8601 | Komutun üretildiği an; saat dilimi (`Z` veya `+03:00`) zorunludur |

## Komut tipleri

| Tip | Parametreler | İHA'ya giden | Başarı ölçütü |
|---|---|---|---|
| `RTL` | - | `COMMAND_LONG` `MAV_CMD_NAV_RETURN_TO_LAUNCH` | `COMMAND_ACK` ACCEPTED |
| `RESUME_MISSION` | - | `COMMAND_LONG` `MAV_CMD_DO_SET_MODE`, mod AUTO | `COMMAND_ACK` ACCEPTED |
| `LOITER` | - | `COMMAND_LONG` `MAV_CMD_DO_SET_MODE`, mod LOITER | `COMMAND_ACK` ACCEPTED |
| `GOTO` | `lat` (-90..90), `lon` (-180..180), `alt` (m, eve göre, >= 0) | `COMMAND_INT` `MAV_CMD_DO_REPOSITION`, frame `MAV_FRAME_GLOBAL_RELATIVE_ALT`, GUIDED'a geçiş bayrağıyla | `COMMAND_ACK` ACCEPTED |
| `ROUTE` | `waypoints` (`[[lat, lon, alt], ...]`, 1..100 nokta; `alt` m, eve göre, >= 0; sonuncusu hedef); isteğe bağlı `landing` (`{"approach": [lat, lon, alt], "land": [lat, lon]}`, bkz. "İniş dizisi") | Görev (mission) yüklemesi (`landing` varsa önce RTL irtifası okunur: `PARAM_REQUEST_READ` `RTL_ALTITUDE`, eski firmware'de `ALT_HOLD_RTL`; bkz. "RTL irtifası parametresi"), ardından `MISSION_SET_CURRENT` seq = 1, ardından `COMMAND_LONG` `MAV_CMD_DO_SET_MODE`, mod AUTO (aşağıya bakın) | `MISSION_ACK` `MAV_MISSION_ACCEPTED`, `MISSION_CURRENT` seq = 1, mod `COMMAND_ACK` ACCEPTED |
| `MISSION_UPLOAD` | `waypoints` (`ROUTE` gibi, 1..100 nokta), `loop` (bool, verilmezse `false`), `startSeq` (tam sayı, 1..nokta sayısı, verilmezse 1), isteğe bağlı `landing` (`ROUTE` gibi) | Görev yüklemesi (`ROUTE` gibi; öğeler aşağıda), ardından `MISSION_SET_CURRENT` seq = `startSeq`, ardından `COMMAND_LONG` `MAV_CMD_DO_SET_MODE`, mod AUTO | `MISSION_ACK` `MAV_MISSION_ACCEPTED`, `MISSION_CURRENT` seq = `startSeq`, mod `COMMAND_ACK` ACCEPTED |
| `LAND` | `approach` (`[lat, lon, alt]`, alt m eve göre, >= 0), `land` (`[lat, lon]`, home), isteğe bağlı `altFrame` (aşağıya bakın) | Görev yüklemesi `[home yer tutucu, DO_LAND_START, NAV_WAYPOINT yaklaşma, NAV_LAND]`, ardından `MISSION_SET_CURRENT` seq = 1, ardından mod AUTO (aşağıya bakın) | `MISSION_ACK` `MAV_MISSION_ACCEPTED`, `MISSION_CURRENT` seq = 1 veya 2, mod `COMMAND_ACK` ACCEPTED |
| `TAKEOFF` | `alt` (m, eve göre, 30..300; verilmezse 60) | Sırayla: İHA'daki görev okunur; `DO_LAND_START` içeriyorsa ya da `ADAPTER_ONBOARD_TERRAIN=false` iken arazi frame'li öğe içeriyorsa `MISSION_CLEAR_ALL` (aşağıya bakın); `PARAM_SET` `TKOFF_ALT` = `alt`; `COMMAND_LONG` `MAV_CMD_DO_SET_MODE`, mod TAKEOFF; `COMMAND_LONG` `MAV_CMD_COMPONENT_ARM_DISARM`, param1 = 1 | `PARAM_VALUE` aynı değer, mod `COMMAND_ACK` ACCEPTED, arm `COMMAND_ACK` ACCEPTED |
| `DISARM` | - | `COMMAND_LONG` `MAV_CMD_COMPONENT_ARM_DISARM`, param1 = 0, param2 = 0 (force yok; otopilot havadayken reddeder) | `COMMAND_ACK` ACCEPTED |
| `FENCE_UPLOAD` | `version` (boş olmayan metin, en fazla 64 karakter), `action` (`RTL` veya `REPORT`), `polygons` (`[[[lat, lon], ...], ...]`; poligon başına en az 3 köşe, toplam en fazla 500 köşe) | Sırayla: fence listesi (aşağıya bakın); `polygons` boşsa yalnızca `PARAM_SET` `FENCE_ENABLE` = 0, değilse `PARAM_SET` `FENCE_ACTION` (RTL = 1, REPORT = 0); `PARAM_REQUEST_READ` `FENCE_TYPE`, poligon biti (4) yoksa `PARAM_SET` `FENCE_TYPE` = eski değer \| 4; `PARAM_SET` `FENCE_ENABLE` = 1 | `MISSION_ACK` `MAV_MISSION_ACCEPTED` ve bütün parametrelerde `PARAM_VALUE` aynı değer |
| `FAULT_BATTERY_DRAIN` | - | `PARAM_SET` `BATT_AMP_PERVLT` = 68 (SITL'in sabit 17'si x 4; okuma ve hatırlama yok) | `PARAM_VALUE` aynı değer. `detail`: `battery drain x4: BATT_AMP_PERVLT=68` |
| `FAULT_GPS_LOSS` | `enabled` (bool; `true` = GPS kaybı) | `PARAM_SET` `SIM_GPS1_ENABLE` (0/1) veya, o yoksa, `SIM_GPS_DISABLE` (1/0) | `PARAM_VALUE` aynı değer |
| `FAULT_GPS_SPOOF` | `enabled` (bool; `true` = GPS sahteciliği) | Önce bu bağlantıda bir kez parametre araması: `PARAM_REQUEST_READ` `SIM_GPS1_GLTV_X`, cevap yoksa `SIM_GPS1_GLTCH_X` ve `SIM_GPS_GLITCH_X` (eski firmware) birlikte. `true`: `SIM_GPS1_GLTV` varsa `_X/_Y/_Z` = 3, 3, -0,5 m/s (NED; konum yavaşça kuzeydoğuya ve yukarı kayar), yoksa konum glitch'i `_X/_Y/_Z` = 0,002°, 0,002°, 40 m (bir anda). `false`: bulunan bütün glitch parametrelerinin üç ekseni = 0 | `PARAM_VALUE` aynı değer. `detail`: `GPS spoofing on (slow drift): …`, `GPS spoofing on (position offset at once): …`, `GPS spoofing off: …`. Hiçbir parametre cevap vermezse `FAILED`, `detail` `GPS spoofing parameters not found (no answer for SIM_GPS1_GLTV_X, SIM_GPS1_GLTCH_X or SIM_GPS_GLITCH_X)`. Geriye uyumlu olarak eklendi; tanımayan eski adaptör `REJECTED` ("unknown command type") verir |
| `FAULT_LOW_ALTITUDE` | - | `PARAM_SET` RTL irtifası = 20 m (`RTL_ALTITUDE` = 20; eski firmware'de `ALT_HOLD_RTL` = 2000 cm), ardından RTL | İkisi de başarılı. İki parametre de cevap vermezse `FAILED`, `detail` `RTL altitude parameter not found (no answer for RTL_ALTITUDE or ALT_HOLD_RTL)` |
| `FAULT_LINK_DROP` | `seconds` (1..60) | Hiçbir şey | Adaptör o İHA'nın telemetrisini bu süre boyunca yayınlamaz; hemen ACCEPTED |
| `FAULT_RESET` | - | `SIM_BATT_CAP_AH` = 0 (SITL varsayılanı, sınırsız sim bataryası; önceden 10'du), `BATT_AMP_PERVLT` = 17 (SITL varsayılanı; adaptör yeniden başlamış olsa da; parametre yoksa atlanır, komut başarısız olmaz), GPS açık, GPS glitch parametreleri (bulunanlar; `FAULT_GPS_SPOOF`) = 0 (hiçbiri yoksa atlanır, komut başarısız olmaz), RTL irtifası = İHA'nın kademeli eve dönüş irtifası (aşağıya bakın; `RTL_ALTITUDE` IHA-1 100, IHA-2 130 m; eski firmware'de `ALT_HOLD_RTL` 10000, 13000 cm), ardından `COMMAND_LONG` `MAV_CMD_BATTERY_RESET` (param1 = 0xFF bütün bataryalar, param2 = 100 %); süren link drop iptal edilir | Bütün parametreler doğrulanır. Batarya sıfırlaması reddedilirse komut yine ACCEPTED olur, `detail` `battery reset not supported (<sonuç>)` içerir (test sayfası "SITL yeniden başlatılınca batarya dolar" notunu gösterir) |
| `FAULT_BATTERY_DRAIN_OFF` | - | `PARAM_SET` `BATT_AMP_PERVLT` = 17 (SITL varsayılanı). Batarya doldurulmaz, diğer arızalara dokunulmaz | `PARAM_VALUE` aynı değer. `detail`: `battery drain off: BATT_AMP_PERVLT=17` |
| `FAULT_LOW_ALTITUDE_OFF` | - | `PARAM_SET` RTL irtifası = İHA'nın kademeli eve dönüş irtifası (aşağıya bakın); RTL **gönderilmez** | `PARAM_VALUE` aynı değer. `detail`: `low RTL altitude off: RTL_ALTITUDE=<m>` (ör. IHA-3 için `160`), eski firmware'de `low RTL altitude off: ALT_HOLD_RTL=<cm>` (`16000`). Önceki sürüm her İHA'ya 10000 cm yazıyordu |
| `FAULT_LINK_DROP_OFF` | - | Hiçbir şey | Süren link drop biter, adaptör telemetriyi yeniden yayınlar (link drop yoksa da); hemen ACCEPTED. `detail`: `telemetry of drone <id> is published again`. Core bu tipi İHA'nın bağlantısı `ONLINE` değilken de kabul eder (aşağıya bakın) |
| `FAULT_BATTERY_CAPACITY_OFF` | - | `PARAM_SET` `SIM_BATT_CAP_AH` = 0 (sınırsız sim bataryası) | `PARAM_VALUE` aynı değer. `detail`: `battery capacity unlimited: SIM_BATT_CAP_AH=0` |

- `FAULT_*` tipleri yalnızca SITL'de anlamlıdır, çünkü simülatörün `SIM_*` parametrelerini değiştirir.
- `*_OFF` tipleri (sonradan eklendi, geriye uyumlu: mevcut tipler ve parametreleri değişmedi) birer arızayı kapatır; diğer arızalara ve bataryanın şarjına dokunmaz. Var olan tiplere `enabled` parametresi eklemek yerine ayrı tip seçildi: bu tipleri tanımayan eski bir adaptör komutu `REJECTED` ("unknown command type") ile reddeder, "kapat" isteğini yanlışlıkla "aç" diye uygulamaz. Bütün `*_OFF` tipleri `FAULT_*` olduğu için yalnızca `otonom.sim.enabled` iken kabul edilir ve sonrasında arıza durumu yeniden okunur.
- Mod numaraları ArduPlane'e göredir (AUTO = 10, LOITER = 12, TAKEOFF = 13).
- `TAKEOFF` adımları birbirini bekler: `TKOFF_ALT` doğrulanmadan mod, mod onaylanmadan arm gönderilmez. ArduPlane TAKEOFF modunda arm edilince kalkar. Bir adım başarısız olursa sonraki adımlar gönderilmez.
- **Kalkıştan önce engel olan görevin silinmesi (adaptör davranışı):** `TAKEOFF`'un ilk adımında adaptör İHA'daki görevi indirir: `MISSION_REQUEST_LIST`, ardından `MISSION_COUNT`, sonra 1. öğeden başlayarak (0 home) her öğe için `MISSION_REQUEST_INT` -> `MISSION_ITEM_INT` (her cevap 5 sn içinde). Aşağıdaki kurallardan birine uyan **ilk** öğede okumayı bırakır, indirmeyi `MISSION_ACK` ile kapatır ve `MISSION_CLEAR_ALL` gönderir (`MISSION_ACK` ACCEPTED beklenir). Ardından `TKOFF_ALT` adımına geçer.
  - **İniş görevi** (`landing`): öğe `MAV_CMD_DO_LAND_START`. `LAND`'in yüklediği iniş görevi İHA'da kalır; çekirdeğin her `ROUTE` / `MISSION_UPLOAD`'u da sonunda bir iniş dizisi taşır (bkz. "İniş dizisi"). Kalırsa kalkıştan sonraki bir `RESUME_MISSION` eski inişi ya da eski görevi yeniden uçar, batarya failsafe'i de önceki uçuş için planlanmış yaklaşmayla iner. Bu yüzden çekirdek her `TAKEOFF`'u İHA'daki görevi silen komut sayar (`DroneMissionService`): kalkıştan sonraki `RESUME_MISSION` atanmış görevi yeniden yükler (iniş dizisiyle birlikte).
  - **Arazi görevi** (`terrain`, yalnızca `ADAPTER_ONBOARD_TERRAIN=false` iken): öğenin frame'i `MAV_FRAME_GLOBAL_TERRAIN_ALT` ya da `MAV_FRAME_GLOBAL_TERRAIN_ALT_INT`. Örnek: arazi açıkken yapılmış önceki bir çalıştırmadan kalan görev. ArduPlane böyle bir görev için arazi veritabanı ister; `TERRAIN_ENABLE` = 0 iken arm etmez (`PreArm: terrain disabled`). `ADAPTER_ONBOARD_TERRAIN=true` iken bu kural yoktur, arazi frame'li görevler silinmez.
  - Bu kurallara uymayan görev **silinmez**. Çekirdek yerdeki İHA'ya `ROUTE` / `MISSION_UPLOAD` göndermez (409). Görev başlatma akışında da önce `TAKEOFF`, tırmanıştan sonra `MISSION_UPLOAD` gelir (`MissionLaunchService`). Yerde başka bir yer istasyonunun yüklediği görev de korunur.
  - Silme olduysa detail ilk eşleşen kurala göre `landing mission cleared, ` ya da `terrain mission cleared, ` ile başlar (`terrain mission cleared, TKOFF_ALT=60, mode TAKEOFF set, armed`). Silme olmadıysa detail eskisi gibidir.
  - Hatalar: okuma reddedilirse (`MISSION_ACK` ile, ör. başka bir yükleme sürerken) `REJECTED` `reading the mission on board refused by the aircraft: <MAV_MISSION_RESULT>`. Silme reddedilirse `REJECTED` `clearing the landing mission refused by the aircraft: <MAV_MISSION_RESULT>` (arazi görevinde `clearing the terrain mission ...`). Cevap gelmezse `TIMEOUT`. Bu durumların hiçbirinde `TKOFF_ALT`, mod ve arm gönderilmez.
- Arm reddedilirse (`REJECTED`) adaptör `COMMAND_LONG` `MAV_CMD_RUN_PREARM_CHECKS` (401) gönderir; otopilot kalkış öncesi kontrollerini yeniden çalıştırıp sebeplerini tekrar bildirir. Bu komutun `COMMAND_ACK`'i beklenmez (sonucu etkilemez). Adaptör ardından 2 saniye boyunca gelen `STATUSTEXT`'leri toplar; bu bekleme `TIMEOUT` üretmez. `detail`, komut başlamadan en fazla 3 saniye öncesinden komutun sonuna kadar o İHA'dan gelen ve `PreArm:` ile başlayan metinleri, tekrarsız ve `; ` ile ayrılmış olarak içerir; örneğin `arming refused by the aircraft: MAV_RESULT_FAILED; PreArm: GPS not healthy`. Hiç `PreArm:` metni gelmediyse son parça `the autopilot reported no reason, see the MAVProxy console` olur (arayüzde "Otopilot sebep bildirmedi, MAVProxy konsoluna bakın").
- `TAKEOFF` ve `DISARM` bu sürümde geriye uyumlu olarak eklendi; `schemaVersion` 1 kalır. Bu tipleri tanımayan eski bir adaptör onları `REJECTED` ("unknown command type") ile cevaplar.
- `FENCE_UPLOAD` da geriye uyumlu olarak eklendi; `schemaVersion` 1 kalır. Eski bir adaptör onu `REJECTED` ("unknown command type") ile cevaplar.
- `ROUTE` da geriye uyumlu olarak eklendi; `schemaVersion` 1 kalır. Eski bir adaptör onu `REJECTED` ("unknown command type") ile cevaplar.
- `MISSION_UPLOAD` da geriye uyumlu olarak eklendi; `schemaVersion` 1 kalır. Eski bir adaptör onu `REJECTED` ("unknown command type") ile cevaplar.
- `ROUTE` ve `MISSION_UPLOAD`'a isteğe bağlı `altFrame`, `wpRadius`, `l1Period` parametreleri geriye uyumlu olarak eklendi; `schemaVersion` 1 kalır (bkz. "Uçuş parametreleri ve arazi takibi"). Verilmezlerse davranış eskisidir; eski bir adaptör bilinmeyen anahtarları yok sayar.
- `LAND` da geriye uyumlu olarak eklendi; `schemaVersion` 1 kalır. Eski bir adaptör onu `REJECTED` ("unknown command type") ile cevaplar.
- `GOTO` ve `LAND`'e isteğe bağlı `altFrame` geriye uyumlu olarak eklendi; `schemaVersion` 1 kalır. Verilmezse `RELATIVE`'dir (eski davranış); `altFrame`'i tanımayan eski bir adaptör onu yok sayar ve irtifaları eve göre uçar.
- **Uçuş aşamasına göre kabul (core).** Core bir komutu kuyruğa yazmadan önce İHA'nın uçuş aşamasını (`FlightPhaseResolver`) hesaplar ve tek tablo (`CommandRules`) ile kontrol eder; uymayan komut kaydedilmez, 409 ile döner. Aynı tablo canlı durumda `availableCommands` olarak arayüze gider, arayüz butonları yalnızca buradan çizer.
  - Aşamalar: `GROUND_SAFE` (motorlar kapalı), `GROUND_ARMED` (motorlar açık, havada değil), `TAKING_OFF` (mod TAKEOFF), `AIRBORNE`, `LANDING` (mod LAND/QLAND, ya da AUTO'da bir iniş uçuluyor: kabul edilmiş bir `LAND` görevi, veya kabul edilmiş `ROUTE` / `MISSION_UPLOAD`'un iniş dizisi, yani `status.missionSeq` dizinin öğelerinden biri; örneğin batarya failsafe'i oraya atladıktan sonra), `UNKNOWN`. Çekirdek yeniden başlarsa İHA'daki görevi, İHA'nın aşaması ilk sorulduğunda en yeni kabul edilmiş `MISSION_UPLOAD` / `ROUTE` / `LAND` / `TAKEOFF` komutundan bir kez okur. `LANDING`'de `RTL` serbest kalır (iniş dizisinden çıkış / pas geçme); `LOITER`, `GOTO`, `RESUME_MISSION` ve operasyonun duraklat/devam komutları iniş yapan İHA'ya gönderilmez.
  - "Havada": armed **ve** (arazi verisi `OK` ise `agl` >= 10 m, değilse `altRel` >= 10 m **veya** yer hızı >= 8 m/sn **veya** hava hızı >= 10 m/sn). Kalkış noktasından alçak bir vadi üstünde (`altRel` < 0) uçan İHA bu yüzden havada sayılır.

  | Komut | GROUND_SAFE | GROUND_ARMED | TAKING_OFF | AIRBORNE | LANDING | UNKNOWN |
  |---|---|---|---|---|---|---|
  | `TAKEOFF` | ✓ | ✓ | – | – | – | – |
  | `LOITER`, `GOTO`, `RESUME_MISSION` | – | – | – | ✓ | – | – |
  | `LAND` | – | – | – | ✓ | – | – |
  | `ROUTE`, `MISSION_UPLOAD` | – | – | ✓ | ✓ | – | – |
  | `DISARM` | – | ✓ (*) | – | – | – | – |
  | `RTL` | API'de ✓, kartta – | API'de ✓, kartta – | ✓ | ✓ | ✓ | ✓ |
  | `FENCE_UPLOAD` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
  | `FAULT_*` | yalnızca `otonom.sim.enabled` | | | | | |

  (*) Yer hızı >= 3 m/sn ya da yükseklik >= 5 m iken değil. Bağlantısı `ONLINE` olmayan İHA, `FAULT_LINK_DROP_OFF` dışında hiçbir komutu almaz (`DroneNotOnlineException`); bağlantı kesme İHA'yı `STALE` ve `LOST` yaptığı için onu erken bitiren komut her bağlantı durumunda kabul edilir (adaptör yayın yapmazken de komut kuyruğunu okur). `UNKNOWN` (armed durumu, ya da armed bir İHA'nın hiçbir yükseklik ve hız değeri bilinmiyor) güvenli tarafta kalır: yalnızca `RTL` ve `FENCE_UPLOAD` (ve simülasyon açıkken `FAULT_*`) kabul edilir, diğer bütün komutlar "İHA'nın uçuş durumu bilinmiyor" sebebiyle reddedilir.
  - 409 gövdeleri: yerdeki İHA'ya uçuş komutu `Drone on ground`, havadaki İHA'ya `TAKEOFF`/`DISARM` `Drone in flight` (eskisi gibi); kalkış, iniş ya da bilinmeyen uçuş aşamasındaki diğer retler `Command not allowed in this flight phase` başlığıyla, `droneId`, `commandType`, `flightPhase` alanlarıyla döner. `detail` tablodaki Türkçe sebeptir. Bu kurallar mesaj biçimini değiştirmez; daha önce 409 almayan üç durum artık alır: motorları zaten kapalı İHA'ya `DISARM`, iniş/kalkış sırasında uçuş komutları ve uçuş aşaması bilinmeyen İHA'ya `RTL` ve `FENCE_UPLOAD` dışındaki komutlar.
- **Kritik bataryada otomatik iniş (core, yedek).** Asıl koruma otopilottadır ve bağlantı koparsa da çalışır (`BATT_FS_CRT_ACT` = 2 ve iniş dizisi, aşağıya bakın). Core yalnızca yedektir (`CriticalBatteryLanding`, `otonom.safety.auto-land-on-critical-battery`, varsayılan `true`). Havadaki (`AIRBORNE` ya da `TAKING_OFF`) bir İHA'da kritik batarya alarmı açılınca (ya da uyarıdan kritiğe yükselince):
  - İHA zaten iniyorsa (`LANDING`) hiçbir şey gönderilmez; alarm mesajına " · İHA zaten iniyor; komut gönderilmedi" eklenir.
  - İHA evin `otonom.safety.auto-land-radius-m` (varsayılan 300 m) yakınındaysa `LAND` bir kez gönderilir (`LandingService` planlar); alarma " · Ev yakınında; otomatik iniş (LAND) gönderildi" (ya da gönderilemediyse " · Otomatik iniş (LAND) gönderilemedi: <sebep>") eklenir. Başarısız `LAND` yeniden denenmez.
  - Daha uzaktaysa **`RTL` gönderilmez** (otopilot zaten eve dönüyor ya da kendi kritik eşiğinde dönecek). Core telemetriyi izler (`otonom.safety.auto-land-check-interval`, 1 sn) ve İHA yarıçapın içine girince `LAND`'i bir kez gönderir (" · Eve yaklaştı; otomatik iniş (LAND) gönderildi"). Alarm mesajına mod RTL ise " · İHA zaten eve dönüyor; evin 300 m yakınında iniş başlatılacak", değilse " · İHA evden <m> m uzakta, otopilotun batarya korumasına bırakıldı; evin 300 m yakınına girince iniş başlatılacak" eklenir. İzleme sırasında İHA kendisi inişe geçerse (" · İHA inişe geçti; komut gönderilmedi"), yere inerse ya da alarm kapanırsa izleme biter; bağlantısı `ONLINE` değilken komut gönderilmez, beklenir.
  - Home ya da konum bilinmiyorsa komut gönderilmez (" · İHA'nın home noktası ya da konumu bilinmiyor; otomatik iniş gönderilmedi").
  - **Uçuş başına bir kez, yeniden başlatmada da:** core yeniden başlayınca alarmlar yeniden açılır; İHA'nın son `TAKEOFF`'undan beri (hiç `TAKEOFF` yoksa son 2 saatte) `note`'u bu notla başlayan bir `LAND` gönderilmişse yeniden gönderilmez (" · Otomatik iniş bu uçuşta zaten gönderilmişti; tekrar gönderilmedi").
  - Komutun `note` alanı "Kritik batarya alarmı üzerine core tarafından otomatik gönderildi" olur. Eski `otonom.safety.auto-rtl-on-critical-battery` / `auto-rtl-cooldown` ayarları kaldırıldı.
- **Bingo (dönüş enerjisi) koruması (core).** `BingoRule` havadaki (`AIRBORNE` ya da `TAKING_OFF`) her İHA için eve dönüp inmek için gereken bataryayı hesaplar: `gereken = eve düz mesafe / dönüş hızı × tüketim (%/dk) + iniş payı + güvenlik payı` (yukarı yuvarlanır). Dönüş hızı ölçülen yer hızıdır, ama `otonom.bingo.cruise-speed-ms`'den (22) fazla sayılmaz ve `min-ground-speed-ms`'nin (5) altındaysa seyir hızı kullanılır. Tüketim, batarya yüzdesinin `consumption-window` (60 sn) kayan penceredeki düşüşüdür (pencere en az `min-measurement` 20 sn'yi kapsayınca ölçülmüş sayılır, `min-consumption-percent-per-min` 1'in altına inmez); ölçüm yoksa `default-consumption-percent-per-min` (6) kullanılır. Yüzde yükselirse (batarya sıfırlandı) ya da İHA yere inerse ölçüm baştan başlar. Pay varsayılanları: `landing-reserve-percent` 5, `safety-margin-percent` 5.
  - Kalan < gereken × `warn-factor` (1.3): `BINGO` alarmı `WARNING` ("Bingo yaklaşıyor: dönüş için %X gerekli, kalan %Y"). Kalan ≤ gereken: `CRITICAL` ("Bingo: dönüş için %X gerekli, kalan %Y"). Home, konum ya da batarya bilinmiyorsa alarm yok; iniş yapan İHA'ya alarm yok.
  - `CRITICAL`'de `BingoReturn` (`otonom.bingo.auto-rtl`, varsayılan `true`) `RTL`'i **uçuş başına bir kez** gönderir; `note` "Bingo (dönüş enerjisi) alarmı üzerine core tarafından otomatik gönderildi" olur ve alarma " · Otomatik eve dönüş (RTL) gönderildi" (ya da " · Otomatik eve dönüş (RTL) gönderilemedi: <sebep>") eklenir. Gönderilmez: İHA iniyorsa (" · İHA iniyor; RTL gönderilmedi"), modu zaten RTL ise (" · İHA zaten eve dönüyor; RTL gönderilmedi"), bu uçuşta kritik batarya `LAND`'i gönderildiyse (" · Kritik batarya inişi gönderilmişti; RTL gönderilmedi") ya da bu uçuşta (son `TAKEOFF`'tan beri, yoksa son 2 saat) bu notla bir `RTL` gönderildiyse; sonuncusu core yeniden başlasa da geçerlidir (" · Otomatik eve dönüş bu uçuşta zaten gönderilmişti; tekrar gönderilmedi"). Sonrasını kritik batarya inişi devralır (yukarıdaki madde ve otopilotun batarya koruması).
  - **Eve ulaşamaz (`HOME_UNREACHABLE`, her zaman `CRITICAL`).** Aynı tahminde gereken, kalanı `otonom.bingo.unreachable-margin-percent` (varsayılan 10) puandan **fazla** aşıyorsa (`gereken > kalan + 10`) `HomeUnreachableRule` ayrı bir alarm açar: "Eve ulaşamaz: dönüş için %X gerekli, kalan %Y. Batarya eve dönüp inmeye yetmiyor; nereye ineceğine operatör karar vermeli (otomatik eylem yok)". Pay, tahminin küçük hatasının "ulaşamaz" dedirtmemesi içindir; aradaki durum (gereken ≥ kalan, ama farkı 10 puan ya da daha az) yalnız `BINGO` `CRITICAL`'dir. Koşullar `BINGO` ile aynıdır: yalnız havadaki İHA, bağlantı `ONLINE`, home/konum/batarya biliniyor, `otonom.bingo.enabled` açık. **Bu alarm hiçbir komut göndermez.** Eve dönüş yetmediğine göre doğru eylem en yakın uygun yere inmektir; yedek iniş noktaları henüz yoktur (sonraki iş), bu yüzden karar operatördedir. Aynı anda açık olan `BINGO` `CRITICAL`'in otomatik `RTL`'i (`BingoReturn`) ve kritik batarya inişi eskisi gibi çalışır; bu alarm onları değiştirmez ya da durdurmaz.
  - **Tahmini düşme noktası (yalnız tahmin, otomatik eylem yok).** İHA eve ulaşamazken (`unreachable`) `ReturnBatteryEstimator` İHA'nın nereye düşeceğini **tahmin eder**: aynı dönüş hızı ve tüketimle kalan batarya `kalan / tüketim` dakika motorlu uçuş sağlar (`mesafe = süre × dönüş hızı`); batarya bitince motor durur ve İHA `eve göre irtifa (altRel) × otonom.bingo.glide-ratio` (varsayılan 8) kadar süzülür. İHA eve giden düz çizgi üzerinde bu toplam mesafe kadar ilerletilir; çıkan nokta tahmini düşme noktasıdır. Belirsizlik yarıçapı bu mesafenin `impact-radius-fraction`'ı (0.2), en az `impact-radius-min-m` (150 m); tüketim bu uçuşta ölçülmemişse `unmeasured-radius-factor` (2) katıdır. Motorlu uçuş ve süzülme eve yetiyorsa nokta yoktur. Nokta etkin bir yasak bölgenin içindeyse (PostGIS `ST_Intersects`, `geography`; cevap aynı ~10 m'lik nokta için 5 sn önbellekte tutulur) eve ulaşamaz alarmının metnine "; tahmini düşme noktası: <bölge adı> bölgesi" eklenir. Alarm metni, diğer kısımları gibi alarmı açan değerlendirmedeki tahmindir; sonradan güncellenmez. Tahmin rüzgârı, gerçek süzülme performansını ve otopilotun kendi failsafe'ini (`BATT_FS_*`, ki İHA'yı daha önce indirebilir) hesaba katmaz; bu yüzden arayüzde ve burada "tahmini" diye anılır ve hiçbir komut göndermez (yedek iniş noktaları sonraki iştir).
  - Aynı tahmin canlı İHA durumunda `returnBattery` alanı olarak yayınlanır (`requiredPercent`, `level` NORMAL/WARNING/CRITICAL, `distanceM`, `consumptionPerMin`, `consumptionMeasured`, `unreachable` (yukarıdaki eve ulaşamaz koşulu; `true` iken `level` de `CRITICAL`'dir, kartta "Dönüş: %X" yerine "EVE ULAŞAMAZ" yazar); yerde, inişte ya da home/konum bilinmiyorsa `null`) ve görev doğrulamasında `range` alanı olarak kullanılır (İHA'dan 1. noktaya, görev ya da döngüde bir tur, eve dönüş; seyir hızıyla; `exceeds` ise uyarıdır, görevi engellemez, `ok`'u değiştirmez). İkisi de yeni alandır; eski istemciler etkilenmez. `unreachable` de sonradan eklenen bir alandır, `level`'in değerleri değişmedi. `returnBattery.impactPoint` da sonradan, geriye uyumlu eklendi: yalnız `unreachable` iken ve nokta varken dolu (`lat`, `lon`, `radiusM` 10 m'ye yuvarlı, `insideZone`, `zoneName` (bölge yoksa `null`), `distanceM` İHA'dan noktaya, `secondsToImpact`), aksi halde `null`. Harita yalnız bu alan doluyken İHA'dan noktaya kesikli kırmızı çizgi, X işareti, belirsizlik dairesi ve "Tahmini düşme ±300 m" etiketini çizer; normalde hiçbir şey çizilmez.
- **Batarya failsafe kurulumu (adaptör davranışı).** Arazi takibi kurulumundan sonra adaptör her İHA için bir kez `BATT_FS_LOW_ACT` = 1 (RTL) ve `BATT_FS_CRT_ACT` = 2 (Land; bkz. "İniş dizisi") ayarlar, ardından gerilim eşiklerini `BATT_LOW_VOLT` = `ADAPTER_BATT_LOW_VOLT` (varsayılan 10.5 V) ve `BATT_CRT_VOLT` = `ADAPTER_BATT_CRT_VOLT` (varsayılan 10.0 V; 3S LiPo için hücre başına 3.5 / 3.33 V) yapar, sonra `PARAM_REQUEST_READ` ile `BATT_CAPACITY`'yi (mAh) okur ve `BATT_LOW_MAH` = kapasitenin %30'u, `BATT_CRT_MAH` = %15'i yapar (core'un alarm eşikleriyle aynı; ArduPilot'ta yüzde eşiği parametresi yoktur). Her biri `PARAM_VALUE` ile doğrulanır; cevapsız ya da farklı değerli parametre atlanır ve uyarı olarak loglanır, kapasite okunamazsa mAh eşikleri atlanır (gerilim eşikleri kapasiteye bağlı değildir, yine kurulur). ArduPilot düşük ya da kritik failsafe'i mAh **ya da** gerilim eşiği aşılınca tetikler (gerilim eşiğin altında `BATT_LOW_TIMER`, varsayılan 10 sn kalmalı); böylece yüzde yanlış olsa da (yanlış `BATT_CAPACITY`, ölçeği bozuk akım sensörü, tam şarj olmamış pil) gerilim çökünce failsafe devreye girer. Kritik eşik düşükten küçük olmalı ve ikisi de 0'dan büyük olmalı; değilse adaptör başlamaz. Başka hücre sayısındaki pil için iki ayar değiştirilir (ör. 4S: 14.0 / 13.3). Arazi kurulumu gibi bir komut değildir ve sonuç mesajı üretmez.
- **RTL irtifası parametresi (adaptör davranışı).** ArduPlane 4.5'te (ArduPilot `Parameters.cpp`, "PARAMETER_CONVERSION - Added: Dec-2023 for ArduPlane-4.5") `ALT_HOLD_RTL` (cm, tamsayı) `RTL_ALTITUDE` (m, ondalıklı) adıyla değişti; eski parametre okunduğunda cevap gelmez. Adaptör RTL irtifasını okuyan ve yazan her yerde (kademeli kurulum, `FAULT_LOW_ALTITUDE` ve `_OFF`, `FAULT_RESET`, iniş dizisi, `simFaults`) önce `RTL_ALTITUDE`'u dener; 2 sn'de cevap yoksa `ALT_HOLD_RTL`'ye düşer. Hangisi cevap verdiyse **İHA başına** hatırlanır ve o bağlantı boyunca yalnız o ad kullanılır; bağlantı yeniden açılınca (SITL ya da adaptör yeniden başlaması, başka firmware) yeniden aranır. Değerler adaptör içinde hep metredir; yazarken `RTL_ALTITUDE` metre, `ALT_HOLD_RTL` × 100 cm gönderilir. `detail` ve loglar parametreyi kendi adı ve birimiyle yazar: `RTL_ALTITUDE=160` ya da `ALT_HOLD_RTL=16000`. İki ad da cevap vermezse yazan komut `FAILED` döner (`RTL altitude parameter not found (no answer for RTL_ALTITUDE or ALT_HOLD_RTL)`); okuyan yerler değeri bilinmiyor sayar (iniş dizisi 100 m kullanır, `simFaults.rtlAltitudeM` `null`). Core her iki biçimi de Türkçeye çevirir. Adaptörün kullandığı diğer parametreler (`TKOFF_ALT`, `WP_RADIUS`, `NAVL1_PERIOD`, `RTL_AUTOLAND`, `TERRAIN_*`, kullandığı `BATT_*`, `FENCE_*`, `SIM_BATT_CAP_AH`, `SIM_GPS1_ENABLE`) ArduPlane 4.8.0-dev'de aynı adla duruyor; `SIM_GPS_DISABLE` zaten yedekli okunuyor.
- **Kademeli eve dönüş irtifası (adaptör davranışı).** Operasyon iptal edilince ya da tamamlanınca bütün İHA'lar aynı anda eve döner; evler SITL'de 30 m aralıklı olduğundan aynı RTL irtifasında birbirinin çevresinde tur atarlardı (`docs/design/carpisma-uyarisi.md`, karar 2). Bu yüzden adaptör her İHA'yı ilk duyduğunda, `RTL_AUTOLAND` kurulumundan sonra ve batarya failsafe kurulumundan önce, bir kez RTL irtifası = `ADAPTER_RTL_ALT_BASE_M` + `ADAPTER_RTL_ALT_STEP_M` × (droneId − 1) metre yazar (varsayılan 100 m ve 30 m: IHA-1 100 m, IHA-2 130 m, IHA-3 160 m; `RTL_ALTITUDE`'a metre, eski firmware'de `ALT_HOLD_RTL`'ye cm) ve `PARAM_VALUE` ile doğrular. Taban 20 m'den büyük, adım negatif olmamalıdır; değilse adaptör açılışta durur. 2026-12-26 SITL kaydında (ArduPlane 4.8.0-dev) bu kurulum hiç uygulanmamıştı: adaptör yalnız `ALT_HOLD_RTL`'yi deniyordu ve toplu RTL'de iki İHA aynı 100 m'deydi.
  - Önce RTL irtifası okunur (yukarıdaki ad sırasıyla). Değer 0–20 m ise (EEPROM'da kalmış `FAULT_LOW_ALTITUDE`) dokunulmaz: arıza kapatılana kadar kalır (log: `RTL_ALTITUDE=20 kept (low RTL altitude fault on)`). İki ad da cevap vermezse ya da değer tutmazsa uyarı loglanır (`... the RTL altitude is not staggered`); komut sonucu üretilmez.
  - Kurulumdan sonra arıza durumu yeniden okunur, telemetrinin `simFaults.rtlAltitudeM`'i yeni değeri gösterir; `status.rtlAltitudeM` yazma doğrulanınca hemen güncellenir.
  - `FAULT_LOW_ALTITUDE_OFF` ve `FAULT_RESET` de aynı kademeli değere döndürür (önceden herkes için 100 m'ydi).
  - İniş dizisi (`ROUTE` / `MISSION_UPLOAD`'un `landing`'i) home'un üstündeki noktanın irtifasını yüklemeden hemen önce otopilottan okuduğu için kademeli değeri kendiliğinden kullanır. Core'un `RTL`'i (bingo, operasyon iptali) irtifa taşımaz; otopilot kendi RTL irtifasına (`RTL_ALTITUDE` / `ALT_HOLD_RTL`) tırmanır; bu yüzden bingo ve operasyon RTL'i de kademeli değeri kendiliğinden kullanır. Core'da değişiklik yok.
  - Geriye uyum: mesaj biçimi değişmedi. Yalnız `FAULT_LOW_ALTITUDE_OFF`'un `detail`'indeki sayı İHA'ya göre değişir; core çevirisi sayıyı okur ("Eve dönüş irtifası 160 m'ye döndürüldü").
- **Batarya boşaltma (`FAULT_BATTERY_DRAIN`) nasıl çalışır.** ArduPilot batarya yüzdesini `100 × (1 − harcanan mAh / BATT_CAPACITY)` diye hesaplar; harcanan mAh ölçülen akımın integralidir. Eski uygulama `SIM_BATT_CAP_AH`'yi düşürüyordu; bu yalnız simüle gerilimi değiştirir, yüzdeyi hızlandırmaz. Yeni uygulama akım sensörünün ölçeğini (`BATT_AMP_PERVLT`, akım pininin volt başına amperi) 4 ile çarpar. SITL akım pinini parametreden bağımsız olarak `akım / 17` ile besler (`SITL_State_common.cpp`), bu yüzden ölçülen akım ve yüzdenin düşüşü olduğu yerden, sıçramadan 4 kat hızlanır; `BATT_CAPACITY` ile failsafe eşikleri (`BATT_LOW_MAH` / `BATT_CRT_MAH`) değişmez. SITL'de doğru ölçek her zaman 17 olduğu için boşaltma 68, `FAULT_RESET` 17 yazar; hiçbir şey okunmaz ya da hatırlanmaz, böylece aradaki bir adaptör yeniden başlatması zaten çarpılmış değeri yeniden çarpamaz. `FAULT_RESET` ayrıca `SIM_BATT_CAP_AH`'ı 0'a (sınırsız) çeker ve bataryayı %100'e sıfırlar. Eski boşaltmanın `SIM_BATT_CAP_AH` = 0.3'ü sim bataryanın gerilimini çökertip uçuşta motor gücünü kesiyordu.
- **Arıza durumu (adaptör ve core davranışı, telemetri `simFaults`).** Arızalar tek seferlik değildir: parametreler EEPROM'da kalır, kapatılana kadar (`*_OFF` ya da `FAULT_RESET`; SITL yeniden başlasa bile) açık kalır. Adaptör, bir otopilot yeni açılan bir bağlantıda ilk kez cevap verdiğinde (adaptör başlangıcı ve SITL yeniden başlaması dahil) ve **her** `FAULT_*` komutu bittikten sonra (sonucu ne olursa olsun) İHA boşta olunca `SIM_BATT_CAP_AH`, `BATT_AMP_PERVLT`, GPS anahtarı (`SIM_GPS1_ENABLE` ya da `SIM_GPS_DISABLE`) ve RTL irtifasını (`RTL_ALTITUDE`, yoksa `ALT_HOLD_RTL`) `PARAM_REQUEST_READ` ile okur (her biri 2 sn içinde cevap vermezse bilinmiyor sayılır; hiçbir şey yazılmaz, sonuç mesajı üretmez, bekleyen komutlar önce çalışır). Sonuç telemetrinin `simFaults` nesnesi olarak yayınlanır (aşağıdaki tablo). Core bu alanı yalnız `sim` profilinde (`otonom.sim.enabled`) canlı İHA durumuna `simFaults` olarak koyar; test sayfası her arızanın açık/kapalı durumunu arızanın kendi düğmesinde (açıkken `--warn` renkte yanar, basınca o arıza `*_OFF` ile kapanır), harita aktif arızası olan İHA'nın kartında ve satırında `SİM ARIZASI: BOŞALTMA` rozetini gösterir. Arayüzde `FAULT_RESET`'in adı "Tüm arızaları kapat ve bataryayı doldur"dur (komut tipi değişmedi).
- **SITL batarya kontrolü (adaptör davranışı).** MAVLink ile yazılan parametreler EEPROM'a kaydedilir ve SITL yeniden başlasa da kalır. Bu yüzden adaptör her İHA'yı ilk duyduğunda, batarya failsafe kurulumundan sonra `SIM_BATT_CAP_AH` ve `BATT_AMP_PERVLT`'yi okur (değiştirmez). `SIM_BATT_CAP_AH` ≠ 0 ya da `BATT_AMP_PERVLT` ≠ 17 ise uyarı loglanır ("... send FAULT_RESET to fix"). Cevap vermeyen parametre (SITL değil ya da analog akım sensörü yok) kontrol edilmez. Sonuç mesajı üretmez.
- GPS parametresinin adı İHA'ya `PARAM_REQUEST_READ` ile sorulur (ArduPilot 4.6'da `SIM_GPS_DISABLE` yerini `SIM_GPS1_ENABLE`'a bıraktı) ve adaptör çalıştığı sürece İHA başına önbellekte tutulur.

## Uçuş parametreleri ve arazi takibi (`ROUTE`, `MISSION_UPLOAD`)

Her iki komut da şu isteğe bağlı parametreleri alır. Çekirdek bunları `otonom.mission.*` ayarlarından her `ROUTE` / `MISSION_UPLOAD`'a ekler (varsayılan `TERRAIN`, 40, 15); `altFrame`'i ayrıca her `GOTO` ve `LAND`'e de ekler.

| Parametre | Tür | Anlamı |
|---|---|---|
| `altFrame` | `"RELATIVE"` (varsayılan) veya `"TERRAIN"` | `RELATIVE`: yol noktası `alt`'ı eve göre, öğe frame'i `MAV_FRAME_GLOBAL_RELATIVE_ALT` (eski davranış). `TERRAIN`: `alt` noktanın altındaki zeminden yükseklik, öğe frame'i `MAV_FRAME_GLOBAL_TERRAIN_ALT_INT`; otopilotun arazi verisi gerekir. Yalnızca seyrüsefer öğeleri (`NAV_WAYPOINT`, `NAV_LOITER_UNLIM`) etkilenir; home yer tutucu (`MAV_FRAME_GLOBAL`) ve `DO_JUMP` değişmez |
| `altFrame` (`GOTO`) | aynı değerler | `GOTO` da aynı çerçeveyi kullanır: `TERRAIN`'de `MAV_CMD_DO_REPOSITION` `COMMAND_INT` frame'i `MAV_FRAME_GLOBAL_TERRAIN_ALT_INT` olur. Seçim nedeni: ArduPlane kaynağında (commit `dc78bc54b8`) `handle_command_int_do_reposition` konumu `location_from_command_t` ile okur; bu çerçeveyi `ABOVE_TERRAIN`'e çevirir ve GUIDED'e geçerken `terrain_alt` konumu mutlak irtifaya dönüştürmeden `set_guided_WP`'ye verir. Bu yüzden tek noktalı `ROUTE`'a gerek yoktur (SITL'de henüz denenmedi) |
| `altFrame` (`LAND`) | aynı değerler | Yalnızca yaklaşma noktası (`NAV_WAYPOINT`) etkilenir: `TERRAIN`'de frame'i `MAV_FRAME_GLOBAL_TERRAIN_ALT_INT` olur. `DO_LAND_START` ve `NAV_LAND` (alt 0) `MAV_FRAME_GLOBAL_RELATIVE_ALT` kalır. Detail'de irtifa `at 60 m above the terrain` diye yazılır |
| `wpRadius` | sayı, 1..500 (m) | Yüklemeden önce `PARAM_SET` `WP_RADIUS` |
| `l1Period` | sayı, 5..60 (s) | Yüklemeden önce `PARAM_SET` `NAVL1_PERIOD` |

- Parametre ayarları yüklemeden önce, sırayla yapılır ve `PARAM_VALUE` ile doğrulanır. Bir parametre 2 saniye içinde cevap vermezse (bu yazılımda yoksa) ya da başka bir değer dönerse komut başarısız olmaz: adım atlanır, loglanır ve detail'de `NAVL1_PERIOD skipped (no answer)` ya da `WP_RADIUS skipped (is 90)` yazar. Başarılı detail örneği: `WP_RADIUS=40, NAVL1_PERIOD=15, mission of 12 waypoint(s) uploaded with altitudes above the terrain, item 1 current, mode AUTO set`.
- **Arazi takibi kurulumu (adaptör davranışı):** adaptör her İHA'yı ilk duyduğunda bir kez `TERRAIN_ENABLE` ve `TERRAIN_FOLLOW` ayarlar (her biri `PARAM_VALUE` ile doğrulanır, 2 sn'de cevap yoksa atlanır). Değer `ADAPTER_ONBOARD_TERRAIN` ayarına bağlıdır: `true` (varsayılan) ise ikisi de 1, `false` ise ikisi de 0. Otopilotun arazi veritabanını, `TERRAIN_REQUEST`'lere `TERRAIN_DATA` ile cevap veren bir yer istasyonu (ör. MAVProxy) doldurur; adaptör bunu yapmaz. Böyle bir istasyon yokken `TERRAIN_FOLLOW` = 1 olursa otopilot `PreArm: Waiting for terrain data` der ve hiç arm edilemez. Bu yüzden MAVProxy'siz SITL'de `false` kullanılır. O durumda telemetrideki `terrainStatus` `UNAVAILABLE` olur ve çekirdek aşağıdaki geri düşme kuralıyla eve göre irtifa kullanır.
- **RTL otomatik iniş kurulumu (adaptör davranışı):** arazi kurulumundan sonra her İHA'da bir kez `RTL_AUTOLAND` = 3 ayarlanır (`PARAM_VALUE` ile doğrulanır; cevap yoksa ya da değer tutmazsa uyarı loglanır). Gerekçe: `LAND` görevi ve iniş dizili `ROUTE` / `MISSION_UPLOAD` görevleri `DO_LAND_START` içerir ve görev İHA'da kalır. `RTL_AUTOLAND` = 0 iken ArduPlane böyle bir görevle arm etmez (`PreArm: DO_LAND_START set and RTL_AUTOLAND disabled`, `AP_Arming_Plane::mission_checks` yalnızca 0'a bakar), yani sonraki `TAKEOFF` reddedilir. 3 (`OnlyForGoAround`) bu kontrolü geçer ve RTL'yi değiştirmez: `mode_rtl.cpp` yalnızca 1, 2 ve 4'te iniş dizisine geçer, yani RTL modunda İHA evin üstünde tur atar (operatörün RTL'si ve düşük batarya failsafe'i böyledir). İnişi kritik batarya failsafe'i başlatır (`BATT_FS_CRT_ACT` = 2). Önceki değer 1 idi (RTL'de önce eve, sonra iniş dizisi); her görevde iniş dizisi olduğu için 1, her RTL'yi inişe çevirirdi. Sonra pil arıza güvenliği kurulumu gelir. Kurulumlar sürerken o İHA'nın komutları sırada bekler.
- Adaptör arazi verisinin durumunu (telemetri `terrain.terrainStatus`) değiştikçe loglar: `PENDING` ve 10 saniyedir süren `UNAVAILABLE` uyarıdır.
- **Arazi verisi yoksa geri düşme (çekirdek davranışı):** `otonom.mission.altitude-frame=TERRAIN` iken çekirdek `GOTO`, `ROUTE`, `MISSION_UPLOAD` ve `LAND`'i gönderirken İHA'nın son telemetrisine bakar: `terrain.terrainStatus` `OK` ise `altFrame` `TERRAIN`'dir; `PENDING`, `UNAVAILABLE`, `null` ya da `terrain` nesnesi hiç yoksa o komut için `altFrame` `RELATIVE` gönderilir (irtifalar sayı olarak değişmez, eve göre yorumlanır). Böyle bir komutun REST/WebSocket kaydında (`CommandDto`) `note` alanı `"Arazi verisi yok, kalkışa göre irtifa kullanıldı"` olur; not komutun sonucuyla birlikte kalır ve arayüz bildiriminde gösterilir. Ayar `RELATIVE` ise her zaman `RELATIVE` gider ve not eklenmez. `note` yalnızca çekirdeğin REST/WebSocket çıktısındadır, adaptöre giden mesajda yoktur. `GET /api/missions/settings` ayarı döndürür; görev editörü seçili İHA'nın arazi durumuna göre aynı kuralla "yerden" ya da "kalkışa göre, arazi verisi yok" gösterir.

## Yasak bölgeleri dolaşan rota (`ROUTE`)

Çekirdek bir `GOTO`'yu göndermeden hemen önce yasak bölgelere göre planlar (`RoutePlanner`): İHA'nın konumundan hedefe uzanan doğru parçasının `otonom.route.corridor-m` (varsayılan 10 km, geography üzerinde `ST_DWithin`) yakınındaki etkin bölgeler, hedef ne kadar uzak olursa olsun, `otonom.route.clearance-m` (varsayılan 150 m) genişletilir. Düz çizgi hiçbirine değmiyorsa `GOTO` olduğu gibi gider; değiyorsa yerine bölgeleri dolaşan bir `ROUTE` gönderilir (ara noktalar ve hedef, hepsi `GOTO`'nun `alt` değeriyle).

```json
{
  "schemaVersion": 1,
  "commandId": "5d2e7a1b-3c4f-4a5b-8c6d-7e8f9a0b1c2d",
  "droneId": 3,
  "type": "ROUTE",
  "params": {"waypoints": [[38.6102, 39.2851, 120], [38.6131, 39.2990, 120], [38.6063, 39.2914, 120]]},
  "issuedAt": "2026-11-09T12:00:00.000Z"
}
```

- Görev, mission protokolüyle `mission_type` = `MAV_MISSION_TYPE_MISSION` (0) olarak yüklenir (`MISSION_COUNT`, otopilotun her `MISSION_REQUEST_INT` / `MISSION_REQUEST` isteğine bir `MISSION_ITEM_INT`, sonunda `MISSION_ACK`). `waypoints` n nokta ise görev n + 1 öğedir (`landing` varsa ardından 4 öğelik iniş dizisi, bkz. "İniş dizisi"):
  - seq 0: ArduPilot'un home yeri için yer tutucu, `MAV_CMD_NAV_WAYPOINT`, frame `MAV_FRAME_GLOBAL`, İHA'nın son `GLOBAL_POSITION_INT` konumu ve MSL irtifası (bilinmiyorsa ilk nokta, irtifa 0). Otopilot kendi home'unu korur.
  - seq 1..n-1: ara noktalar, `MAV_CMD_NAV_WAYPOINT`, frame `MAV_FRAME_GLOBAL_RELATIVE_ALT`.
  - seq n: hedef, `MAV_CMD_NAV_LOITER_UNLIM`, frame `MAV_FRAME_GLOBAL_RELATIVE_ALT`; uçak görevi bitirmek yerine hedefte daire çizer.
  - Bütün öğelerde current = 0, autocontinue = 1, param1-4 = 0 (otopilotun varsayılan kabul ve loiter yarıçapları); x/y = lat/lon * 10^7.
- `MISSION_ACK` kabul değilse `REJECTED` ve mod değiştirilmez. Kabulse `MISSION_SET_CURRENT` seq = 1 gönderilir ve seq = 1 bildiren `MISSION_CURRENT` beklenir, ardından mod AUTO istenir.
- Her öğe isteği, `MISSION_ACK`, `MISSION_CURRENT` ve mod `COMMAND_ACK` ayrı ayrı 5 saniye içinde gelmelidir; gelmezse `TIMEOUT`.
- **`ROUTE`, İHA'daki önceki görevin yerine geçer.** O görev silinir; sonradan `RESUME_MISSION` bu rotayı (hedefte bekleme dahil) uçar, eski görevi değil.
- Fence öğeleri (`mission_type` = 1) ayrı bir listedir; `ROUTE` onlara dokunmaz.

## Planlanmış görev (`MISSION_UPLOAD`)

Çekirdek, haritada planlanan bir görevi İHA'ya atarken (`POST /api/missions/{id}/assign`) ve aşağıdaki durumda `RESUME_MISSION` yerine gönderir. "İHA yerde" kontrolü `ROUTE` gibi uygulanır.

Komut öncesi çakışma uyarısındaki "+30 m irtifayla gönder" (`docs/design/carpisma-uyarisi.md`, bölüm 3.7) mesajın biçimini değiştirmez: core yalnız bu gönderimde `waypoints`'in her `alt`'ını 30 m yükseltir (en çok 500 m'ye; GOTO'da `alt` aynı şekilde). Adaptör için sıradan bir `GOTO` / `MISSION_UPLOAD`'dur; kayıtlı görev değişmez, sonraki bir `RESUME_MISSION` yüklemesi kayıtlı irtifaları kullanır.

```json
{
  "schemaVersion": 1,
  "commandId": "7b3c9d2e-1f4a-4c5b-9d6e-8f7a6b5c4d3e",
  "droneId": 3,
  "type": "MISSION_UPLOAD",
  "params": {"waypoints": [[38.6125, 39.2915, 100], [38.6110, 39.2974, 100], [38.6140, 39.2974, 120]], "loop": true, "startSeq": 1},
  "issuedAt": "2026-11-09T12:00:00.000Z"
}
```

- Yükleme, öğe istekleri, `MISSION_ACK` ve zaman aşımları `ROUTE` ile aynıdır. `waypoints` n nokta ise:
  - seq 0: home yer tutucu (`ROUTE` gibi).
  - `loop` = `false`: seq 1..n-1 `MAV_CMD_NAV_WAYPOINT`, seq n `MAV_CMD_NAV_LOITER_UNLIM` (son noktada daire çizer); görev n + 1 öğedir.
  - `loop` = `true`: seq 1..n `MAV_CMD_NAV_WAYPOINT`, seq n + 1 `MAV_CMD_DO_JUMP`, frame `MAV_FRAME_MISSION`, param1 = 1 (hedef öğe), param2 = -1 (sonsuz tekrar), x/y/z = 0; görev n + 2 öğedir. `landing` varsa iki durumda da sona 4 öğelik iniş dizisi eklenir (bkz. "İniş dizisi").
  - Bütün öğelerde current = 0, autocontinue = 1; nokta öğelerinde param1-4 = 0.
- `MISSION_ACK` kabulse `MISSION_SET_CURRENT` seq = `startSeq` gönderilir ve seq = `startSeq` bildiren `MISSION_CURRENT` beklenir, ardından mod AUTO istenir. Detail: `looped mission of 3 waypoint(s) uploaded, item 1 current, mode AUTO set`.
- `startSeq` görev öğesi numarasıdır: 1 ilk nokta, k k'inci nokta.
- **`RESUME_MISSION` (çekirdek davranışı):** İHA'ya atanmış bir görev varsa ve İHA'daki görev o değilse (o İHA'nın en yeni `MISSION_UPLOAD`/`ROUTE`/`GOTO`/`TAKEOFF` komutu bir `ROUTE`, `GOTO` ya da `TAKEOFF`, veya `PENDING`/`ACCEPTED` olmayan bir `MISSION_UPLOAD` ise), çekirdek `RESUME_MISSION` yerine atanmış görevi `MISSION_UPLOAD` olarak gönderir; `startSeq`, İHA'nın o görevde en son bildirdiği `missionSeq`'tir (bilinmiyorsa 1). Atanmış görev yoksa ya da İHA'da zaten o varsa `RESUME_MISSION` olduğu gibi gider. Bu yeniden yükleme (ve görev editöründen "yeniden yükle") her `MISSION_UPLOAD` gibi iniş dizisini de taşır. `TAKEOFF` eklendi, çünkü adaptör kalkıştan önce iniş dizili görevi siler.
- İniş dizisinin öğeleri görev öğesi sayılmaz: `drone_mission.last_seq`'e yazılmaz, görev ilerlemesine (`missionProgress`) ve tur sayısına girmez. İHA iniş dizisindeyken ilerleme, görevde bıraktığı yerde `STOPPED` olarak (tamamlanmış açık görevde `COMPLETED`) kalır.

## İniş dizisi (`ROUTE`, `MISSION_UPLOAD`)

Kritik bataryada İHA'nın evin üstünde sonsuza kadar tur atmaması için çekirdek her `ROUTE` ve `MISSION_UPLOAD`'a (bir `GOTO`'nun yerine giden `ROUTE` ve `RESUME_MISSION`'ın yerine giden `MISSION_UPLOAD` dahil) `landing` parametresini ekler: home'a bir `LAND`'in parametreleri (`LandingService.planQueue`; home ve yaklaşma noktası `LAND`'deki gibi). Adaptör bunu görevin sonuna bir iniş dizisi olarak ekler. Görev kendiliğinden diziye hiç girmez; diziye otopilotun kritik batarya failsafe'i atlar, yani çekirdek ya da bağlantı olmadan da çalışır.

```json
"params": {"waypoints": [[38.61, 39.28, 120], [38.62, 39.30, 120], [38.6063, 39.2914, 120]],
           "altFrame": "RELATIVE", "wpRadius": 40, "l1Period": 15,
           "landing": {"approach": [38.6017081, 39.2850000, 60], "land": [38.6125000, 39.2850000]}}
```

- Görevin son öğesinden (açık görevde ve `ROUTE`'ta `NAV_LOITER_UNLIM`, döngülü görevde `DO_JUMP`) hemen sonra dört öğe gelir; n nokta için başlangıç öğesi `ROUTE`'ta ve açık `MISSION_UPLOAD`'da n + 1, döngülü `MISSION_UPLOAD`'da n + 2'dir:
  1. `MAV_CMD_DO_LAND_START`, frame `MAV_FRAME_GLOBAL_RELATIVE_ALT`, x/y = home (`land`), alt 0.
  2. `MAV_CMD_NAV_WAYPOINT` home'un üstünde, frame `MAV_FRAME_GLOBAL_RELATIVE_ALT`, alt = RTL irtifası: adaptör yüklemeden hemen önce `PARAM_REQUEST_READ` `RTL_ALTITUDE` (m; eski firmware'de `ALT_HOLD_RTL`, cm) okur; iki ad da cevap vermezse ya da değer negatifse (-1 = mevcut irtifayı koru) 100 m.
  3. `MAV_CMD_NAV_WAYPOINT` yaklaşma noktası (`approach`), frame komutun `altFrame`'i (`LAND`'deki gibi).
  4. `MAV_CMD_NAV_LAND` home'da, frame `MAV_FRAME_GLOBAL_RELATIVE_ALT`, alt 0.
- Detail örneği: `route of 3 waypoint(s) uploaded as the mission, landing sequence at items 4-7 (home at 100 m), item 1 current, mode AUTO set`.
- **Otopilotta nasıl çalışır (ArduPilot kaynağından, commit `dc78bc54b8`, doğrulandı):** `BATT_FS_CRT_ACT` = 2 (Land) iken `Plane::handle_battery_failsafe` (`ArduPlane/events.cpp`), İHA zaten iniş aşamasında değilse `mission.jump_to_landing_sequence(current_loc)` çağırır ve AUTO'ya geçer. `AP_Mission::get_landing_sequence_start` en yakın `DO_LAND_START`'ı seçer (görevde bir tane var); `set_current_cmd` onu current yapar ve `in_landing_sequence` bayrağını `true` yapar, AUTO da sıradaki navigasyon öğesine, yani **önce home'un üstündeki yol noktasına** gider: İHA nerede olursa olsun önce eve döner, sonra yaklaşma noktasına ve iniş noktasına uçar. `is_best_land_sequence` `MIS_OPTIONS`'ta `FAILSAFE_TO_BEST_LANDING` biti yokken (varsayılan) `false` döndürür, yani görev "devam etsin" diye failsafe reddedilmez. Görevde `DO_LAND_START` yoksa ya da AUTO reddedilirse failsafe RTL'ye düşer (evin üstünde tur). Düşük batarya failsafe'i (`BATT_FS_LOW_ACT` = 1) ise RTL'dir; `RTL_AUTOLAND` = 3 iken RTL iniş dizisine geçmez.
- **Home yoksa ya da iniş bacağı yasaksa:** çekirdek home'u bilmiyorsa (`LAND`'deki kural) ya da yaklaşma noktasıyla home arasındaki bacak (iki yönde de uçulur) genişletilmiş bir yasak bölgeye değiyorsa komut `landing` olmadan gider (reddedilmez). İHA'dan home'a giden yol bilinmediği için (failsafe her yerden başlayabilir) denetlenmez; RTL'deki gibidir. Komutun `note`'u "İniş dizisi eklenemedi, batarya bitince İHA evin üstünde tur atabilir: <sebep>" olur (arazi notu varsa ondan sonra, `. ` ile).
- **Geriye uyumluluk:** `landing` isteğe bağlıdır, `schemaVersion` 1 kalır. Eski bir adaptör bilinmeyen anahtarı yok sayar ve görevi eskisi gibi dizisiz yükler. Yeni adaptör `landing` olmayan komutu da eskisi gibi yükler (RTL irtifası okunmaz). Geçersiz `landing` (`landing must be an object with approach and land`, `landing.approach must be [lat, lon, alt]`, `landing.land must be [lat, lon]`, negatif irtifa) `REJECTED` döner.
- **Bilinen sınırlama:** dizi yükleme anındaki home'a ve bölgelere göre planlanır. Görev uçulurken home değişirse (ör. otopilot home'u yeniden ayarlarsa) ya da bölgeler değişirse (yeni yasak bölge, `otonom.landing.*` ayarı) İHA'daki dizi eskir; çekirdek onu kendiliğinden yeniden yüklemez. Yeni bir `ROUTE` / `MISSION_UPLOAD` (ör. görevi yeniden yükle) diziyi tazeler. Kritik bataryada core'un yedek `LAND`'i ise gönderildiği an planlanır.

## Home'a iniş (`LAND`)

Parametreleri çekirdek hesaplar (`LandingService`); istemcinin gönderdiği parametreler kullanılmaz. "İHA yerde" kontrolü `ROUTE` gibi uygulanır.

```json
{
  "schemaVersion": 1,
  "commandId": "8c4d1e2f-3a5b-4c6d-9e7f-1a2b3c4d5e6f",
  "droneId": 3,
  "type": "LAND",
  "params": {"approach": [38.6017081, 39.2850000, 60], "land": [38.6125000, 39.2850000]},
  "issuedAt": "2026-11-09T12:00:00.000Z"
}
```

- **Home**: telemetrinin `home` alanı (otopilotun `HOME_POSITION`'ı; 0, 0 home sayılmaz), o yoksa çekirdeğin İHA'yı o adaptör oturumunda yerde (disarmed ya da göreli irtifa < 10 m) gördüğü ilk konum. İkisi de yoksa 409 "İHA'nın home noktası bilinmiyor".
- **Yaklaşma noktası**: home'dan iniş yönünün (`otonom.landing.heading-deg`, varsayılan 0 = kuzeye doğru iniş, rüzgâr yok varsayımı) tersine `otonom.landing.approach-distance-m` (1200 m) geride, `otonom.landing.approach-alt-m` (60 m) irtifada.
- İHA'nın konumundan yaklaşma noktasına (yaklaşma bacağı) ve yaklaşma noktasından home'a (iniş bacağı) giden doğru parçaları, rota planlamasındaki gibi 150 m payla genişletilmiş etkin yasak bölgelere göre denetlenir; değen bacak 409 (`Landing blocked`, `reason` `APPROACH_BLOCKED` / `LANDING_BLOCKED`, `zones`) ile reddedilir.
- Adaptör görevi `ROUTE` gibi yükler (zaman aşımları aynı): seq 0 home yer tutucu; seq 1 `MAV_CMD_DO_LAND_START` (x/y = home); seq 2 `MAV_CMD_NAV_WAYPOINT` yaklaşma, frame `MAV_FRAME_GLOBAL_RELATIVE_ALT`; seq 3 `MAV_CMD_NAV_LAND` home'da, alt 0. Ardından `MISSION_SET_CURRENT` seq = 1. `DO_LAND_START` bir navigasyon komutu olmadığından ArduPilot hemen yaklaşma noktasını (seq 2) current bildirebilir; `MISSION_CURRENT` 1 veya 2 kabul edilir. Sonra mod AUTO.
- `LAND`, `ROUTE` gibi İHA'daki görevin yerine geçer. Teker koyduktan sonra otopilot kendisi disarm eder (`LAND_DISARMDELAY`); harita, ACCEPTED bir `LAND`'den sonra `armed=false` görünce "İndi" bildirimi gösterir.

## Otopilot bölgeleri (`FENCE_UPLOAD`)

Çekirdek, yasak bölgeleri İHA'nın otopilotuna yükler (onboard geofence); bağlantı kopsa bile otopilot bölgeye girince kendisi `action`'ı uygular. Komutu çekirdeğin `FenceSyncService`'i gönderir; "İHA yerde" kontrolünden muaftır, yerde ve havada gönderilebilir.

```json
{
  "schemaVersion": 1,
  "commandId": "9a1c2e3f-4b5d-4e6f-8a7b-1c2d3e4f5a6b",
  "droneId": 3,
  "type": "FENCE_UPLOAD",
  "params": {
    "version": "3fa2b4c1d9e07a65",
    "action": "RTL",
    "polygons": [[[38.6000, 39.3000], [38.6000, 39.3100], [38.6100, 39.3100], [38.6100, 39.3000]]]
  },
  "issuedAt": "2026-11-09T12:00:00.000Z"
}
```

- `polygons` her biri bir dışlama (exclusion) poligonudur; köşeler `[lat, lon]` sırasıyla, halka açık verilir (son köşe ilkinin tekrarı değildir; tekrar edilmişse adaptör atar).
- Fence listesi MAVLink mission protokolüyle, `mission_type` = `MAV_MISSION_TYPE_FENCE` (1) ile yüklenir: adaptör `MISSION_COUNT` (köşe sayısı) gönderir, otopilot öğeleri tek tek `MISSION_REQUEST_INT` (eski yazılımda `MISSION_REQUEST`) ile ister, adaptör her köşe için bir `MISSION_ITEM_INT` cevaplar: komut `MAV_CMD_NAV_FENCE_POLYGON_VERTEX_EXCLUSION` (5002), frame `MAV_FRAME_GLOBAL`, param1 = o köşenin poligonundaki köşe sayısı, x/y = lat/lon * 10^7. Aynı öğe yeniden istenirse yeniden gönderilir. Otopilot `MISSION_ACK` ile bitirir.
- `polygons` boşsa öğe gönderilmez; fence listesi `MISSION_CLEAR_ALL` (`mission_type` = 1) ile temizlenir, `MISSION_ACK` beklenir ve ardından fence kapatılır: `PARAM_SET` `FENCE_ENABLE` = 0, `PARAM_VALUE` ile doğrulanır. Poligonsuz etkin bir poligon fence'i arm'ı engelleyebileceği için açık bırakılmaz; `FENCE_ACTION` ve `FENCE_TYPE`'a dokunulmaz. Detail: `fence <version>: fence items cleared, FENCE_ENABLE=0`.
- Öğe isteklerinin, `MISSION_ACK`'in ve her `PARAM_VALUE`'nun her biri ayrı ayrı 5 saniye içinde gelmelidir; gelmezse `TIMEOUT`. `MISSION_ACK` `MAV_MISSION_ACCEPTED` değilse `REJECTED` (detail sonucun adını içerir, örneğin `MAV_MISSION_NO_SPACE`) ve parametreler gönderilmez. Otopilot bütün öğeleri istemeden kabul ederse ya da aralık dışı bir öğe isterse `FAILED`.
- `FENCE_TYPE`'ın diğer bitleri (azami irtifa, daire...) korunur.
- `version` adaptörde yalnızca `detail`'e yazılır (`fence 3fa2b4c1d9e07a65: 1 polygon(s) with 4 vertices uploaded, FENCE_ACTION=1, FENCE_TYPE=7, FENCE_ENABLE=1`); çekirdek hangi listenin yüklü olduğunu bununla takip eder.
- Mission protokolünün `mission_type` alanı MAVLink 2 ister; adaptör pymavlink'i MAVLink 2 lehçesiyle yükler (`MAVLINK20=1`).

### İlgili telemetri alanları

Telemetri anlık görüntüsüne, şema sürümü değişmeden (2) aşağıdaki alanlar eklendi. Tüketiciler bilinmeyen alanları yok saydığı için geriye uyumludur.

| Alan | Tür | Kaynak |
|---|---|---|
| `status.fenceBreached` | bool veya `null` | MAVLink `FENCE_STATUS.breach_status` (1 = otopilot şu an bir fence'i ihlal ediyor) |
| `status.fenceBreachCount` | int veya `null` | `FENCE_STATUS.breach_count` (otopilot açıldığından beri ihlal sayısı) |
| `home.lat`, `home.lon`, `home.altMsl` | sayı veya `null` | MAVLink `HOME_POSITION` (`latitude`/`longitude` * 10^-7, `altitude` mm -> m, MSL); adaptör ilk heartbeat'te `MAV_CMD_SET_MESSAGE_INTERVAL` ile 5 saniyede bir ister. `home` nesnesi geriye uyumlu olarak eklendi; `LAND`'in hedefidir |
| `status.missionSeq` | int veya `null` | `MISSION_CURRENT.seq`: otopilotun şu an uçtuğu görev öğesi (0 = home, 1 = ilk nokta); hiç gelmediyse `null`. Aynı şekilde geriye uyumlu olarak eklendi. Adaptör `MISSION_CURRENT`'i (42) ilk heartbeat'te `MAV_CMD_SET_MESSAGE_INTERVAL` ile saniyede bir de ister (genişletilmiş durum akışının hızına bağlı kalmasın diye). Çekirdek, İHA atanmış görevini AUTO'da uçarken bunu değiştikçe `drone_mission.last_seq`'e yazar; canlı durumdaki görev ilerlemesi (`missionProgress`, `missionPhase`, `missionToFirstM`) her mesajın `missionSeq`'inden hesaplanır |
| `status.rtlAltitudeM` | sayı veya `null` | Eve dönüş irtifası, m, home'a göre: adaptörün gördüğü son `RTL_ALTITUDE` (ya da `ALT_HOLD_RTL` / 100) `PARAM_VALUE`'su; kurulumda, her `FAULT_*` komutundan sonra ve başka bir yer istasyonu parametreyi değiştirince güncellenir, bağlantı yeniden açılınca unutulup yeniden okunur. Okunmadıysa ya da negatifse (`-1`: İHA bulunduğu irtifada döner) `null`. SITL'e özgü değildir. Core bunu `telemetry.rtl_altitude_m`'e yazar, komut öncesi çakışma kontrolünde RTL'in hedef irtifası sayar ve canlı durumda yayınlar (3D görünümün RTL halkası); alan yoksa (eski adaptör) `simFaults.rtlAltitudeM` kullanılır. Geriye uyumlu olarak eklendi (şema sürümü 2 kalır) |
| `terrain.terrainHeight`, `terrain.agl` | sayı veya `null` | MAVLink `TERRAIN_REPORT.terrain_height` (m, MSL: İHA'nın altındaki zemin) ve `current_height` (m, zeminden yükseklik), 1 ondalık. `terrainStatus` `OK` değilse ikisi de `null` |
| `terrain.terrainStatus` | `"OK"`, `"PENDING"`, `"UNAVAILABLE"` | `OK`: rapor var ve `pending` = 0. `PENDING`: otopilot hâlâ arazi bloklarını bekliyor (`pending` > 0; bu sırada yükseklikler yer tutucu olabileceği için gönderilmez). `UNAVAILABLE`: hiç `TERRAIN_REPORT` gelmedi ya da gelen raporda `spacing` = 0 ve `pending` = 0 (arazi kapalı ya da veri yok; ArduPilot `TERRAIN_ENABLE` = 0 iken de rapor gönderir, yükseklikleri 0'dır ve gönderilmez). Adaptör `TERRAIN_REPORT`'u (136) ilk heartbeat'te `MAV_CMD_SET_MESSAGE_INTERVAL` ile saniyede bir ister |
| `navigation.xtrackError`, `navigation.wpDist` | sayı veya `null` | MAVLink `NAV_CONTROLLER_OUTPUT.xtrack_error` (m, işaretli: mevcut yol noktasına giden çizgiden sapma) ve `wp_dist` (m). Standart veri akışıyla gelir. `terrain` ve `navigation` nesneleri geriye uyumlu olarak eklendi (şema sürümü 2 kalır) |
| `velocity.vn`, `velocity.ve`, `velocity.vd` | sayı veya `null` | MAVLink `GLOBAL_POSITION_INT.vx/vy/vz` (cm/s -> m/s, 2 ondalık): yere göre hız, yerel NED çerçevesinde kuzey, doğu ve **aşağı** (alçalırken pozitif; `climbRate`'in tersi işaret). `heading` (gövde yönü, yaw) rüzgârdaki yengeç açısını içermez, bu alanlar içerir; core'un İHA'lar arası çarpışma tahmini (`docs/design/carpisma-uyarisi.md`) önce bunları, yoksa `groundSpeed` + `heading` ve `climbRate`'i kullanır. Mesaj gelmediyse `null`. Geriye uyumlu olarak eklendi (şema sürümü 2 kalır; eski adaptörde alanlar yoktur, core `null` okur) |
| `attitude.roll`, `attitude.pitch` | sayı veya `null` | MAVLink `ATTITUDE.roll`/`pitch` (radyan -> derece, 1 ondalık; roll sağ kanat aşağıdayken, pitch burun yukarıdayken pozitif). Standart veri akışıyla gelir; hiç gelmediyse ya da NaN ise `null`. `attitude` nesnesi geriye uyumlu olarak eklendi (şema sürümü 2 kalır); arayüzdeki yapay ufuk içindir |
| `gps.lat`, `gps.lon`, `gps.altMsl`, `gps.groundSpeed`, `gps.hdop` | sayı veya `null` | MAVLink `GPS_RAW_INT`: alıcının kendi konumu (`lat`/`lon` * 10^-7, `alt` mm -> m MSL), yer hızı (`vel` cm/s -> m/s; 65535 = bilinmiyor) ve `eph` / 100 (HDOP, 2 ondalık; 65535 = bilinmiyor). Konum, irtifa ve hız yalnızca `fixType` >= 3 iken gönderilir. `position.*` EKF'in birleşik tahminidir; GPS sahteciliği tespiti (`docs/design/gps-sahteciligi.md`) ikisini karşılaştırır. Geriye uyumlu olarak eklendi (şema sürümü 2 kalır; eski adaptörde `gps` yalnızca `fixType` ve `satellites` taşır) |
| `ekf.flags`, `ekf.velocityVariance`, `ekf.posHorizVariance`, `ekf.posVertVariance` | int / sayı veya `null` | MAVLink `EKF_STATUS_REPORT`: `flags` (`EKF_STATUS_FLAGS`; bit 15 = 32768 `EKF_GPS_GLITCHING`, EKF GPS'i reddediyor) ve test oranları (1 = kabul sınırı, 3 ondalık; NaN -> `null`). Adaptör ilk heartbeat'te `MAV_CMD_SET_MESSAGE_INTERVAL` ile 0,5 saniyede bir ister. Hiç gelmediyse `ekf` `null`. Geriye uyumlu olarak eklendi |
| `wind.speed`, `wind.direction` | sayı veya `null` | MAVLink `WIND` (ArduPilot): otopilotun rüzgâr tahmini (m/s; derece, rüzgârın geldiği yön). Saniyede bir istenir. Hiç gelmediyse `wind` `null`. Geriye uyumlu olarak eklendi |
| `simFaults` | nesne veya `null` | SITL'de açık arıza enjeksiyonları, adaptörün SITL parametrelerinden okuduğu gerçek değerler (bkz. "Arıza durumu"): `batteryDrain` (`BATT_AMP_PERVLT` ≠ 17), `batteryDrainFactor` (`BATT_AMP_PERVLT` / 17), `batteryCapacityLimited` (`SIM_BATT_CAP_AH` ≠ 0), `batteryCapacityAh`, `gpsLoss` (`SIM_GPS1_ENABLE` = 0 ya da `SIM_GPS_DISABLE` = 1), `lowRtlAltitude` (0 ≤ RTL irtifası ≤ 20 m), `rtlAltitudeM` (m; hangi parametreden okunduysa, `ALT_HOLD_RTL` 100'e bölünür), `gpsSpoofing` (`SIM_GPS1_GLTV_*`, `SIM_GPS1_GLTCH_*` ya da `SIM_GPS_GLITCH_*` eksenlerinden biri ≠ 0; sonradan eklendi, eski adaptörde yoktur). Parametresi cevap vermeyen alan `null`; hiçbiri okunamadıysa (SITL değil, henüz okunmadı) nesnenin tamamı `null`. Geriye uyumlu olarak eklendi (şema sürümü 2 kalır) |

- ArduPilot `FENCE_STATUS`'u yalnızca fence etkinken gönderir; hiç gelmediyse iki alan da `null`'dır. Adaptör ilk heartbeat'te veri akışının yanında `MAV_CMD_SET_MESSAGE_INTERVAL` ile `FENCE_STATUS`'u (162) saniyede bir ister.
- Çekirdek `fenceBreached = true` için `FENCE_BREACH` (CRITICAL) alarmı açar: "Otopilot yasak bölge koruması devreye girdi".

## Sonuç mesajı

```json
{
  "schemaVersion": 1,
  "commandId": "3f2b8c1e-7d4a-4b6e-9f10-2a3b4c5d6e7f",
  "droneId": 3,
  "status": "ACCEPTED",
  "detail": "repositioning to 38.6063000, 39.2914000 at 120 m",
  "completedAt": "2026-11-05T12:00:00.412Z"
}
```

| `status` | Anlamı |
|---|---|
| `ACCEPTED` | İHA komutu onayladı (`COMMAND_ACK` ACCEPTED ya da `PARAM_VALUE` istenen değer) veya komut adaptörde uygulandı (`FAULT_LINK_DROP`) |
| `REJECTED` | Geçersiz mesaj (şema, tanımsız tip, eksik veya aralık dışı parametre), bilinmeyen İHA ya da İHA'nın reddettiği komut (`COMMAND_ACK` ACCEPTED dışında) |
| `FAILED` | Komut uygulanamadı: MAVLink bağlantısı koptu ya da parametre istenen değeri almadı |
| `EXPIRED` | `issuedAt` uygulama anında 10 saniyeden eski; komut İHA'ya gönderilmedi |
| `TIMEOUT` | Beklenen cevap (`COMMAND_ACK` / `PARAM_VALUE` / görev ya da fence öğe isteği / `MISSION_ACK` / `MISSION_CURRENT` / `TAKEOFF`'ın görev okumasındaki `MISSION_COUNT` ve `MISSION_ITEM_INT`) 5 saniye içinde gelmedi. Birden çok adımlı komutlarda (`TAKEOFF`, `ROUTE`, `FENCE_UPLOAD`, `FAULT_LOW_ALTITUDE`, `FAULT_RESET`) süre her adım (ve her öğe) için ayrı işler |

- `detail` insan için kısa bir açıklamadır; içeriğine göre karar verilmemelidir.
- **Türkçe gösterim (çekirdek davranışı):** adaptörün ve çekirdeğin `detail`'leri İngilizcedir ve değişmeden saklanır. Çekirdeğin REST/WebSocket kaydı (`CommandDto`) geriye uyumlu olarak eklenen `detailText` alanında aynı metnin Türkçesini verir (`CommandDetailTranslator`): `detail` `; ` ile parçalara ayrılır, bilinen her parça çevrilip sonuna aslı parantez içinde (en fazla 80 karakter, uzunsa `…` ile kısaltılmış) eklenir, bilinmeyen parça olduğu gibi kalır; parçalar yine `; ` ile birleştirilir. Örnek: `PreArm: Waiting for Terrain data` -> `Arazi verisi bekleniyor (PreArm: Waiting for Terrain data)`. `MAV_RESULT` adları (`ACCEPTED` kabul edildi, `TEMPORARILY_REJECTED` geçici olarak reddedildi, `DENIED` reddedildi, `UNSUPPORTED` desteklenmiyor, `FAILED` başarısız, `IN_PROGRESS` sürüyor, `CANCELLED` iptal edildi) ve ArduPilot'un sık `PreArm:` mesajları (GPS, EKF/AHRS, arazi, fence, batarya, hava hızı, pusula, gaz, görev, kayıt) çevrilir. `detail` `null` ise `detailText` de `null`'dır. Arayüz bildirimleri, görev başlatma durumları (`MissionLaunchDto.reason`), fence hatası (`FenceStatusDto.lastError`) ve test sayfası bu metni gösterir.
- `commandId` geçerli bir UUID değilse sonuçta `null` olur. `droneId` okunamayan mesajlara sonuç gönderilemez (routing key yoktur); adaptör bunları yalnızca loglar.
- `completedAt` adaptörün saatine göre UTC'dir.

## Teslim garantisi

- Komutlar **en fazla bir kez** (at-most-once) uygulanır: adaptör mesajı alır almaz ack eder, sonra uygular. Adaptör tam bu arada çökerse komut uygulanmaz ve sonucu gelmez; çekirdek bunu kendi zaman aşımıyla (`otonom.command.result-timeout`, 12 sn) ele alır.
- Kuyrukta 10 saniyeden uzun bekleyen komutu RabbitMQ siler (`x-message-ttl`); adaptöre ulaşan komut da 10 saniyeden eskiyse `EXPIRED` olur. Böylece bağlantı kesintisinden sonra eski komutlar uygulanmaz.
- Bir İHA'nın komutları sırayla, birer birer uygulanır; farklı İHA'ların komutları paralel ilerler.
- Sonuçlar publisher confirms ile gönderilir. RabbitMQ'ya ulaşılamazken sonuçlar bellekte en fazla 1000 adet bekler; taşarsa en eskisi atılır.
