# Belgeler

Projenin tanıtımı, kurulumu ve REST uç noktaları kökteki [README](../README.md)'dedir. Buradaki belgeler ayrıntıyı ve gerekçeleri taşır.

## Mimari kararlar (`adr/`)

| Belge | Özet |
| --- | --- |
| [ADR-001: Kenar adaptörü ve RabbitMQ](adr/0001-kenar-adaptoru-ve-rabbitmq.md) | MAVLink'i Python adaptörü okur; core ile arasında kayıpsız teslim için RabbitMQ vardır. |
| [ADR-002: CesiumJS ve arazi kaynağı](adr/0002-cesiumjs-ve-arazi-kaynagi.md) | 3D görünüm CesiumJS ile çizilir, arazi Cesium ion'dan gelir; token ya da internet yoksa düz araziye düşülür. |
| [ADR-003: Oturum çerezi ile kimlik doğrulama](adr/0003-oturum-cerezi-ile-kimlik-dogrulama.md) | JWT yerine sunucu tarafında oturum ve CSRF koruması kullanılır; erişim anında kesilebilir. |
| [ADR-004: ISA-101 tabanlı arayüz](adr/0004-isa-101-tabanli-arayuz.md) | Normal durum nötr gridir, renk yalnız anormal durumu anlatır; alarmda onay ile kapanma ayrıdır. |
| [ADR-005: Tekrar örneklemesi](adr/0005-tekrar-orneklemesi.md) | Ham kayıt 10 Hz kalır; uçuş tekrarı için sunucu istek anında 2 Hz'e örnekler. |
| [ADR-006: Testlerin broker'dan ayrılması](adr/0006-testlerin-brokerdan-ayrilmasi.md) | Core testleri RabbitMQ'ya bağlanmaz, zamanlanmış iş çalıştırmaz ve İHA'ya komut gönderemez. |

## Sözleşmeler (`contracts/`)

| Belge | Özet |
| --- | --- |
| [Komut sözleşmesi, sürüm 1](contracts/command-v1.md) | Core ile adaptör arasındaki komut ve sonuç mesajları, komut tipleri, uçuş aşaması kuralları ve güvenlik davranışları. |
| [Operasyon yayını sözleşmesi, sürüm 1](contracts/operation-events-v1.md) | `/topic/operations` kanalındaki operasyon değişikliği ve olay günlüğü mesajları. |

Telemetri mesajının biçimi [edge-adapter/README.md](../edge-adapter/README.md#mesaj-formatı) içindedir.

## Tasarım belgeleri (`design/`)

| Belge | Özet |
| --- | --- |
| [Operasyon katmanı](design/operasyon-katmani.md) | Birden fazla İHA'yı ve görevi tek operasyon altında yönetme: durum makinesi, komut dağıtımı, olay günlüğü. |
| [Saatli operasyon, onay ve rapor](design/saatli-operasyon.md) | İkinci kişi onayı, planlanan saatte uçuş öncesi kontrol ve biten operasyonun raporu. |
| [Kullanıcı girişi ve yetkilendirme](design/yetkilendirme.md) | Oturum, kullanıcılar, dört rol ve işlemi yapanın kaydı. |
| [Çarpışma uyarısı](design/carpisma-uyarisi.md) | İHA çiftleri için 30 sn'lik yaklaşma tahmini, eşikler, alarm histerezisi ve komut öncesi çakışma kontrolü. |
| [GPS sahteciliği tespiti](design/gps-sahteciligi.md) | GPS'in diğer sensörlerle çeliştiğini gösteren beş belirti ve bunlardan üretilen alarm. |
| [3D görünüm ve uçuş tekrarı](design/3d-gorunum.md) | CesiumJS sahnesi, yükseklik dayanağı, tekrar API'si ve zaman çubuğu. |

## Arayüz

| Belge | Özet |
| --- | --- |
| [Arayüz tasarım rehberi](DESIGN.md) | Renk, tipografi, bileşen ve harita sembolojisi kuralları ile her arayüz değişikliğinin kabul kontrol listesi. |

## Diğer

| Belge | Özet |
| --- | --- |
| [Kenar adaptörü](../edge-adapter/README.md) | Adaptörün kurulumu, ayarları, telemetri mesajı ve teslim garantisi. |
| `images/` | README'deki ekran görüntüleri (27.12.2026 tarihli SITL uçuşu). |
