# Operasyon yayını sözleşmesi, sürüm 1

Core'un operasyon değişikliklerini ve operasyon günlüğüne eklenen olayları arayüze ilettiği WebSocket sözleşmesi. Uygulayan taraf: `core` (`operation` paketi, `OperationBroadcaster`).

## Bağlantı

| Öğe | Değer |
|---|---|
| Protokol | WebSocket üzerinden STOMP |
| Uç nokta | `/ws` |
| Kanal | `/topic/operations` |
| Yetki | Bağlantı giriş yapılmış oturumla (çerez) kurulur ve `CONNECT` çerçevesi `X-XSRF-TOKEN` başlığını (`XSRF-TOKEN` çerezinin değeri) taşır. Her rol abone olabilir; istemci hiçbir kanala mesaj gönderemez. Oturum bitince core bağlantıyı kapatır. Sonradan eklendi (`docs/design/yetkilendirme.md`) |

Her mesaj, ilgili değişiklik veritabanına kaydedildikten sonra gönderilir. Mesajlar JSON'dır ve tek alanlarıyla ayırt edilir. İstemci tanımadığı alanı ve mesajı yok saymalıdır; sonradan alan ya da mesaj türü eklenebilir.

| Alan | Ne zaman | İçerik |
|---|---|---|
| `operation` | Operasyon oluşturulunca, düzenlenince, durumu değişince, İHA eklenince ya da çıkarılınca | Operasyonun yeni hali; `GET /api/operations/{id}` ile aynı |
| `deletedId` | Operasyon silinince | Silinen operasyonun kimliği |
| `event` | Günlüğe olay eklenince | Olay; `GET /api/operations/{id}/events` ile aynı |

Bir değişikliğin `operation` mesajı, onu anlatan `event` mesajından önce gelir.

Kanal geçmişi tekrarlamaz: bağlanan (ya da yeniden bağlanan) istemci önce abone olur, sonra güncel durumu REST ile okur; aynı olayı iki kez alırsa `id` ile ayıklar. Bir görev silinince onu uçan İHA'ların `missionId` alanı boşalır; bunun için bu kanala mesaj gönderilmez, değişiklik `/topic/missions` ile izlenir.

## `operation`

```json
{
  "operation": {
    "id": 1,
    "name": "Şafak",
    "objective": "Kuzey hattının gözetlenmesi",
    "status": "ACTIVE",
    "startedAt": "2026-12-21T09:00:00Z",
    "endedAt": null,
    "createdAt": "2026-12-21T08:00:00Z",
    "updatedAt": "2026-12-21T09:00:00Z",
    "drones": [
      {"droneId": 1, "missionId": 3, "joinedAt": "2026-12-21T08:05:00Z"}
    ]
  }
}
```

`status`: `PLANNED`, `ONAY_BEKLIYOR`, `ONAYLANDI`, `ACTIVE`, `PAUSED`, `COMPLETED`, `ABORTED`.

**Sonradan eklendi** (sürüm 1'de kalır; bkz. `docs/design/saatli-operasyon.md`): `ONAY_BEKLIYOR` ve `ONAYLANDI` durumları (istemci bilmediği durumu olduğu gibi göstermeli) ve iki alan:

```json
"schedule": {"plannedStartAt": "2026-12-28T06:00:00Z", "startDeadlineAt": "2026-12-28T06:15:00Z", "autoStart": false,
             "state": "BLOCKED", "preflightFailures": ["IHA-2: çevrimdışı"], "preflightAt": "2026-12-28T06:00:01Z"},
"approval": {"submittedAt": "…", "submittedBy": "Ali", "approvedAt": "…", "approvedBy": "Ayşe",
             "rejectedAt": null, "rejectedBy": null, "rejectionReason": null}
```

Onaydaki ya da onaylı operasyonun görevi değişirse operasyon `PLANNED` olur; `approval.rejectedAt` dolu, `rejectedBy` `null`, `rejectionReason` "Görev değişti, onay düştü"dür ve günlüğe `WARN` seviyesinde `NOTE` yazılır.

`schedule.state`: `WAITING`, `READY`, `BLOCKED`, `MISSED` ya da `null`; her değişikliği bir `operation` mesajıdır.

## `deletedId`

```json
{"deletedId": 1}
```

## `event`

```json
{
  "event": {
    "id": 42,
    "operationId": 1,
    "at": "2026-12-21T09:14:32.120Z",
    "type": "COMMAND_RESULT",
    "severity": "INFO",
    "droneId": 2,
    "droneLabel": "IHA-2",
    "refId": "3f2b8c1e-7d4a-4b6e-9f10-2a3b4c5d6e7f",
    "summary": "IHA-2: Eve dön kabul edildi",
    "actor": null
  }
}
```

| Alan | Tür | Açıklama |
|---|---|---|
| `id` | int | Olayın kimliği |
| `operationId` | int | Günlüğüne yazıldığı operasyon |
| `at` | ISO 8601 | Core'un olayı kaydettiği an (core'un saati) |
| `type` | metin | Aşağıdaki tiplerden biri |
| `severity` | metin | `INFO`, `WARN` ya da `ERROR`; aşağıdaki tabloya bakın. Sonradan eklendi |
| `droneId` | int, `null` olabilir | İHA; olay operasyonun bütünüyle ilgiliyse `null` |
| `droneLabel` | metin, `null` olabilir | İHA'nın arayüzdeki adı (`IHA-2`); `droneId` `null` ise `null`. Sonradan eklendi |
| `refId` | metin, `null` olabilir | Komutun UUID'si ya da alarmın kimliği |
| `summary` | metin | Operatöre gösterilen tek satır Türkçe açıklama; metni ayrıştırmayın, değişebilir. İHA'nın adı geriye uyum için metinde de geçer |
| `actor` | metin, `null` olabilir | Olayı yapan kullanıcının adı. Core'un kendi yaptığı olayda (alarm, otomatik eylem, saatli otomatik başlatma), `COMMAND_RESULT` olayında (komutu veren `COMMAND` olayındadır) ve eski kayıtlarda `null`. Sonradan eklendi; onay adımlarının adı artık `summary` içinde geçmez |

