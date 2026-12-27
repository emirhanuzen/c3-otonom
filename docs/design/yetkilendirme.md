# Kullanıcı girişi ve yetkilendirme (RBAC) — Tasarım Belgesi

[Saatli operasyon](saatli-operasyon.md) belgesindeki "RBAC'e hazırlık" bölümünü uygular.

## 1. Oturum

- Spring Security, form girişi (`login.html` → `POST /login`), sunucu tarafında oturum, `HttpOnly` + `SameSite=Lax` çerez. JWT yok.
- Oturum 8 saat hareketsizlikte düşer (`server.servlet.session.timeout`). Süreyi HTTP istekleri yeniler; açık duran WebSocket yenilemez. Oturum bitince (çıkış, zaman aşımı, yönetici işlemi) o oturumun WebSocket'i de kapatılır. Oturumlar bellektedir: core yeniden başlayınca yeniden giriş gerekir.
- CSRF açık: `XSRF-TOKEN` çerezi, `X-XSRF-TOKEN` başlığı. Giriş, çıkış ve STOMP `CONNECT` da token ister.
- Girişsiz API ve WebSocket isteği 401 (`ProblemDetail`), sayfa isteği giriş sayfasına yönlenir. Yetkisiz istek 403: "Bu işlem için ONAYLAYICI rolü gerekir".
- STOMP: el sıkışma oturum ister; yalnız `/topic/**` aboneliği vardır, istemciden `SEND` her rolde reddedilir (önceden herkes konulara sahte mesaj yazabiliyordu).

## 2. Kullanıcılar (V17, `app_user`)

- Kullanıcı adı: küçük harf `a-z 0-9 . _ -`, 3-50 karakter; değişmez. Parola: 8 karakter - 72 bayt, BCrypt. Rol, etkin/pasif, son giriş, hatalı deneme sayısı, kilit bitişi.
- 5 hatalı denemede 5 dk kilit; veritabanında tutulur, yeniden başlatma kilidi açmaz. Kilitliyken doğru parola da girmez ve süre uzamaz. Parola sıfırlama kilidi açar.
- Kullanıcı silinmez, pasifleştirilir (günlüklerdeki adlar anlamını korur). Rol değişince, pasifleşince ya da parola sıfırlanınca kullanıcının açık oturumları kapanır.

### İlk yönetici
`.env`: `OTONOM_ADMIN_USERNAME`, `OTONOM_ADMIN_PASSWORD`. Yalnız **hiç kullanıcı yokken** kullanılır; sonra okunmaz. Kullanıcı yokken ad ya da parola boş/kurala aykırıysa core açılışta sebebi ve çözümü söyleyen bir hatayla durur. Varsayılan parola yoktur; değer loga ve hata metnine yazılmaz.

## 3. Roller

Her rol öncekinin yetkilerini içerir.

| İş | IZLEYICI | OPERATOR | ONAYLAYICI | YONETICI |
|---|---|---|---|---|
| Görüntüleme (`GET /api/**`), `/ws`, tekrar, rapor | ✓ | ✓ | ✓ | ✓ |
| İHA komutu, rota önizleme, görevler, operasyonlar, alarm onayı | | ✓ | ✓ | ✓ |
| Test sayfası ve sim arızaları (yalnız `sim` profili) | | ✓ | ✓ | ✓ |
| Operasyon onayı, red, onayı geri alma | | | ✓ | ✓ |
| Bölge ekleme, değiştirme, silme, içe aktarma | | | | ✓ |
| Kullanıcı yönetimi, Swagger, actuator | | | | ✓ |

Kurallar tek yerdedir (`security/AccessRules`): güvenlik zinciri ve 403 metni aynı tabloyu kullanır. Tabloda olmayan her yazma isteği YONETICI ister; yeni uç nokta unutulursa kapalı kalır.

## 4. Kim yaptı

- Onaya gönderme, onay ve redde `by` alanı kalktı; ad oturumdan gelir. İstekteki eski `by` alanı yok sayılır.
- `command.issued_by`: komutu veren kullanıcı adı. Görev başlatmanın kalkıştan sonraki yüklemesi ve operasyonun ertelenen komutları başlatanın adını taşır. Core'un kendi komutları `SYSTEM` (bakım) ya da `null` (otomatik güvenlik eylemi, saatli otomatik başlatma).
- `operation_event.actor` (V17): olayı yapan; otomatik olayda `null`. Arayüzde ve raporda özetin yanında görünür.

## 5. Kabul edilen kararlar

1. Oturum çerezi + CSRF; JWT yok. Adaptör-core RabbitMQ yolu değişmez.
2. İlk yönetici yalnız `.env`'den; parola yoksa core durur.
3. **Kendi onaya gönderdiğini kimse onaylayamaz, YONETICI de.** Tek kullanıcılı kurulumda onay için ikinci hesap gerekir. Kendi gönderdiğini reddetmek (geri çekmek) serbesttir.
4. Yönetici kendi yönetici rolünü kaldıramaz; son etkin yönetici pasifleştirilemez. İki yönetici aynı anda birbirini düşürmesin diye yönetici satırları kilitlenir.
5. Giriş hatası tek metindir (ad mı parola mı yanlış söylenmez, pasif hesap da aynı). Kilitli hesap açıkça söylenir: hesabın varlığını ele verir ama operatör neden giremediğini bilir.
6. IZLEYICI görev düzenleyicisini açamaz; görevi listede ve atanmışsa haritada görür. Doğrulama ve otomatik düzeltme uçları OPERATOR ister.
7. `sim` profili kapalıyken `test.html` herkese kapalıdır (403).
8. `/api/auth/me` girişi yapan herkese kendi adını ve rolünü verir.

## 6. Bilinen sınırlar

- Kullanıcı kendi parolasını değiştiremez; yönetici sıfırlar.
- Core düz HTTP sunar. Yerel makine dışında kullanılacaksa önüne HTTPS konmalı; yoksa parola ve oturum çerezi ağda okunabilir.
- Kilit kullanıcı adına göredir; adını bilen biri hesabı 5'er dk kilitleyebilir. IP sınırı yok.
- Alarm onayını kimin verdiği yalnız İHA süren bir operasyondaysa (günlükte) görülür.
