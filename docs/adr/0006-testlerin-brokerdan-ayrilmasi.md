# ADR-006: Testlerin RabbitMQ'dan ve zamanlanmış işlerden ayrılması

## Durum

Kabul edildi (2026-12-27)

## Bağlam

- Core testleri geliştiricinin makinesinde, çoğu zaman core, kenar adaptörü ve SITL açıkken koşar. Hepsi aynı RabbitMQ'yu kullanır.
- Test bağlamı gerçek dinleyicileri başlatınca, çalışan core'a ait telemetriyi ve komut sonuçlarını kuyruktan alabiliyordu. Komut yayınlayan bir test, uçmakta olan bir İHA'ya gerçek komut gönderebilirdi.
- `@Scheduled` işler kendi iş parçacıklarında, testin o anda hazırladığı sahte nesnelere karşı çalışıp testleri rastgele bozuyordu.
- Dinleyicileri `autoStartup=false` ile kapatmak yetmez: Spring önbellekteki test bağlamını yeniden başlatırken `start()` çağırır ve bütün dinleyiciler açılır.

## Karar

Testler varsayılan olarak **RabbitMQ'ya hiç bağlanmaz** ve zamanlanmış iş çalıştırmaz. Ayarlar yalnız test sınıf yolundaki `core/src/test/resources/config/application.properties` dosyasındadır; Maven ve IntelliJ'de ayrıca profil seçmek gerekmez.

- `otonom.rabbit.enabled=false`: üç kuyruk dinleyicisi ve `RabbitCommandPublisher` hiç oluşturulmaz.
- Komutlar `FakeCommandPublisher`'a gider; test gönderilenleri oradan okur.
- `spring.rabbitmq.port=1`: gözden kaçan bir bağlantı gerçek broker'a ulaşmak yerine hata verir.
- `otonom.scheduling.enabled=false`: zamanlanmış işler kurulmaz.
- Dinleyici, elle oluşturulup `onMessage` çağrılarak; zamanlanmış iş, metodu doğrudan çağrılarak test edilir.
- Gerçek broker isteyen test `@Tag("rabbit")` ile işaretlenir ve varsayılan koşuda çalışmaz. Şu an böyle bir test yoktur.
- `MessagingIsolationTest` bu ayrımın bozulmadığını denetler.

Veritabanı bu kararın dışındadır: PostGIS'e bağlı mantık gerçek veritabanına karşı test edilir.

## Değerlendirilen alternatifler

1. **Dinleyicileri `autoStartup=false` ile durdurmak.** En küçük değişiklikti, ancak yukarıdaki yeniden başlatma yüzünden yetmedi. Bu yüzden seçilmedi.
2. **Testcontainers ile her koşuda ayrı bir RabbitMQ açmak.** Gerçek broker davranışını sınar, ancak Docker'a bağımlılık ve süre ekler; testlerin çoğu broker davranışına değil mesajın işlenmesine bakar. Varsayılan koşu için seçilmedi, `rabbit` etiketli testlerde kullanılabilir.
3. **Testlere ayrı bir virtual host ya da kuyruk adı vermek.** Çalışan sistemden ayırırdı, ancak broker'ın açık olması gerekir ve yanlış yapılandırmada komut yine gerçek kuyruğa gidebilir. Bu yüzden seçilmedi.

## Sonuçlar

### Olumlu

- Testler, sistem çalışırken de kuyruktan mesaj almaz ve İHA'ya komut göndermez.
- RabbitMQ kapalıyken de koşar.
- Zamanlanmış işlerden kaynaklanan rastgele hatalar kalkar.

### Olumsuz / bedeller

- Exchange, kuyruk ve bağlama tanımları, onay (ack) davranışı ve mesaj ömrü otomatik testle sınanmaz; SITL ile elle doğrulanır.
- Üretimle test arasında bir ayar farkı vardır; yeni bir dinleyici ya da yayıncı da aynı koşula bağlanmalıdır.
- Testler geliştiricinin veritabanını kullanmaya devam eder.
