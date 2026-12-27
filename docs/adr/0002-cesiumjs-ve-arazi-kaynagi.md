# ADR-002: 3D görünüm için CesiumJS ve arazi kaynağı olarak Cesium ion

## Durum

Kabul edildi (2026-12-27)

## Bağlam

- 2D harita (Leaflet) irtifayı göstermez. Bir İHA'nın araziye, bölge hacmine ya da başka bir İHA'ya dikeyde ne kadar yakın olduğu haritada okunamıyordu.
- Arayüzün derleme adımı yoktur: düz HTML/JS dosyalarıdır, kütüphaneler sabit sürümle CDN'den gelir.
- 3D'nin gerçek arazi göstermesi gerekir; operasyon bölgesi dağlıktır (Elazığ).
- Sistem internet ya da arazi hizmeti olmadan da açılabilmelidir. Yanlış arazi, gerçek arazi gibi görünmemelidir.

## Karar

2D harita olduğu gibi kalır; 3D görünüm yanına **CesiumJS 1.148.1** ile eklenir. Arazi ve uydu görüntüsü **Cesium ion**'dan (Cesium World Terrain) gelir. Ayrıntılı tasarım: [3d-gorunum.md](../design/3d-gorunum.md).

### Yükleme

- Cesium sayfa açılışında yüklenmez; ilk kez 3D'ye geçilince jsDelivr'den eklenir. 2D kullananlara maliyeti yoktur.
- Sürüm sabittir ve elle yükseltilir. Paket (açılmış hâli 81 MB) depoya kopyalanmaz.

### Arazi kaynağı ve düşüş sırası

| Sıra | Arazi | Görüntü | Ne zaman |
|---|---|---|---|
| A | Cesium World Terrain (ion) | ion uydu görüntüsü | `.env`'de `CESIUM_ION_TOKEN` varsa |
| B | Düz | OpenStreetMap | Token yoksa ya da ion'a ulaşılamazsa |
| C | Düz | Cesium ile gelen NaturalEarthII | OpenStreetMap'e de ulaşılamazsa |

- Düz arazide ekranda kalıcı bir "arazi yok" uyarısı durur.
- Cesium'un gömülü varsayılan token'ı kullanılmaz. Token yoksa ion'a istek gitmez.

### Token

- Yalnız `.env`'den okunur, arayüze `GET /api/ui/config` ile verilir; loga ve hata metnine yazılmaz.
- Tarayıcı token'ıdır, oturum açan herkes görebilir. Koruma ion tarafındadır: yalnız `assets:read` kapsamı ve "Allowed URLs" listesi.

### Yükseklik dayanağı

Cesium yüksekliği WGS84 elipsoidine, telemetrideki `altMsl` deniz seviyesine göredir; aradaki fark Elazığ'da yaklaşık 30 m'dir. Bu yüzden İHA'lar `home noktasının Cesium arazisindeki yüksekliği + altRel` ile çizilir.

## Değerlendirilen alternatifler

1. **Leaflet haritasını eğmek ya da irtifayı yalnız yazıyla göstermek.** En ucuz yoldu, ancak Leaflet arazi ve hacim çizmez; irtifa ilişkisi yine okunamazdı. Bu yüzden seçilmedi.
2. **2D'yi de Cesium'a taşımak.** Tek harita motoru kalırdı, ancak çalışan ve test edilmiş Leaflet kodunun yeniden yazılması gerekirdi ve 2D kullanan operatör de Cesium'un belleğini öderdi. Bu yüzden seçilmedi.
3. **Kendi arazi karolarımızı üretip core'dan sunmak (SRTM/Copernicus).** İnternetsiz gerçek arazi verirdi, ancak karo üretimi, veri lisansı ve depolama ayrı bir iştir. İlk sürüm için seçilmedi, sonraki işler arasındadır.
4. **ion dışı uydu görüntüsü (Esri World Imagery, Sentinel-2 cloudless).** Kullanım koşulları doğrulanmadığı için eklenmedi.

## Sonuçlar

### Olumlu

- İrtifa, bölge hacimleri, çarpışma silindirleri ve arazi aynı sahnede görünür; canlı ve tekrar aynı çizimi kullanır.
- Token ya da ion olmadan da 3D açılır, eksik olan açıkça yazılır.
- 2D görünümün davranışı ve yükü değişmez.

### Olumsuz / bedeller

- İki harita motoru yönetilir; yeni bir harita katmanı iki yerde çizilir.
- Gerçek arazi internete, ion hesabının kotasına ve kullanım koşullarına bağlıdır.
- 3D, tarayıcıda belirgin bellek ve GPU kullanır. Bir saatlik bellek ölçümü ve harici ekran kartında kare hızı henüz ölçülmedi.
- Uzak noktalarda otopilotun arazisi ile Cesium arazisi arasında birkaç metre fark kalabilir.
