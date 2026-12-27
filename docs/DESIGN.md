# OTONOM-C3 Arayüz Tasarım Rehberi

Bu dosya, OTONOM-C3 operatör arayüzünün (`core/src/main/resources/static/`) nasıl görünmesi ve davranması gerektiğini tanımlar. Arayüzde yapılan her değişiklik bu rehbere uymalıdır. Rehberle çelişen bir istek gelirse önce çelişkiyi belirt.

Hedef: savunma ve havacılık komuta-kontrol (C2/C3) yer istasyonlarının sakin, yoğun ve hataya dayanıklı ekran dili; bunu modern geliştirici panellerinin rafine görsel diliyle (nötr grafit gri zemin, tek mavi vurgu, ince çizgiler, büyük harfli komut etiketleri) birleştirmek. Öncelik sırası değişmez: önce operatörün **uzun vardiyada, stres altında, yanlış okumadan** karar vermesi, sonra görünüm.

Referanslar (ilke düzeyinde, birebir kopya değil):
- **ISA-101**: yüksek performanslı HMI. Normal durum sade ve nötr; renk sadece anormal durum için.
- **ISA-18.2**: alarm yönetimi. Onay (ack) ile kapanma (clear) ayrı; alarm önceliklendirmesi.
- **MIL-STD-1472**: insan faktörleri, okunabilirlik, kontrol yerleşimi.
- **MIL-STD-2525 / NATO APP-6**: harita sembolojisi (dost/düşman/bilinmeyen, hava aracı).

Görsel dil, koyu ve veri yoğun geliştirici panellerinden esinlenmiştir; hiçbir gerçek markanın adı, logosu veya kimliği kullanılmaz (bkz. bölüm 8).

---

## 1. Temel ilkeler

1. **Sessiz normal, yüksek sesli anormal.** Her şey yolundayken ekran nötr gri tonlarda, neredeyse tek renkli olmalı. Göze batan her renk bir şey anlatmalı: uyarı, kritik durum, seçim. Dekoratif renk, gradyan, parlama yok.
2. **Önce durum, sonra detay.** Operatör 2 saniyede "filo iyi mi?" sorusunu cevaplayabilmeli: üst şerit + İHA listesindeki durum noktaları + alarm rozeti. Ayrıntı ancak tıklayınca.
3. **Harita kutsaldır.** Ekranın en az %70'i harita. Paneller kenarlarda, yarı saydam ve kapanabilir. Hiçbir panel haritanın merkezini kalıcı olarak kapatmaz. %70 kuralı çekmece kapalıyken geçerlidir; çekmece geçici bir paneldir.
4. **Tehlikeli eylem iki adım.** Havalan, Eve dön, İniş, Motoru kapat, görev ve operasyon başlat/iptal: önce seçim, sonra açık metinli onay ("IHA-2 60 m'ye havalanacak"). Onay butonu eylemin adını taşır ("HAVALAN"), "Tamam" değil.
5. **Neden pasif?** Kullanılamayan her kontrol, sebebini yanında ya da tooltip'te söyler. Sessizce gri buton yok.
6. **Bayat veri belli olur.** Bağlantı gecikmeli veya kayıpsa o İHA'nın tüm değerleri soluklaşır (opacity 0.5) ve "son veri: 12 sn önce" yazar. Eski veri asla canlı veri gibi görünmez.
7. **Tutarlılık.** Aynı kavram her yerde aynı renk, aynı ikon, aynı kelime. İHA rengi listede, izde, kartta, görevde aynı.
8. **Tek birincil eylem.** Bir panelde aynı anda yalnız bir buton dolgulu (birincil) olur; diğerleri hayalet veya çerçeveli. Operatör neye basacağını aramaz.

## 2. Renk sistemi (koyu tema, varsayılan)

Palet "Grafit": hafif maviye çalan nötr griler ve tek mavi vurgu; yoğun veri panellerinde yaygın olan gri + mavi düzeninin tonları (Blueprint tarzı). Gerekçe:
- **Zemin anlam taşımaz (ISA-101).** Renksiz zeminde göze çarpan tek şey durum renkleridir; renkli bir zemin ise uyarı ve kritik renklerin algısını kaydırır.
- **Vurgu durumla karışmaz.** Mavi yalnız seçim, odak ve bağlantıdır; yeşil, turuncu ve kırmızıdan uzaktır.
- **Uzun vardiya.** Zemin saf siyah, yazı saf beyaz değildir; ana ve ikincil yazı `--bg-0`, `--bg-1` ve `--bg-2` üstünde en az 4,5:1'dir.

Tüm renkler `:root` üzerinde CSS değişkeni olarak tanımlanır; kodda doğrudan hex yazılmaz.

