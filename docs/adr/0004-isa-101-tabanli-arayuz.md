# ADR-004: ISA-101 ilkelerine dayanan arayüz

## Durum

Kabul edildi (2026-12-01); renk paleti 2026-12-27'de "Grafit" olarak yenilendi, ilkeler değişmedi.

## Bağlam

- Operatör aynı anda birden fazla İHA'yı izler. Her değerin renkli olduğu bir ekranda gerçek sorun fark edilmez.
- Kural motoru çok sayıda alarm türü üretir. Hangisinin yeni, hangisinin görülmüş, hangisinin bitmiş olduğu ayırt edilmelidir.
- Yanlış tıklama gerçek bir sonuç doğurur (motor kapatma, eve dönüş, operasyon iptali).
- Arayüz birçok adımda geliştirildi; ortak bir kural kitabı olmadan her ekran kendi dilini oluştururdu.

## Karar

Arayüz, endüstriyel operatör ekranları için yazılmış **ISA-101** (yüksek performanslı HMI) ve **ISA-18.2** (alarm yönetimi) ilkelerine dayanır. Bağlayıcı kurallar [DESIGN.md](../DESIGN.md)'dedir ve her arayüz değişikliği oradaki kontrol listesiyle denetlenir.

- **Sessiz normal:** normal durum nötr gri tonlardadır; renk yalnız anormal durumu ve seçimi anlatır. Renk tek başına anlam taşımaz, yanında şekil ya da yazı vardır.
- **Alarm yaşam döngüsü:** onay ile kapanma ayrıdır. Bağlantı yokken alarm dondurulur. Kapanmış ama onaylanmamış kritik çarpışma alarmı onaylanana kadar görünür.
- **Bayat veri belli olur:** gecikmiş ya da kopmuş İHA'nın değerleri soluklaşır ve verinin yaşı yazılır.
- **Tehlikeli eylem iki adımdır:** onay düğmesi eylemin adını taşır.
- **Pasif düğme sebebini söyler.**
- **Semboloji:** haritada MIL-STD-2525 sembolleri kullanılır, istenirse basit ikona geçilir.

Standartlar ilke düzeyinde izlenir; belgelendirilmiş bir uygunluk iddiası yoktur.

## Değerlendirilen alternatifler

1. **Hazır bir yönetim paneli teması ya da bileşen kütüphanesi (ör. Bootstrap, Material).** Hızlı başlangıç sağlardı, ancak renkleri dekoratif kullanır, veri yoğunluğu düşüktür ve derleme adımı ya da ek bağımlılık getirir. Bu yüzden seçilmedi.
2. **Mevcut yer istasyonu arayüzlerini (QGroundControl, Mission Planner) genişletmek.** Olgun araçlardır, ancak ağırlıkla tek aracın pilotajı için tasarlanmışlardır; operasyon, onay akışı ve merkezî kayıt bu sistemin core'undadır. Bu yüzden seçilmedi.
3. **Yazılı rehber olmadan ilerlemek.** Kısa vadede daha hızlıydı, ancak aynı kavramın farklı ekranlarda farklı görünmesine yol açardı. Bu yüzden seçilmedi.

## Sonuçlar

### Olumlu

- Anormal durum, sakin ekranda hemen öne çıkar.
- Yeni özellikler aynı renk, kelime ve onay kalıbını kullanır; kurallar tartışılmadan uygulanır.
- Bazı kurallar otomatik denetlenir (`UiDesignTest`, `UiFlightRulesTest`).

### Olumsuz / bedeller

- Her arayüz değişikliği rehbere ve kontrol listesine uymak zorundadır; iş süresi uzar.
- Nötr görünüm ilk bakışta sade ya da "boş" gelebilir.
- İlkelerin etkisi gerçek operatörlerle yapılmış bir kullanılabilirlik çalışmasıyla ölçülmedi.
