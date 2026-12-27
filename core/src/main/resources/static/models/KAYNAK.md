# 3D uçak modeli: kaynak ve lisans

`ucak.glb`, 3D görünümde İHA'ları göstermek için kullanılır (`docs/design/3d-gorunum.md` 4.7).

| | |
|---|---|
| Özgün dosya | `Apps/SampleData/models/CesiumAir/Cesium_Air.glb` (586 652 bayt) |
| Kaynak | https://github.com/CesiumGS/cesium/tree/a6f0337f9fe56557c66cb7f6db0f0be422ed593e/Apps/SampleData/models/CesiumAir |
| Commit | `a6f0337f9fe56557c66cb7f6db0f0be422ed593e` (2020-02-03) |
| Özgün SHA-256 | `e72f627c5f0c9dc50726059703df55d74e634a32dbccb25b18f1783f913360b8` |
| `ucak.glb` SHA-256 | `46c79b8e1a1a17d9b494ed1fe5e0d4ede72024b17aa41e5b9fa60ed45807fd84` |
| Lisans | Apache License 2.0, metni: [LICENSE-APACHE-2.0.txt](LICENSE-APACHE-2.0.txt) |
| Bildirim | Copyright 2011-2026 CesiumJS Contributors |

## Yapılan değişiklikler (2026-12-27)

- Özgün gövde dokusunda (1024×1024 JPEG) kuyrukta ve burunda bir marka logosu, gövdede de mavi-yeşil marka boyası vardı.
  Bu doku dosyadan **tamamen çıkarıldı**; gövde malzemesi tek renk nötr açık gri oldu (`baseColorFactor` 0,604 doğrusal,
  yaklaşık sRGB 0,80). `docs/DESIGN.md` bölüm 8 gerçek markaların logo ve renk kimliğini yasaklıyor.
- Pervane dokusu (gri, bulanık pervane diski; logo yok) aynen duruyor.
- glTF `asset.copyright` alanına bu bildirim yazıldı.
- Geometri, eksenler ve canlandırmalar değişmedi.