### Zemin ve metin
| Token | Değer | Kullanım |
|---|---|---|
| `--bg-0` | `#111418` | Uygulama arka planı (grafit) |
| `--bg-1` | `#1c2127` | Panel, çekmece, kart |
| `--bg-2` | `#252a31` | Panel içi bölüm, hover, seçili satır zemini |
| `--line` | `#2f343c` | Kenarlık, ayraç (1 px) |
| `--text-1` | `#f6f7f9` | Ana metin (saf beyaz değil, göz yormaz) |
| `--text-2` | `#abb3bf` | İkincil metin, etiket |
| `--text-3` | `#738091` | Pasif, devre dışı |
| `--ghost` | `rgba(255,255,255,0.08)` | Hayalet buton zemini, hover dolgusu |

### Vurgu
| Token | Değer | Kullanım |
|---|---|---|
| `--accent` | `#4c90f0` | Seçim çizgisi, odak halkası, seçili sekme |
| `--accent-text` | `var(--accent)` | Vurgu rengindeki metin (bağlantı); açık temada `var(--accent-strong)` |
| `--accent-strong` | `#2d72d2` | Vurgulu dolgu (seçili rozet, aktif operasyon durumu); üstünde beyaz metin |
| `--primary-fill` | `#f6f7f9` | Birincil buton zemini (koyu temada açık buton) |
| `--primary-text` | `#111418` | Birincil buton metni |
| `--brand-lime` | `#c2ef4e` | Yalnız üst şeritteki süren (aktif ya da duraklatılmış) operasyonun adı etiketi (bkz. bölüm 5). Başka hiçbir yerde kullanılmaz. |

### Durum (anlamı sabit, değiştirilmez)
| Token | Değer | Kullanım |
|---|---|---|
| `--ok` | `#3fb950` | Çevrimiçi, başarılı komut |
| `--warn` | `#d29922` | Uyarı alarmı, gecikmeli bağlantı, duraklatılmış operasyon |
| `--crit` | `#f85149` | Kritik alarm, kayıp bağlantı, yasak bölge ihlali |

### Harita bölgeleri
| Token | Değer | Kullanım |
|---|---|---|
| `--zone-perm` | `#b62324` | Kalıcı yasak bölge (dolgu %18 opaklık) |
| `--zone-temp` | `#d29922` | Geçici bölge |
| `--zone-mission` | `#a371f7` | Görev bölgesi |

Kurallar:
- `--ok` yeşili **sadece** durum noktalarında ve başarı bildiriminde. Büyük yeşil alan yok; normal durum nötr tonlarla anlatılır.
- `--crit` kırmızısı sadece gerçekten kritik şeyler için. Kırmızı buton yok; tehlikeli eylem butonu nötrdür, onay adımında kırmızı kenarlık alır.
- `--brand-lime` ekranda **en fazla bir yerde** görünür ve hiçbir zaman durum anlatmaz (yeşil "iyi" ile karışmasın diye metin değil, koyu metinli etiket zemini olarak kullanılır).
- Kritik alarm **onaylanana kadar** yanıp söner (1 Hz, yumuşak opaklık geçişi). Onaylanınca sabit kalır. Başka hiçbir şey yanıp sönmez.
- İHA renkleri (iz/ikon) durum renkleriyle ve vurgu mavisiyle karışmamalı: turkuaz, camgöbeği, açık mavi, pembe, açık yeşil-sarı tonlarından seç; saf kırmızı/turuncu/yeşil ve `--accent` mavisi İHA rengi olamaz (`--uav-1` bu yüzden turkuaz `#14b8a6`).
- Gölge yok; derinlik kenarlık (`--line`) ve zemin tonu farkıyla verilir.

### Açık tema
Aynı token adlarıyla `:root[data-theme="light"]` altında:
`--bg-0 #f6f7f9`, `--bg-1 #ffffff`, `--bg-2 #edeff2`, `--line #dce0e5`, `--text-1 #1c2127`, `--text-2 #5f6b7c`, `--text-3 #8f99a8`, `--ghost rgba(28,33,39,0.06)`, `--accent #2d72d2`, `--accent-text var(--accent-strong)`, `--accent-strong #215db0`, `--primary-fill #1c2127`, `--primary-text #ffffff`. Durum ve bölge renkleri aynı kalır.

Durum renkleri açık zeminde metin olarak 4.5:1 kontrastı tutturamaz; metin olarak kullanıldıklarında türevleri kullanılır. Dolgu, kenarlık, şerit ve noktada her iki temada da `--warn` / `--crit` kullanılır.

| Token | Koyu tema | Açık tema | Kullanım |
|---|---|---|---|
| `--warn-text` | `var(--warn)` | `color-mix(in srgb, var(--warn) 55%, var(--text-1))` | Uyarı rengindeki metin (uyarı rozeti, `SİMÜLASYON` etiketi) |
| `--crit-text` | `var(--crit)` | `color-mix(in srgb, var(--crit) 70%, var(--text-1))` | Kritik renkteki metin (kritik rozet, hata metni, kritik batarya değeri) |

