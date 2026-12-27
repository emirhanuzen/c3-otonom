# Saatli operasyon, onay akışı ve operasyon raporu — Tasarım Belgesi

Durum: uygulandı. [Operasyon katmanı](operasyon-katmani.md) üzerine kurulur.

## 1. Onay akışı

```
PLANNED --onaya gönder--> ONAY_BEKLIYOR --onayla--> ONAYLANDI --başlat--> ACTIVE <-> PAUSED --> COMPLETED / ABORTED
   ^                            |                       |
   +------reddet (sebep)--------+---onayı geri al-------+
```

- Yalnız `PLANNED` operasyon düzenlenir, silinir. İHA listesi `PLANNED`, `ACTIVE`, `PAUSED` durumunda değişir; onaydaki ve onaylı operasyonunki sabittir.
- Yalnız `ONAYLANDI` operasyon başlatılır.
- Uç noktalar: `POST /api/operations/{id}/submit` ve `/approve` (`{"by"}`), `/reject` (`{"by","reason"}`).
- Her geçiş operasyon günlüğüne `STATUS_CHANGED` olarak adla (redde sebeple) yazılır.

### Görev değişince onay düşer
`ONAY_BEKLIYOR` ya da `ONAYLANDI` operasyon `PLANNED`'a döner, onay ve saat durumu silinir, günlüğe `WARN` "Görev değişti, onay düştü" yazılır, arayüzde operasyon ayrıntısında ve bildirimde görünür. Tetikleyenler:

- operasyonun bir İHA'sına planlanmış görevin düzenlenmesi (ad, nokta, döngü; otomatik düzeltmenin kaydı dahil) ya da silinmesi,
- operasyonun bir İHA'sına elle **başka** bir görev yüklenmesi (yedek İHA dahil). Planlanan görevin kendisini yüklemek ve değiştirmeden kaydetmek onayı düşürmez.

Süren (`ACTIVE`/`PAUSED`) operasyon etkilenmez. Onay, görev değişikliği kaydedilmeden **önce** düşürülür: arada hata olursa onay gereksiz yere düşmüş olur, onaylanmamış bir plan onaylı kalmaz.

### RBAC'e hazırlık
Bugün ad elle yazılır ve doğrulanmaz; **bu bir yetki denetimi değildir**. Servis katmanı işlemi yapanı parametre olarak alır (`OperationService.submit/approve/reject(id, by, …)`). RBAC gelince controller `by` alanı yerine oturumdaki kullanıcıyı verir ve rol denetler: onaya gönderme `OPERATOR`, onay ve red `APPROVER`; gönderen kendi operasyonunu onaylayamaz. `*_by` sütunlarına kullanıcı adı yazılmaya devam eder, şema değişmez.

## 2. Saatli başlatma

- Operasyona isteğe bağlı `plannedStartAt` ve `autoStart` verilir (yalnız `PLANNED` durumunda). Onayda `startDeadlineAt = plannedStartAt + otonom.operation.missed-window` (15 dk) sabitlenir.
- `OperationScheduler` her saniye onaylı ve saatli operasyonlara bakar. Durumu (`schedule.state`): `WAITING` → zamanı gelince `READY` ya da `BLOCKED` → pencere kapanınca `MISSED` ("zamanı geçti").
- `READY`: arayüzde geri sayımlı **BAŞLAT** onayı çıkar; sistem kendi başına kaldırmaz. `autoStart` açıksa kontroller geçer geçmez başlatılır.
- `BLOCKED`: başlatılmaz, uyarı verilir; pencere içinde her saniye yeniden bakılır.
- `MISSED`: hiçbir yoldan başlatılmaz; onay geri alınıp yeni zaman verilir.
- Zamanlayıcının belleğinde durum yoktur, her şey veritabanındadır: core yeniden başlayınca bekleyen operasyonlar kaybolmaz; kapalıyken penceresi dolan ilk turda `MISSED` olur. Zaman enjekte edilen `Clock`'tan okunur.

### Uçuş öncesi kontroller
Operasyondaki **bütün** İHA'lar (yedekler dahil): bağlantı `ONLINE`; batarya `min-battery-percent` (%30) üstünde; GPS fix en az 3D; başka bir süren operasyonda değil; etkin GPS sahteciliği, çarpışma riski (seviyesi ne olursa olsun) ya da kritik alarm yok. Ayrıca en az bir İHA'ya görev atanmış olmalı. **Bilinmeyen değer kontrolü geçmez** (alarm kurallarının tersine: kimse bilmediği bataryayla kaldırmaz).

Zamanı gelmiş saatli operasyon elle başlatılırken de aynı kontroller yapılır (409). Saatsiz operasyonun ve planlanan zamandan önce elle başlatmanın davranışı değişmez.

Sonuç değiştiğinde günlüğe `NOTE` yazılır (geçmeyen kontrol `WARN`) ve operasyon `/topic/operations` ile yayınlanır.

## 3. Operasyon raporu

`GET /api/operations/{id}/report` (yalnız `COMPLETED`/`ABORTED`, değilse 409) ve `report.html?operation=<id>`.

- Pencere, İHA'ların operasyonda oldukları aralıklar ve duraklatmalar tekrar (replay) servisinden gelir.
- Uçulan yol: 1 Hz konum örnekleri arası jeodezik mesafe (PostGIS). 10 sn'den uzun boşluklar ve iki ucu da disarm olan adımlar katılmaz.
- İrtifa: en yüksek `altRel` ve `altMsl`. Batarya: her katılım aralığında başlangıç − bitiş (en az 0), toplanır.
- Alarmlar: günlüğe düşen alarmlar, tür ve **son** seviyeye göre. Komutlar: günlüğe düşen komutlar. Zaman çizelgesi: durum değişiklikleri, İHA katılım/ayrılma ve notlar.
- Yazdırma: tarayıcıdan PDF; yazdırmada her zaman açık tema, A4. "TEKRAR İZLE" → `index.html?replay=<id>`.

## 4. Kabul edilen kararlar

1. "Zamanı geçti" yeni bir operasyon durumu değil, `ONAYLANDI` operasyonun `schedule.state = MISSED` işaretidir.
2. Red, `ONAYLANDI` durumunda da kullanılır ("onayı geri al"): zamanı geçen ya da değişmesi gereken operasyonun tek çıkışı budur.
3. Saatli operasyon zamanından önce elle, kontrolsüz başlatılabilir (operatörün açık kararı, saatsiz operasyonla aynı).
4. Otomatik başlatma onaydan önce seçilir; onay kutusu bunu açıkça söyler.
5. Yedek İHA da sağlık kontrolünden geçer; görev yalnız en az bir İHA'da aranır.
6. Planlanan zamanı penceresiyle birlikte geçmiş operasyon onaya gönderilemez ve onaylanamaz.
7. Raporda onay akışından önceki operasyonlar "onay kaydı yok" der.

## 5. Bilinen sınırlar

- Onay, görev içeriğini sürümle saklamaz; değişiklik onayı düşürür ama neyin onaylandığı sonradan görülemez.
- Onay adları doğrulanmaz (bkz. RBAC).
- BAŞLAT onayı yalnız harita sayfasında görünür; ses ya da dış bildirim yoktur.

## 6. Veri modeli

`V16__operation_approval_schedule.sql`: `status` kısıtına iki durum; `planned_start_at`, `start_deadline_at`, `auto_start`, `schedule_state`, `preflight_failures`, `preflight_at`, `submitted_*`, `approved_*`, `rejected_*`, `rejection_reason`.