| `severity` | Ne zaman |
|---|---|
| `ERROR` | `COMMAND_RESULT`: komut reddedildi, başarısız oldu, süresi doldu ya da zaman aşımına uğradı; operasyon değişikliğinde İHA'nın komutu reddedildi |
| `WARN` | `COMMAND_RESULT`: operasyon değişikliğinde İHA'nın komutu ertelendi ya da İHA atlandı |
| `INFO` | Diğer bütün olaylar (alarmlar dahil; alarmın seviyesi `/topic/alarms` ile izlenir) |

**Geriye uyum.** `severity` ve `droneLabel` sürüm 1'e sonradan eklendi; sürüm numarası değişmedi. Eski istemci bu alanları yok sayar. Alanlar eklenmeden önce yazılmış olaylar `INFO` döner; istemci bilinmeyen ya da eksik `severity` değerini `INFO` saymalıdır.

| `type` | Anlamı | `refId` |
|---|---|---|
| `STATUS_CHANGED` | Operasyon onaya gönderildi, onaylandı, reddedildi, başlatıldı, duraklatıldı, devam ettirildi, tamamlandı ya da iptal edildi | `null` |
| `DRONE_JOINED`, `DRONE_LEFT` | İHA eklendi, çıkarıldı | `null` |
| `COMMAND` | İHA'ya komut verildi (operasyon, operatör ya da core tarafından) | Komut |
| `COMMAND_RESULT` | Komutun sonucu: kabul, ret, başarısız, süresi doldu ya da zaman aşımı. Zaman aşımından sonra gelen geç sonuç ikinci bir olaydır | Komut |
| `COMMAND_RESULT` | Operasyon değişikliğinde İHA'ya komut gönderilmedi: atlandı, reddedildi ya da ertelendi | `null` |
| `ALARM` | Alarm oluştu, kritik seviyeye yükseldi, onaylandı ya da kapandı | Alarm |
| `NOTE` | Not; core yeniden başlayınca süren operasyonlara "Sunucu yeniden başladı" yazılır; saatli operasyonun uçuş öncesi kontrol sonucu ve "zamanı geçti" bilgisi (geçmeyen kontrol `WARN`) | `null` |

**Sistemin bakım komutları.** Core'un kendiliğinden ve tekrar tekrar gönderdiği komutlar (otopilot bölgelerini güncel tutan `FENCE_UPLOAD`; REST/WebSocket kaydında `issuedBy` = `"SYSTEM"`) günlüğe yazılmaz: ne `COMMAND` ne de kabul edilen sonucu. Yalnızca başarısız olurlarsa (reddedildi, başarısız, süresi doldu, zaman aşımı) İHA'nın süren operasyonuna `ERROR` önem derecesiyle `COMMAND_RESULT` yazılır. Operatörün ve operasyonun verdiği komutlar (operatörün REST'le gönderdiği `FENCE_UPLOAD` dahil; `issuedBy` kullanıcının adıdır) eskisi gibi yazılır. Bu kural mesaj biçimini değiştirmez; yalnızca daha az olay yazılır.

**İki İHA'lık alarmlar (`COLLISION_RISK`, çarpışma riski).** Bu alarm bir İHA çiftine aittir (alarmda `droneId` küçük kimlik, `peerDroneId` büyük kimlik; bkz. `docs/design/carpisma-uyarisi.md`). Olay her iki İHA'nın süren operasyonuna yazılır; iki İHA aynı operasyondaysa tek satır yazılır (`droneId` küçük kimliktir), farklı operasyonlardaysa her operasyona o operasyondaki İHA'nın kimliğiyle birer satır. `summary` iki İHA'yı birlikte anar: "IHA-1 ↔ IHA-2: Çarpışma riski oluştu: …" (alarm doğrudan kritik açıldıysa "… oluştu (kritik): …"; sonradan eklendi), "IHA-1 ↔ IHA-2: Çarpışma riski kritik: …" (kritik seviyeye çıkış alarm başına bir kez), "IHA-1 ↔ IHA-2: Alarm onaylandı: …", "IHA-1 ↔ IHA-2: Alarm kapandı (en yakın 41 m / 4 m): …" (alarm boyunca ulaşılan en küçük yatay mesafe ve o anki dikey mesafe; bilinmiyorsa parantez yazılmaz). Mesaj biçimi değişmez; yalnızca yeni `summary` metinleri eklenir.

Hangi olayın hangi operasyona yazıldığı `docs/design/operasyon-katmani.md` bölüm 3'tedir. Günlük en iyi çaba ile tutulur: yazılamayan olay loglanır ve kaybolur, komut ve alarm akışı bundan etkilenmez.

## Günlüğü okuma

`GET /api/operations/{id}/events?limit=200`: olay nesnelerinin listesi, yeniden eskiye. `limit` 1 ile 1000 arasındadır, verilmezse 200; dışındaki değer 400, bilinmeyen operasyon 404 döner (`ProblemDetail`).