### Ölçülen kontrast
WCAG oranı; sınır 4,5:1. `UiDesignTest` bu değerleri `map.css`'ten hesaplayıp denetler.

| Yazı | Koyu: `--bg-0` / `--bg-1` / `--bg-2` | Açık: `--bg-0` / `--bg-1` / `--bg-2` |
|---|---|---|
| `--text-1` | 17,23 / 15,11 / 13,47 | 15,11 / 16,20 / 14,06 |
| `--text-2` | 8,73 / 7,66 / 6,83 | 5,05 / 5,41 / 4,70 |
| `--warn-text` | 7,32 / 6,42 / 5,72 | 5,25 / 5,63 / 4,89 |
| `--crit-text` | 5,51 / 4,83 / **4,31** | 5,08 / 5,45 / 4,73 |
| `--accent-text` | 5,76 / 5,06 / 4,51 | 6,01 / 6,45 / 5,60 |

- Koyu temada `--crit-text`, `--bg-2` üstünde sınırın altındadır; durum rengi değiştirilmez, **zemin değiştirilir**: kritik yazı taşıyan kutucuk, rozet ve hata satırı `--bg-1` zemin alır.
- `--text-3` yalnız pasif ve devre dışı öğeler içindir; 4,5:1 aranmaz.

## 3. Tipografi

- Arayüz metni: **Rubik** (Google Fonts; 400, 500, 600, 700). Gövde 13 px, satır yüksekliği 1.5. Başlık 14-16 px, 500. Bu bir operasyon ekranıdır: pazarlama sitelerindeki büyük başlık boyutları kullanılmaz, 20 px üstü yazı yok.
- **Etiketler ve butonlar büyük harf:** butonlar 12 px / 700, etiketler (`İRTİFA`, `BATARYA`) 11 px / 600, ikisinde de `letter-spacing: 0.02em`. Bu "konsol" ritmi arayüzün imzasıdır.
- Durum rozetleri ve mikro etiketler (sol ray etiketleri dahil): 10 px / 600, büyük harf, `letter-spacing: 0.025em`.
- Sayısal telemetri, koordinatlar, saatler ve olay günlüğü: **JetBrains Mono** (Google Fonts), `font-variant-numeric: tabular-nums`. Değer değişirken genişlik oynamaz.
- Birim her zaman değerin yanında, daha soluk: `120` `m`. Ondalık hassasiyet sabit: irtifa 0 ondalık, hız 1 ondalık, koordinat 6 ondalık.
- Cümleler normal yazılır; büyük harf yalnız buton, etiket ve rozetlerde. Türkçe büyük harf dönüşümü `text-transform` yerine `toLocaleUpperCase('tr-TR')` ile yapılır (i → İ).

## 4. Yerleşim

```
┌──────────────────────────────────────────────────────────────┐
│ ÜST ŞERİT: OTONOM-C3 · [ŞAFAK] T+00:14:32 · UTC/yerel saat · │
│            SİMÜLASYON · bağlantı · alarm rozeti · kullanıcı   │
├────┬─────────────────────────────────────────────────────────┤
│ R  │                                             [2D | 3D]    │
│    │                                         ┌──────────────┐ │
│ A  │ ┌ çekmece ┐                             │ alarm yığını │ │
│ Y  │ │ (340px) │          HARİTA             └──────────────┘ │
│    │ └─────────┘                                              │
│    │           ┌──── seçili İHA kartı (alt orta) ────┐        │
└────┴───────────┴─────────────────────────────────────┴────────┘
```

- 8 px ızgara; boşluklar 2/4/8/12/16/24/32.
- Köşe yarıçapı: 4 px (rozet, etiket), 6 px (giriş kutusu), 8 px (buton, açılır liste), 12 px (kart, çekmece, alarm kartı).
- Panel arka planı `--bg-1` %92 opaklık + `backdrop-filter: blur(8px)`, 1 px `--line` kenarlık. Gölge yok.
- Haritanın sağ üstünde parçalı `2D | 3D` geçişi, 3D'de altında kamera seçici durur; alarm yığını bunların altından başlar.
- Ekran genişliği 1366 px'te her şey sığmalı; 1920 px'te ferah görünmeli.

## 5. Bileşenler

