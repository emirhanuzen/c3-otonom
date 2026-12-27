# ADR-003: Oturum çerezi ile kimlik doğrulama

## Durum

Kabul edildi (2026-12-27)

## Bağlam

- Sistem İHA'lara komut gönderir ve operasyonları ikinci bir kişinin onayına bağlar. Bunun için kimin istek yaptığı güvenilir biçimde bilinmelidir; önceden ad, istek gövdesinden alınıyordu.
- Tek istemci, core'un kendisinin sunduğu web arayüzüdür (aynı kaynak). Mobil uygulama ya da üçüncü taraf istemci yoktur.
- Arayüz REST'in yanında WebSocket (STOMP) kullanır; ikisi de aynı kimliği tanımalıdır.
- Pasifleştirilen ya da rolü değişen kullanıcının erişimi hemen kesilebilmelidir.
- Core tek örnek olarak çalışır.

## Karar

Spring Security ile **sunucu tarafında oturum** tutulur; tarayıcı yalnız oturum çerezini taşır. Ayrıntı: [yetkilendirme.md](../design/yetkilendirme.md).

- Form girişi (`POST /login`), `HttpOnly` ve `SameSite=Lax` çerez, 8 saat hareketsizlikte zaman aşımı.
- CSRF koruması açıktır: yazan istekler, çıkış ve STOMP `CONNECT`, `XSRF-TOKEN` çerezinin değerini `X-XSRF-TOKEN` başlığında taşır.
- Dört rol vardır (IZLEYICI < OPERATOR < ONAYLAYICI < YONETICI). Kurallar tek tablodadır (`security/AccessRules`); tabloda olmayan yazma isteği YONETICI ister.
- İşlemi yapan `security/CurrentUser`'dan okunur, istek gövdesinden alınmaz.
- Rol değişince, hesap pasifleşince ya da parola sıfırlanınca kullanıcının oturumları ve WebSocket bağlantıları kapatılır.
- Parola BCrypt ile saklanır; 5 hatalı denemede hesap 5 dakika kilitlenir. İlk yönetici yalnız `.env`'den oluşturulur, varsayılan parola yoktur.
- Adaptör ile core arasındaki RabbitMQ yolu bu karardan etkilenmez; kendi kullanıcı adı ve parolası vardır.

## Değerlendirilen alternatifler

1. **JWT.** Sunucuda durum tutmadan birden fazla örneğe ölçeklenir, ancak verilmiş bir token süresi dolmadan geri alınamaz; geri almak için yine sunucuda liste tutmak gerekir. Tek örnekli, tek istemcili bir sistemde kazancı olmadığı için seçilmedi.
2. **HTTP Basic.** Kurulumu en kolay olandı, ancak parola her istekte gider, çıkış yapılamaz ve giriş ekranı arayüz diline uymaz. Bu yüzden seçilmedi.
3. **Dış kimlik sağlayıcı (OAuth2/OIDC, ör. Keycloak).** Kurumsal kullanım için uygundur, ancak işletilecek ek bir bileşen getirir ve sahada internetsiz çalışmayı zorlaştırır. Bu yüzden seçilmedi.

## Sonuçlar

### Olumlu

- Erişim anında kesilebilir; oturum kapanınca WebSocket de kapanır.
- Oturum kimliği JavaScript'ten okunamaz.
- REST ve WebSocket aynı oturumu ve aynı rol tablosunu kullanır.
- Komutlarda ve operasyon olaylarında işlemi yapan güvenilir biçimde kaydedilir; ikinci kişi onayı gerçekten uygulanabilir.

### Olumsuz / bedeller

- Oturumlar bellektedir: core yeniden başlayınca herkes yeniden giriş yapar ve birden fazla core örneği için ortak oturum deposu gerekir.
- Tarayıcı dışı istemciler (betikler) de giriş yapıp CSRF token'ı taşımak zorundadır.
- Core düz HTTP sunar; yerel makine dışında önüne HTTPS konmazsa parola ve çerez ağda okunabilir.
