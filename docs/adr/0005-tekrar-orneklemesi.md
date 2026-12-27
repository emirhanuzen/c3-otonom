# ADR-005: Uçuş tekrarında sunucu taraflı örnekleme

## Durum

Kabul edildi (2026-12-27)

## Bağlam

- Her İHA saniyede 10 telemetri mesajı kaydeder. 10 İHA'nın bir saatlik uçuşu 360 000 satırdır; ham hâliyle yaklaşık 22 MB JSON eder.
- Tekrar akıcı oynamalı (×1, ×4, ×10), ileri ve geri sarılabilmeli, 2D ve 3D'de aynı veriyi kullanmalıdır.
- Kesintiler gizlenmemelidir: veri yokken İHA uçuyormuş gibi görünmemelidir.
- Var olan `GET /api/drones/{droneId}/telemetry` tek İHA'yı ve en çok 5000 kaydı verir; bu 10 Hz'de yaklaşık 8 dakikadır.

## Karar

Ham telemetri değişmeden 10 Hz'de saklanır; tekrar verisi **istek anında sunucuda örneklenir**. Ayrıntı: [3d-gorunum.md](../design/3d-gorunum.md), bölüm 3.

- **Örnekleme:** PostgreSQL `date_bin` ile zaman kovalara bölünür ve her kovanın son kaydı alınır. Değerler ortalanmaz; her örnek gerçekten kaydedilmiş bir satırdır. 10 Hz istenirse örnekleme yapılmaz.
- **Hız:** oynatma 2 Hz'dir; istemci örnekler arasında ara değerleme yapar. Bütün uçuşun genel görünümü 1 Hz, 2 saatten uzunsa 0,2 Hz ile çizilir. İzin verilen değerler 0,2 / 1 / 2 / 10'dur.
- **Sınır:** yanıt başına en çok 100 000 örnek; fazlası 400 ile, istenebilecek en uzun süre söylenerek reddedilir.
- **Biçim:** yanıt sütunludur (İHA başına `t`, `lat`, `lon`, … dizileri) ve gzip ile sıkıştırılır.
- **Parçalar:** istemci oynatma başının çevresini 5 dakikalık parçalarla yükler ve eskileri bırakır.
- **Boşluklar:** 3 saniyeden uzun boşluk doldurulmaz; İHA soluklaşır ve "veri yok" yazar.
- Tekrar verisi canlı duruma ve kural motoruna girmez; tekrar sırasında komut verilemez.

Neden 2 Hz: 22 m/s hızda ve 120 m dönüş yarıçapında, iki örnek arasındaki düz çizginin gerçek yaydan sapması 1 m'nin altındadır.

## Değerlendirilen alternatifler

1. **Ham 10 Hz veriyi göndermek.** En sadık yoldu, ancak uzun operasyonda onlarca MB aktarım ve tarayıcı belleği demekti. Yalnız kısa aralığın ayrıntılı incelenmesi için bırakıldı.
2. **Önceden seyreltilmiş ayrı bir tablo tutmak.** Sorguyu ucuzlatırdı, ancak ikinci bir yazma yolu, ek disk ve tutarlılık sorunu getirirdi. `(drone_id, ts)` indeksiyle ölçülen süre (İHA başına 5 dakikalık parça için yaklaşık 14 ms) yeterli olduğu için seçilmedi.
3. **Kova ortalaması almak.** Gürültüyü azaltırdı, ancak hiç yaşanmamış konumlar üretir ve yön gibi dairesel değerlerde yanlış sonuç verir. Bu yüzden seçilmedi.
4. **Tekrarı WebSocket'ten akıtmak.** Oynatma saati sunucuda olurdu; geri sarma ve hız değişimi zorlaşır, tekrar verisinin canlı veriyle karışma riski doğardı. Bu yüzden seçilmedi.

## Sonuçlar

### Olumlu

- Saatler süren operasyon birkaç MB ile oynatılır; sarma sunucuyu beklemez.
- Ham kayıt kaybolmaz; daha sık örnekleme sonradan da istenebilir.
- 2D ve 3D aynı oturum mantığını (`replay-logic.js`) ve aynı veriyi kullanır.

### Olumsuz / bedeller

- Yarım saniyeden kısa olaylar 2 Hz'de görünmeyebilir; bunun için 10 Hz istenmelidir.
- Örnekleme her istekte yeniden hesaplanır.
- Ham veri hiç silinmediği için tablo büyür; saklama politikası henüz yoktur.
- V14'ten önce kaydedilmiş uçuşlarda hız vektörü, yatış ve home alanları boştur; tekrar bunları "bilinmiyor" gösterir.