### Butonlar
Hepsi büyük harf, 12 px / 700, `letter-spacing: 0.02em`, yükseklik 32 px, köşe 8 px, ikon + kısa fiil.
- **Birincil:** `--primary-fill` zemin, `--primary-text` metin. Panelde tek. Basılıyken zemin %90 opaklığa iner.
- **Hayalet:** `--ghost` zemin, `--text-1` metin, kenarlık yok. Hover'da `--bg-2`.
- **Çerçeveli:** şeffaf zemin, 1 px `--line` kenarlık, `--text-1` metin.
- **Pasif:** `--text-3` metin, `--ghost` zemin, `cursor: not-allowed`, sebebi tooltip'te (ilke 5).
- **Onay adımındaki tehlikeli buton:** birincil stil + 1 px `--crit` kenarlık. Zemin kırmızı olmaz.

### Rozetler (durum etiketleri)
10 px / 600 büyük harf, köşe 4 px, iç boşluk 2px 6px.
- Nötr: `--bg-2` zemin, `--text-2` metin (`TAKEOFF`, `PLANLANDI`, `TAMAMLANDI`).
- Vurgu: `--accent-strong` zemin, beyaz metin (`AKTİF` operasyon).
- Uyarı/kritik: şeffaf zemin (kritikte `--bg-1`), `--warn` / `--crit` kenarlık ve metin (`DURAKLATILDI`, `ARMED`, `İPTAL`).

### Üst şerit
Sol: ürün adı (büyük harf, 13 px / 700, geniş harf aralığı). Orta: süren operasyonun adı **lime etiketi** içinde (`--brand-lime` zemin, `--bg-0` metin, 4 px köşe, büyük harf) + mono T+ sayacı (`T+00:14:32`). Operasyon duraklatılınca etiket yerinde kalır, yanına `--warn` kenarlıklı `DURAKLATILDI` rozeti gelir ve T+ sayacı görünmeye devam eder (sayaç başlangıçtan beri geçen süreyi gösterir, duraklatma onu durdurmaz). Aynı anda birden fazla operasyon sürüyorsa önce aktif olan, sonra duraklatılmış olan gösterilir; diğerlerinin sayısı sayacın yanına `+1` gibi yazılır. Süren operasyon yoksa bu alan görünmez. Ardından UTC ve yerel saat (mono). Sağ: `SİMÜLASYON` etiketi (sadece sim profili, `--warn` kenarlıklı rozet), sunucu bağlantı noktası, alarm rozeti (sayı; kritik varsa `--crit` dolgu), 1 px çizgiyle ayrılmış kullanıcı kutusu: ad, nötr rol rozeti, hayalet `ÇIKIŞ`. 1500 px ve altında orta bölüm, yanların bıraktığı boşlukta ortalanır; ad ve bağlantı kesilmez.

### Giriş sayfası
`login.html`: ortada tek kart (en çok 360 px, `--bg-1`, 1 px `--line`), seçili temada. KULLANICI ADI, PAROLA, tek birincil `GİRİŞ` (40 px yükseklik). Hata kartın içinde, `--crit-text` ile ve ne yapılacağını söyleyerek; hatadan sonra parola silinir ve odak oraya gider.

### Roller
- Rolün izin vermediği düğme **gizlenmez, pasiftir** ve sebebini söyler: `Bu işlem için ONAYLAYICI rolü gerekir`. Rol sebebi öteki sebeplerden önce gelir. Operasyon ayrıntısında sebep düğmelerin altında da yazar.
- Yalnız YÖNETİCİ'nin gördüğü tek şey raydaki `KULLANICI` çekmecesidir: liste (ad, rol rozeti, `PASİF`/`KİLİTLİ`), seçilince rol, pasifleştirme, parola sıfırlama. Her değişiklik onay kutusu ister ve açık oturumların kapanacağını söyler.

### İHA listesi satırı
`● IHA-2  ▬  AUTO  98 m  22 m/s  %76  ⚠` tek satır. Durum noktası bağlantıyı, son sütun en yüksek aktif alarm seviyesini gösterir. Seçili satır `--bg-2` zemin ve sol kenarda 2 px `--accent` çizgi.

