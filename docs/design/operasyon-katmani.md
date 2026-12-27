# Operasyon Katmanı — Tasarım Belgesi

Durum: Uygulandı (kararlar bölüm 9'da). Onay akışı, planlanan zaman ve rapor sonradan eklendi: [saatli-operasyon.md](saatli-operasyon.md). Tekrar: [3d-gorunum.md](3d-gorunum.md). Roller: [yetkilendirme.md](yetkilendirme.md).

## 1. Amaç

Bu katmandan önce İHA'lar **tek tek** yönetiliyordu: her İHA'ya ayrı görev atanıyor, ayrı başlatılıyor, olaylar İHA bazında görülüyordu. Operasyon katmanı, birden fazla İHA'yı, görevlerini ve olaylarını **tek bir isim ve yaşam döngüsü altında** topluyor:

- "Şafak" operasyonu: IHA-1 görev A, IHA-2 görev B, IHA-3 yedek.
- Tek tuşla başlat, duraklat, devam ettir, bitir, iptal et.
- Operasyon boyunca olan her şeyin (komutlar, alarmlar, durum değişiklikleri) zaman sıralı günlüğü.
- Üst şeritte aktif operasyon adı ve geçen süre: `ŞAFAK · T+00:14:32` (DESIGN.md bölüm 5'te zaten tanımlı).

Operasyon katmanı **güvenlik kurallarını atlamaz**: her komut yine `CommandService` üzerinden gider, `CommandRules` ve uçuş aşaması kontrolleri aynen geçerlidir.

## 2. Başlangıç durumu

Tasarım yazılırken (2026-12-21):

- `mission` tablosu: adlandırılmış yol noktası listeleri (ör. "Şafak Operasyonu"). İHA kartındaki "... Operasyonu · Durduruldu" metni **görevin adından** geliyordu; gerçek bir operasyon kavramı yoktu.
- `drone_mission`: her İHA'ya en son atanan görev.
- `MissionLaunchService`: tek İHA için tek tuşla başlatma (VALIDATING → TAKING_OFF → UPLOADING → RUNNING / FAILED). Operasyon başlatma bunu **yeniden kullanır**.
- Bölgeler (`geofence`), alarmlar ve komutlar operasyondan bağımsız.

## 3. Alan modeli

### Operation
| Alan | Tür | Açıklama |
| --- | --- | --- |
| id | bigint | |
| name | text | Ör. "Şafak" |
| objective | text, boş olabilir | Kısa amaç açıklaması |
| status | enum | PLANNED, ONAY_BEKLIYOR, ONAYLANDI, ACTIVE, PAUSED, COMPLETED, ABORTED |
| started_at, ended_at | timestamptz, boş olabilir | T+ süresi `started_at`'tan hesaplanır |
| created_at, updated_at | timestamptz | |
| planlanan zaman, onay kaydı | V16 | Planlanan başlangıç, otomatik başlatma, uçuş öncesi kontrol durumu; gönderen, onaylayan, reddeden ve sebep ([saatli-operasyon.md](saatli-operasyon.md)) |

### OperationDrone (operasyona katılan İHA'lar)
| Alan | Açıklama |
| --- | --- |
| operation_id, drone_id | Birlikte birincil anahtar |
| mission_id, boş olabilir | Bu İHA'nın uçacağı görev; boşsa İHA operasyonda ama görevsiz (yedek) |
| joined_at | |

### OperationEvent (olay günlüğü)
| Alan | Açıklama |
| --- | --- |
| id, operation_id, at | |
| type | STATUS_CHANGED, DRONE_JOINED, DRONE_LEFT, COMMAND, COMMAND_RESULT, ALARM, NOTE |
| drone_id, boş olabilir | |
| ref_id, boş olabilir | Komut UUID'si veya alarm id'si |
| summary | Tek satır Türkçe açıklama (ör. "IHA-2: Eve dön kabul edildi") |
| severity | INFO, WARN, ERROR (V12) |
| actor, boş olabilir | Olayı yapan kullanıcı; core'un kendi olayında `null` (V17) |

**Hangi olay hangi operasyona yazılır:**
- Operasyonun kendi gönderdiği komut o operasyona yazılır; operasyon o anda bitmiş olsa bile (iptal ve tamamlamadaki RTL'ler, ertelenenler dahil).
- Komutun sonucu, komutun yazıldığı operasyona yazılır; operasyon bu arada bitmiş olsa bile.
- Diğer komutlar ve alarmlar, İHA'nın ACTIVE ya da PAUSED operasyonuna yazılır; yoksa yazılmaz.
- Core'un kendi bakım komutları (`CommandService.issueBySystem`, `issuedBy` = `SYSTEM`; şimdilik `FenceSyncService`'in `FENCE_UPLOAD`'u) yazılmaz; yalnızca başarısız sonuçları İHA'nın süren operasyonuna `ERROR` olarak yazılır. Canlı denemede dakikada bir gelen bölge yüklemeleri günlüğü dolduruyordu.

**Ne yazılmaz:** telemetri; bir alarmın mesajına eklenen notlar ve UYARI'ya düşmesi. Bir alarm için oluşma, KRİTİK'e yükselme, onay ve kapanma birer olaydır; seviyesi inip çıkan alarmın yükselmesi bir kez yazılır. Komut gönderilmeyen İHA'lar (`SKIPPED`, `REJECTED`, `DEFERRED`) sebepleriyle, `refId`'siz `COMMAND_RESULT` olarak yazılır.

## 4. Durum yaşam döngüsü

```
PLANNED ──submit──▶ ONAY_BEKLIYOR ──approve──▶ ONAYLANDI ──start──▶ ACTIVE ──pause──▶ PAUSED
 │  ▲                     │                        │                 │ ◀──resume──────┘
 │  └──reject (sebep)─────┴──reject (onayı geri al)┘                 │
delete                                                complete / abort (ACTIVE veya PAUSED'dan)
                                                                     ▼
                                                COMPLETED  /  ABORTED   (son durumlar, değişmez)
```

| Geçiş | İHA'lara gönderilen | Not |
| --- | --- | --- |
| submit, approve, reject | Hiçbir şey | Yalnız durum değişir. Gönderen kendi operasyonunu onaylayamaz; reject onaylanmış operasyonda onayı geri alır. |
| start (yalnız ONAYLANDI'dan) | Görevi olan her İHA için `MissionLaunchService.launch` | Yerdekiler kalkar, havadakiler görevi alır. Bir İHA'nın başarısızlığı diğerlerini durdurmaz, günlüğe yazılır. |
| pause | Önce süren görev başlatması iptal edilir, sonra havadaki her İHA'ya LOITER | İptal edilen başlatma FAILED olur (sebep "Operasyon duraklatıldı") ve sonradan görev yüklemez. |
| resume | Havadaki her İHA'ya RESUME_MISSION | Operasyondaki görevi henüz başlatılmamış ya da üzerinde başka görev olan İHA için `MissionLaunchService.launch`. Görevi olmayan yedek İHA atlanır. |
| complete | Varsayılan: hiçbir şey (bkz. karar 2) | `{"returnHome": true}` ile süren başlatma iptal edilir ve havadaki her İHA'ya RTL gider. |
| abort | Önce süren görev başlatması iptal edilir, sonra havadaki her İHA'ya RTL | Başlatmanın sebebi "Operasyon iptal edildi". |

**Atlanan İHA'lar.** pause, resume, complete ve abort; yerdeki, iniş yapan ve eve dönen İHA'ya komut göndermez. Eve dönen İHA'ya LOITER ya da RESUME_MISSION, kritik bataryada otopilotun batarya korumasının başlattığı dönüşü ya da iniş dizisini bozardı; bunlar yeniden başlatılmaz. Batarya korumasının atladığı iniş dizisini uçan İHA `LANDING` sayılır, duraklat/devam ona da komut göndermez.

**Geri alınamayan komutlar.** Başlatma iptal edildiğinde son komutu İHA'ya gitmiş olabilir. `OperationFollowUpService` bu durumda operasyonun komutunu sonra gönderir:
- `MISSION_UPLOAD` yoldaysa: yükleme bitince LOITER (pause) ya da RTL (abort, complete). RTL ayrıca hemen de gönderilir.
- `TAKEOFF` gönderilmiş ama İHA hâlâ yerdeyse: abort ve complete'te, İHA kalkarsa RTL.

Takip; operasyonun durumu değişirse, İHA operasyondan çıkarılırsa, operatör İHA'ya başka bir hareket komutu verirse, yükleme başarısız olursa ya da 120 sn geçerse bırakılır. Yalnızca bellektedir; core yeniden başlarsa kaybolur.

**Cevap.** Geçişler 202 ile operasyonu ve her İHA'nın sonucunu döner: `SENT`, `REJECTED` (sebebiyle), `SKIPPED` (sebebiyle), `DEFERRED`. `SENT`, komutun core'dan çıktığını söyler; İHA'nın cevabı `/topic/commands` kanalından gelir.

Geçersiz geçiş (ör. COMPLETED → ACTIVE) `409 Conflict` döner (`OperationStateException` → `ProblemDetail`).

## 5. Kurallar

1. Bir İHA aynı anda en fazla **bir** ACTIVE veya PAUSED operasyonda olabilir (karar 1).
2. Operasyon komutları `CommandService.issue` üzerinden gider; `CommandRules` reddederse (ör. İHA yerde, LOITER verilemez) o İHA atlanır ve günlüğe "reddedildi: sebep" yazılır.
3. Operasyon aktifken operatör tek tek komut vermeye devam edebilir; bu komutlar da günlüğe düşer (karar 7).
4. Ad ve amaç yalnız PLANNED'da düzenlenir. İHA ekleme ve çıkarma PLANNED, ACTIVE ve PAUSED'da izinlidir (karar 6); ONAY_BEKLIYOR ve ONAYLANDI'da liste sabittir, görev değişirse onay düşer. ACTIVE'e eklenen İHA'nın görevi varsa başlatılır; çıkarılan İHA'ya komut gitmez, süren görev başlatması iptal edilir.
5. Silme yalnız PLANNED'da. Biten operasyonlar silinmez, geçmiş olarak kalır.

## 6. Teknik yapı

**Paket:** `operation/` → `api`, `dto`, `mapper`, `persistence`, `service` (mevcut düzenle aynı).

**Migration:** `operation`, `operation_drone` ve `operation_event` tabloları V9–V11 ile kuruldu, V12 önem derecesini, V16 onay ve planlama alanlarını, V17 olayı yapanı ekledi. `operation_event (operation_id, at)` üzerinde indeks vardır.

**Servisler:**
- `OperationService`: CRUD, durum makinesi, kural kontrolleri.
- `OperationCommandService`: geçişlerde İHA'lara komut dağıtımı (`CommandService` ve `MissionLaunchService`'i kullanır).
- `OperationEventRecorder`: komut ve alarm olaylarını dinleyip ilgili operasyonun günlüğüne yazar. Bağımlılık yönü: `operation` paketi `command` ve `alarm`'ı bilir, tersi değil. `command` ve `alarm` servisleri birer Spring `ApplicationEvent` yayınlar; recorder `@TransactionalEventListener(AFTER_COMMIT)` ile dinler. `command` ve `alarm` olayları transaction dışında, kayıttan sonra yayınlandığı için `fallbackExecution` açıktır. Günlük yazılamazsa hata loglanır; komut ve alarm akışı sürer.

**REST:**
| Yöntem | Yol | Ne yapar |
| --- | --- | --- |
| GET | `/api/operations` | Liste (duruma göre filtre: `?status=ACTIVE`) |
| GET | `/api/operations/{id}` | Detay (İHA'lar ve görevleriyle) |
| POST | `/api/operations` | Oluştur (PLANNED) |
| PUT | `/api/operations/{id}` | Düzenle (yalnız PLANNED) |
| DELETE | `/api/operations/{id}` | Sil (yalnız PLANNED) |
| POST | `/api/operations/{id}/submit` · `/approve` · `/reject` | Onay akışı ([saatli-operasyon.md](saatli-operasyon.md)) |
| POST | `/api/operations/{id}/start` · `/pause` · `/resume` · `/complete` · `/abort` | Durum geçişleri, 202 döner |
| GET | `/api/operations/{id}/conflicts` | Başlatmadan önceki çakışma uyarıları ([carpisma-uyarisi.md](carpisma-uyarisi.md), 3.7) |
| POST | `/api/operations/{id}/drones` | İHA ekle: `{droneId, missionId?}`, 201 döner |
| DELETE | `/api/operations/{id}/drones/{droneId}` | İHA çıkar, 204 döner |
| GET | `/api/operations/{id}/events?limit=200` | Olay günlüğü, yeniden eskiye |
| GET | `/api/operations/{id}/replay` · `/replay/track` | Uçuş tekrarı ([3d-gorunum.md](3d-gorunum.md), bölüm 3) |
| GET | `/api/operations/{id}/report` | Biten operasyonun raporu |

**WebSocket:** `/topic/operations`; operasyon değişince ve yeni olay yazılınca yayın. Sözleşme: `docs/contracts/operation-events-v1.md`.

**Arayüz (DESIGN.md'ye uygun):**
- Sol rayda "Operasyonlar" çekmecesi: liste, oluşturma formu (ad, amaç, İHA seç, her İHA için görev seç), durum butonları.
- Başlat, duraklat, bitir, iptal: iki adımlı, açık metinli onay ("Şafak başlatılacak: 3 İHA, 2 görev").
- Üst şerit: aktif operasyon adı + T+ süresi.
- İHA kartı: görev adının yanında operasyon adı.
- Operasyon detayında olay günlüğü listesi (mono zaman damgası, tek satır).

## 7. Uygulama aşamaları

Beş aşama da bitti.

1. **Veri ve durum makinesi (tamamlandı):** migration, Entity, Repository, Mapper, `OperationService` (CRUD + geçişler, henüz komut yok), REST uç noktaları, `ProblemDetail` hataları. Testler: durum makinesinin tüm geçerli ve geçersiz geçişleri, repository testleri, controller testleri.
2. **İHA'lar ve görevler (tamamlandı):** `operation_drone`, tek aktif operasyon kuralı, `OperationCommandService` (start/pause/resume/abort komutları). Testler: mock'larla her geçişte doğru komutların doğru İHA'lara gittiği, reddedilen komutun diğerlerini durdurmadığı.
3. **Olay günlüğü (tamamlandı):** `operation_event`, `ApplicationEvent`'ler, `OperationEventRecorder`, events uç noktası, WebSocket yayını. Testler: komut ve alarm olaylarının doğru operasyona yazıldığı; operasyonda olmayan İHA'nın olayı yazılmaz.
4. **Arayüz (tamamlandı):** çekmece, form, onaylar, üst şerit sayacı, İHA kartı, günlük. DESIGN.md kabul listesi.
5. **SITL uçtan uca test ve belgeler (tamamlandı):** 3 İHA'lı operasyon başlat, duraklat, devam ettir, iptal et; README, `docs/contracts`, DESIGN.md güncellemesi. SITL'de canlı denendi (22.12.2026), tüm geçişler beklendiği gibi çalıştı:
   - "Şafak" (2 İHA, görev 16 ve 11): başlat (kalkış, görev yükleme, göreve geçiş), duraklat (LOITER kabul edildi), iptal (RTL kabul edildi).
   - "Yıldız" (İHA-3, görev 11): başlat, duraklat, devam ettir ve iptal. Duraklatmada İHA LOITER'a geçti, görev 2. noktada kaldı. Devamda RESUME_MISSION kabul edildi; İHA AUTO'ya döndü, görev baştan değil 2. noktadan sürdü ve ilerleme 45 sn'de %3,0'dan %6,3'e çıktı. İptalde RTL kabul edildi.
   - İlk kalkış otopilot tarafından reddedildi ("PreArm: AHRS: not using configured AHRS type"). Red, olay günlüğüne ERROR olarak düştü, görev başlatması FAILED oldu. İHA aktif operasyondan çıkarılıp yeniden eklenince görev otomatik başlatıldı ve kalkış kabul edildi. Bu, "aktif operasyona eklenen İHA'nın görevi başlatılır" kuralını da canlı doğruladı.
   - O gün 3 İHA'yla aynı anda deneme yapılamadı (iki SITL'in bataryası bitmişti). 27.12.2026'da yapıldı: "Harput Gözetleme" onaya gönderildi, ikinci hesapla onaylandı ve başlatıldı; üç İHA aynı anda kalktı, görevlerini aldı ve tamamlamada eve döndü. RTL evin üstünde tur atar; İHA'lar ayrıca verilen İniş komutuyla indi.
   - README ekran görüntüleriyle, DESIGN.md üst şerit ve olay günlüğü kurallarıyla güncellendi.

## 8. Kapsam dışı (sonra)

- Operasyona özel bölgeler (şimdilik mevcut bölgeler kullanılır).
- Toplu kalkışta İHA'ları aralıklı başlatmak ([carpisma-uyarisi.md](carpisma-uyarisi.md), 8.4).

Başta kapsam dışı bırakılan uçuş tekrarı ve rol/yetki (RBAC) sonradan uygulandı.

## 9. Kararlar (kabul edildi)

| # | Soru | Karar | Durum |
| --- | --- | --- | --- |
| 1 | Bir İHA birden fazla operasyonda olabilir mi? | PLANNED'da evet (planlar hazırlanabilsin); ACTIVE/PAUSED'da en fazla bir. | Kabul edildi |
| 2 | Operasyon tamamlanınca İHA'lara ne olur? | Otomatik komut yok; onay kutusunda isteğe bağlı "tüm İHA'ları eve döndür" seçeneği. | Kabul edildi |
| 3 | İptal edilince ne olur? | Havadaki tüm İHA'lara RTL. | Kabul edildi |
| 4 | Duraklatınca ne olur? | Havadaki İHA'lara LOITER (bulunduğu yerde tur atma). | Kabul edildi |
| 5 | Operasyona özel bölgeler ilk sürümde olsun mu? | Hayır, sonraya. | Kabul edildi |
| 6 | Aktif operasyona İHA eklenip çıkarılabilir mi? | Evet. Eklenen İHA'nın görevi varsa başlatılır; çıkarılana komut gönderilmez. | Kabul edildi |
| 7 | Operasyon aktifken tek tek komut verilebilir mi? | Evet (operatör her zaman müdahale edebilmeli), günlüğe yazılır. | Kabul edildi |
| 8 | Core yeniden başlarsa ne olur? | Durum veritabanında kalır; otomatik komut gönderilmez, günlüğe "sunucu yeniden başladı" yazılır. | Kabul edildi |
| 9 | Eve dönen ya da inen İHA'ya operasyon komutu gider mi? | Hayır, atlanır. | Kabul edildi |
| 10 | Başlatma iptal edildiğinde görev yüklemesi yoldaysa ne olur? | Yükleme bitince LOITER (duraklatma) ya da RTL (iptal) gönderilir. | Kabul edildi |
| 11 | Devam ettirirken görevsiz yedek İHA'ya ne olur? | Atlanır; üzerinde başka görev olan İHA'nın operasyondaki görevi başlatılır. | Kabul edildi |