### Seçili İHA kartı
- Genişlik en fazla 720 px; dar ekranda haritanın serbest kısmına sığacak kadar daralır.
- Üst satır: İHA rengi şeridi, ad, mod rozeti, arm durumu (`ARMED` kritik rozet / `SAFE` nötr rozet), varsa operasyon adı (nötr metin).
- Telemetri kutucukları (mono): İRTİFA, HIZ, YÖN, BATARYA (çubuk; %30 altı `--warn`, %15 altı `--crit`; havadayken aynı satırın sağında küçük `Dönüş: %18`, eve dönüp inmek için gereken batarya: normalde `--text-2`, bingo yaklaşınca `--warn-text`, bingoda `--crit-text`; gereken kalanı açıkça aşınca yüzde yerine `EVE ULAŞAMAZ` (`--crit-text`, 600); ayrıntı tooltip'te), GPS (fix + uydu), BAĞLANTI (yaş). Kutucuk `--bg-2` zemin, 8 px köşe; içinde kritik yazı varken `--bg-1` zemin ve `--line` kenarlık (bölüm 2, kontrast). Değer bayatsa kutucuk soluklaşır.
- Simülasyonda (yalnız sim profili) İHA'da açık bir arıza enjeksiyonu varsa üst satırda ve listedeki satırında `--warn` kenarlıklı rozet: `SİM ARIZASI: BOŞALTMA` (birden fazlaysa `+N`; hepsi tooltip'te). Arıza yoksa rozet görünmez.
- **Mini uçuş göstergeleri**: yön şeridi (pusula bandı) ve irtifa/hız sayısal kutuları. Yapay ufuk sade, iki tonlu (gök/yer mavi-gri tonları), dekorsuz.
- Çarpışma riski: İHA'nın etkin çarpışma riski alarmı varken telemetri kutucuklarının altında tek satır `Çarpışma riski: IHA-2 · 18 sn` (öbür İHA ve en yakın yaklaşmaya kalan süre; seviye renginde metin, `--warn-text` / `--crit-text`). Yaklaşma geçilince `· geçiyor`, canlı yayın yokken saniyesiz. Birden fazla çift varsa en acili ve `(+N)`. Alarm yokken satır hiç yer kaplamaz.
- Görev ilerleme: `Şafak Operasyonu · 4/12` + 2 px ince çubuk (`--accent`).
- Komut sırası: birincil eylem (bağlama göre HAVALAN ya da GÖREV) birincil buton; diğerleri hayalet buton.

### Alarm kartı
`--bg-1` zemin, 12 px köşe, sol kenarda seviye renginde 3 px şerit, başlık (`IHA-3 · Yasak bölge ihlali`), tek satır detay, süre (mono), ONAYLA (hayalet buton). Onaylanmamış kritik yanıp söner. En fazla 3 kart görünür; fazlası `+N`.
- **İki İHA'lık alarm (çarpışma riski):** başlık `IHA-1 ↔ IHA-2 · Çarpışma riski 18 sn`; saniye canlı yayından gelir (mono, tabular), yaklaşma geçilince `· geçiyor`, yayın yoksa ya da veri bayatsa saniye yazılmaz (eski saniye canlıymış gibi gösterilmez). Detay satırı canlı mesafeler: `Şu an 790 m / 6 m · en yakın 35 m yatay, 5 m dikey`; yayın yoksa kayıtlı mesaj; alarmın açılış metni tooltip'te. Bayat veride detay soluklaşır ve `son veri: 6 sn önce` yazar. Başlığa tıklama iki İHA'yı birlikte kadraja alır ve küçük numaralı İHA'yı seçer. Alarm her iki İHA'nın listedeki alarm sütununda ve kritik halkasında görünür.
- **Geçti, onay bekliyor:** kritik olmuş bir çarpışma riski alarmı onaylanmadan kapanırsa kart kaybolmaz; soluk, yanıp sönmeden ve seviye yerine `GEÇTİ` yazarak listenin sonunda kalır, ONAYLA ile gider. Rozet sayısına ve İHA'ların alarm sütununa girmez. Sayfa yeniden yüklenince son 1 saatte kapanmış, son seviyesi kritik olanlar geri gelir. Bu kural yalnız çarpışma riski alarmı içindir.

### Bildirim (toast)
Sağ alt, 4 sn, tek satır, `--bg-1` zemin + `--line` kenarlık. Komut sonuçları: `PENDING` gri nokta, `ACCEPTED` yeşil nokta, hata kırmızı nokta + sebep metni (kısaltılmadan).

### Onay kutusu
Panel içinde, eylemin hemen altında açılır (modal ve `window.confirm` yok). `--bg-2` zemin, 8 px köşe. Metin eylemi ve hedefi söyler; butonlar: eylemin adı (birincil, `--crit` kenarlıklı) + VAZGEÇ (hayalet). Esc vazgeçer.
- **Komut öncesi çakışma uyarısı** (GOTO, görev ata/başlat, operasyon başlat; `docs/design/carpisma-uyarisi.md` 3.7): hedef havadaki başka bir İHA'nın hedefine ya da bekleme dairesine yakınsa onay metninin altında her uyarı bir satır, `--warn-text` (`Çakışma uyarısı: IHA-2'nin bekleme dairesine 40 m, aynı irtifa`). Komutu engellemez: eylemin düğmesi yerinde ve birincil kalır; yanına çerçeveli `+30 M İRTİFAYLA GÖNDER` gelir. +30 m de yetmeyen İHA'lar ayrı satırda söylenir. Uyarı yoksa satır ve düğme yer kaplamaz.

### Onay, saatli başlatma ve rapor
Kurallar `docs/design/saatli-operasyon.md`'de.
- **Operasyon düğmeleri** duruma göre görünür; panelin birincili sıradaki adımdır (ONAYA GÖNDER, ONAYLA, BAŞLAT, DEVAM). Red, onay kutusunda RED SEBEBİ ister; boşken düğme pasiftir ve sebebini söyler. Adımı kimin attığı oturumdan bilinir, sorulmaz.
- **Saatli operasyon** ayrıntısında planlanan zaman, mono geri sayım ve geçmeyen kontroller (`--warn-text`, satır satır). Zamanı geçen ya da kontrolü geçmeyen operasyon ayrıca kırmızı noktalı bildirim verir.
- **BAŞLAT onayı:** kontroller geçince haritanın üst ortasında küçük panel (360 px): geri sayım, eylem metni, çakışma uyarıları, BAŞLAT (birincil, `--crit` kenarlık), AYRINTI, KAPAT. Odağı kendiliğinden almaz (Enter ile yanlışlıkla kalkış olmaz).
- **Rapor sayfası** (`report.html`): seçili temada kart ve tablolar; yazdırmada her zaman açık tema, A4. Tek birincil YAZDIR / PDF.

### Uçuş tekrarı
Kayıtlı bir operasyon canlı haritanın yerinde oynatılır; canlıyla karışmaması esastır (`docs/design/3d-gorunum.md` 6.1-6.2).
- **Üst şerit:** canlı operasyonun etiketinden sonra vurgu rozeti `TEKRAR` + mono `21:14:32 · T+00:14:32`. Tekrar edilen operasyon lime almaz, süren operasyon olsa bile.
- **Şerit** (haritanın üstünde, 40 px, `--bg-1`): `Tekrar: Şafak Operasyonu · 26.12.2026`, yanında canlı veri olmadığı ya da kaydın neden gelmediği; sağda hayalet `CANLIYA DÖN`.
- **Zaman çubuğu** (haritanın altında, 56 px, panel zemini): `OYNAT`/`DURAKLAT` (birincil), `−10 SN`, `+10 SN`, hız `×1 ×4 ×10`, mono saat, çubuk. Çubukta duraklatmalar, yüklenen kısım ve 2 px `--accent` oynatma başı; üstünde 2×12 px işaretler: alarm seviye renginde, durum değişikliği ve (Katmanlar'dan açılırsa) komut nötr. İşaret olaydan 5 sn önceye gider ve duraklatır.
- Komut veren düğmeler pasiftir: `Tekrar modunda komut verilemez — CANLIYA DÖN`. Canlı alarmlar görünmeye ve onaylanmaya devam eder, kartları nötr `CANLI` rozeti taşır.
- Kaydedilmeyen değer `—`. Bayatlık tekrarın kendi saatine göredir; 10 sn'den uzun boşlukta `veri yok: 24 sn`. Tekrardaki alarm yanıp sönmez.

### 3D görünüm
- `2D | 3D` ve `SERBEST | TAKİP | TEPEDEN` parçalı düğmelerdir: seçili parça `--bg-2` zemin ve `--accent` alt çizgi, dolgu yok. Pasif parça sebebini söyler.
- NOKTAYA GİT hedefi ve yeni görev noktası 3D'de araziye tıklanarak seçilir; onay kutusu 2D'dekiyle aynıdır. Arazi verisi yoksa pasiftir ve sebebini söyler. Bölge çizimi ile görev noktasını taşıma, silme ve irtifasını değiştirme 2D'de yapılır.
- 3D'nin göstermediği her şey sol üstte kalıcı, soluk bir notla yazılır: `Arazi yok: irtifalar home'a göre`, çizilmeyen katmanlar, bilinmeyen kalkış noktası.

### Giriş kutuları
`--bg-0` zemin, 1 px `--line` kenarlık, 6 px köşe, 13 px metin, iç boşluk 6px 10px. Odakta 2 px `--accent` halka.

### Olay günlüğü
Satır başına tek olay, üç sütun: mono zaman (`14:32:07`), İHA etiketi (mono, ayrı sütun; operasyonun bütünüyle ilgili olayda boş), Türkçe özet; altında, olayı bir kullanıcı yaptıysa adı (11 px, `--text-2`). `INFO` ve `WARN` satırlarında özet tek satırdır; sığmayan kısım "…" ile kesilir, tam metin tooltip'te (`title`) görünür. `ERROR` satırları kısaltılmaz: hata ve sebep tam yazılır, gerekirse alt satıra kayar. Satırlar arasında 1 px `--line`. `ERROR` önem derecesindeki satırlarda (komut reddedildi, başarısız, süresi doldu, zaman aşımı) solda 2 px `--crit` şerit; `WARN` (ertelendi, atlandı) ve `INFO` satırları renksizdir. Başka renk yok.

## 6. Harita sembolojisi

- İHA ikonları **MIL-STD-2525 / APP-6 tarzı**: dost unsurlar için mavi çerçeveli hava sembolü (milsymbol kütüphanesi; jsDelivr'den sabit sürümle yüklenir). Katmanlar'da "Askerî semboloji / Basit ikon" seçimi.
- Sembolün yanında etiket bloğu (mono, küçük, `--bg-1` %85 zemin): `IHA-2 / 098m / 22` (ad / irtifa / hız). Yön, sembolden çıkan kısa bir hız vektörü çizgisiyle (uzunluk = 30 sn'lik yol) gösterilir. Bu vektör öngörülü yasak bölge tahminiyle aynı mantık.
- İzler: İHA renginde, zamanla soluklaşan çizgi.
- Bölgeler: kalıcı koyu kırmızı dolgu + kilit simgesi; geçici turuncu kesikli; görev mor kesikli; etkin olmayan gri kesikli. Otopilot sınırları ince siyah/beyaz kesikli.
- Tahmini düşme noktası: yalnız İHA eve ulaşamazken (core `returnBattery.impactPoint`). İHA'dan noktaya `--crit` kesikli çizgi, noktada `--crit` X, kesikli belirsizlik dairesi (çok düşük dolgu) ve mono etiket `Tahmini düşme ±300 m`; seçili İHA'da etiket mesafe, süre ("yaklaşık 2 dk 10 sn sonra") ve içine düştüğü yasak bölgeyi de söyler. "Tahmini" kelimesi hiç düşmez. Normal durumda hiçbir şey çizilmez.
- Çarpışma riski: yalnız iki İHA'nın etkin çarpışma riski alarmı varken (core `/topic/conflicts`). İki İHA arasında seviye renginde (`--warn` / `--crit`) 1,5 px düz çizgi, ortasında mono etiket `790 m · Δ6 m` (anlık yatay mesafe ve irtifa farkı). En yakın yaklaşmaya daha varken her İHA'dan tahmini konumuna seviye renginde kesikli çizgi, iki tahmini konumun ortasında içi boş eşkenar dörtgen (◇; düşme noktasının X'iyle karışmasın diye) ve mono etiket `Tahmini yaklaşma 18 sn · 35 m / 5 m`. Yaklaşma geçilince kesikli çizgiler ve ◇ kalkar, yalnız iki İHA arasındaki çizgi kalır. Bayat veride çizim soluklaşır ve etikete `son veri: 6 sn önce` eklenir. Yanıp sönme, dolgu ve animasyon yok. "Tahmini" kelimesi hiç düşmez. Normal durumda hiçbir şey çizilmez.
- Rota ve görev: aktif bacak düz, gelecek bacaklar kesikli, tamamlanan bacaklar soluk. Yol noktaları numaralı küçük daireler.
- 3D'de aynı semboller ve etiketler kullanılır. Yakında (3 km altı) İHA nötr gri uçak modelidir: çevresinde İHA renginde 1 px, seçiliyken 2 px `--accent` çizgi. Uzakta askerî sembol, 30 km'den sonra nokta. İHA'dan yere ince dikey çizgi iner. Arazi arkasındaki İHA %50 soluk sembolle ve etikette `(arazi arkasında)` ile görünür. Yıldız, güneş, atmosfer ve gölge yok; zemin `--bg-0`.
- 3D'de bölgeler tabandan tavana hacimdir: bölge renginde %18 dolgu, kenarlar 2D'deki çizgiyle. Tavanı olmayan bölge 1500 m'ye kadar çizilir, üst kenarı yoktur ve etiketi `Tavan yok` der.
- 3D'de çarpışma riskinde, yalnız alarm varken, iki İHA'nın çevresinde koruma silindiri: UYARI'da `--warn`; KRİTİK'te içte `--crit`, dıştaki kesikli; dolgu %8. Katmanlar'daki "Koruma silindirleri: her zaman" (varsayılan kapalı) alarmsızken nötr `--text-3` kenar çizer, dolgu yok.
- 3D'de RTL: home'dan RTL irtifasına soluk çizgi ve o irtifada bekleme yarıçapında halka, İHA renginde %40, etiket `RTL 130 m`. Bilinmiyorsa halka yok, kartta `RTL bilinmiyor`.
- 2D'de koyu temada harita karoları soluk, düşük kontrastlı ve nötr ya da hafif mavi-gri tonlu olmalı (CSS filtresi `--tile-filter`); açık temada da doygunluk düşüktür; haritadaki renkler semboloji ile yarışmamalı.
- 3D'de görüntünün rengini operatör seçer: Katmanlar'da "Arazi rengi: `DOĞAL` | `SÖNÜK`" (değerler `scene-logic.js` `IMAGERY_LOOK`). Seçim tarayıcıda hatırlanır; 2D karoları etkilemez.
  - `DOĞAL` (varsayılan): görüntü kendi renkleriyle; açık temada hiç değiştirilmez, koyu temada yalnız parlaklığı biraz düşer (0,85). Gerekçe: 3D, araziyi tanımak için açılır; orman, su, tarla ve yerleşim en çabuk gerçek renginden ayırt edilir.
  - `SÖNÜK`: doygunluğu ve kontrastı düşük, zemin rengine karışan görüntü. Gerekçe: ISA-101'in kontrol odası yaklaşımında zemin sönük kalır, renk anormal duruma ayrılır; uzun süreli izlemede uyarı ve kritik renkleri araziyle yarışmaz.
  - `DOĞAL`'da bölge, rota, RTL, çarpışma ve düşme çizgileri iki yandan 1,5 px koyu konturludur (`--ink`, %75, iki temada da koyu); kesikli çizginin boşluklarında kontur daha soluktur, çizginin rengi baskın kalır. Etkin geçici bölgenin kenarı ayrıca 1 px kalındır. Gerekçe: `--warn` sarısı kuru toprakla, İHA renkleri tarlayla karışır; kontur çizginin rengini, yani anlamını değiştirmeden ayırır. `SÖNÜK`'te kontur yoktur.
  - Renkler ve semboller iki seçenekte de aynıdır. Etiketler kendi zeminini taşır, okunurlukları arazinin rengine bağlı olmaz.

## 7. Etkileşim ve hareket

- Animasyon sadece durum geçişi için: 120-180 ms, `ease-out`. Kayan, zıplayan, parlayan efekt yok.
- Her etkileşimli öğenin görünür odak halkası var (`--accent`, 2 px).
- Klavye: `Esc` mod/çekmece kapat, `1-9` İHA seç, `F` filo, `G` görevler, `B` bölgeler, `O` operasyonlar, `A` alarmlar, `Space` seçili kritik alarmı onayla, `V` 2D/3D. Yalnız 3D'de: `C` sıradaki kamera, `Esc` takibi bırakır. Yalnız uçuş tekrarında: `P` oynat/duraklat, `←`/`→` 10 sn (`Shift` ile 60 sn), `[`/`]` hız.
- Harita üzerindeki paneller tıklama ve kaydırmayı haritaya geçirmez.

## 8. Yapılmayacaklar

- Gradyan, neon parlama, yıldız alanı dokusu, maskot/çıkartma illüstrasyonları, el çizimi süs çizgileri, cam efektinin abartısı, "bilim kurgu" süslemeleri, animasyonlu radar taraması.
- Emoji, karikatürize ikon. İkonlar tek renkli çizgi ikon (ör. Lucide), 16/20 px.
- Gerçek şirketlerin (Baykar, ASELSAN, HAVELSAN, Anduril, Palantir, esinlenilen geliştirici araçları vb.) logo, marka adı, yazı tipi, renk kimliği veya ekranlarının birebir kopyası. Bu ilkeler genel sektör pratiğidir; görünüm bize ait olmalı.
- Bilgi taşımayan renk. `--brand-lime`'ı birden fazla yerde kullanmak. Aynı anda üçten fazla şeyin yanıp sönmesi (zaten sadece onaylanmamış kritik alarm yanıp söner).
- Pazarlama sitesi ölçüleri: 20 px üstü yazı, 32 px üstü bölüm boşluğu, büyük kart iç boşlukları.
- Metni kısaltıp anlamı kaybettirmek ("Err", "Rej"): hata ve sebep tam yazılır.

## 9. Kabul kontrol listesi (her arayüz değişikliğinde)

- [ ] Normal durumda ekranda yeşil/kırmızı/turuncu sadece durum noktalarında ve rozetlerde mi?
- [ ] `--brand-lime` en fazla bir yerde mi (süren operasyonun etiketi)?
- [ ] Her panelde en fazla bir birincil (dolgulu) buton mu var?
- [ ] Bayat veri soluk ve "son veri" yaşıyla mı gösteriliyor?
- [ ] Pasif her kontrol sebebini söylüyor mu?
- [ ] Tehlikeli her eylem açık metinli onay istiyor mu?
- [ ] 1366×768 ekranda harita en az %70 görünür mü? (%70 kuralı çekmece kapalıyken geçerlidir; çekmece geçici bir paneldir.)
- [ ] Koyu ve açık temada tüm metinler okunur kontrastta mı (en az 4.5:1)?
- [ ] Sayılar mono ve tabular mı, birimler yanında mı?
- [ ] Buton ve etiketler büyük harf mi, Türkçe "İ" doğru mu?
- [ ] Konsolda hata yok mu?
