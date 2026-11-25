# 整卷观片：135 / 120 片基设计

观片台和项目送入观片台时共用同一套设置。先选择 135、120 或无片边，选定画幅后点「放到观片台」。整卷与散放照片共用同一张台面，可以整体移动、缩放或转动，也可以通过放大镜检查。135 齿孔和胶片袋各行之间透出台面。用底部工具切换正负片、改变每行张数。点「每行 N 张」可直接输入，或把整卷放在一行；片序、卷名和逐格裁切在「整卷设置」里。退出整卷仅收走这次观片的胶卷。片基、裁切和排布只作用于本次观片及整卷导出，单张照片和已保存的调色不变。

| 片基 | 观片画幅（沿走片方向 × 横跨片宽，mm） | 片边 |
| --- | --- | --- |
| 135 | 半格 17×24、全格 36×24、XPan 65×24 | 35 mm 片宽；双排连续齿孔 |
| 120 | 645 41.5×56、6×6 56×56、6×7 68.5×56、6×8 76×56、6×9 约 83×56、6×12 约 112×56、6×17 168×56 | 约 61 mm 片宽；两侧各约 2.5 mm，无齿孔，带模拟片号 |
| 无片边 | 3:2、4:3、5:4、1:1、16:9、65:24 | 只有画面和排版间隔 |

画幅名是类别。不同机型的实际曝光面积和帧间距会有小幅差异；例如 Fuji GW690 III 的标称是 6×9，手册给出的曝光面积是 56×82.6 mm。App 将该规格量化为 82.5×56 mm，帧间距和印字是用于观片的代表值。竖排会旋转整条胶片的几何，因此 645 和 135 半格在横排时呈竖格，竖排时呈横格。胶片袋可以按每行张数换行，选片数量不绑定到物理胶卷的可拍张数。

整卷观片可单独选择方角、圆角、耳形、肩形或折角，也可以使用按片幅决定的自动片门。片门轮廓在预览、JPEG 和 16 位 PNG 中共用，135/120 的齿孔规则不随轮廓改变。整卷日期后背可沿用各格、关闭或统一开启，日期印在下侧片边；可选液晶或点阵、年月日／月日年／日月年／日时:分。没有 EXIF 拍摄时间时不补造时分。XPan、6×12、6×17 的模拟模式不印日期。

相机机背可直接切换 135 全格与 XPan。按横竖握持显示 65:24 或 24:65 的裁切框。App 在冲印时从手机原片裁切宽幅；图库中的原片保持原尺寸。工作台选择 XPan 片幅也会切换至同一裁切比例。

- 实扫外观：[Colorcraft Lab 片边样张：135、120、6×6、645](https://www.colorcraftlab.com/sprocket-scans-film-borders)，[Contact Sheet：片边、胶卷和齿孔参考照片](https://contactsheet.app/magazine/all-about-film-borders)。
- 135 规格：[RICOH PENTAX 17](https://www.ricoh-imaging.co.jp/english/products/pentax17/spec/)，[Hasselblad XPan](https://www.hasselblad.com/about/history/xpan/)。
- 120 规格：[PENTAX 645N 手册](https://www.cameramanuals.org/pentax_pdf/pentax_645n.pdf#page=81)，[Fuji GW690 III / GW670 III 手册](https://www.cameramanuals.org/fuji_pdf/fujifilm_gw690_iii.pdf#page=8)，[Fuji GX680 II 手册](https://www.cameramanuals.org/fuji_pdf/fujifilm_gx680_ii.pdf#page=12)，[Linhof Technorama 612pc II](https://linhof.com/en/technorama-612pc-ii/)，[Fuji GX617 手册](https://www.cameramanuals.org/fuji_pdf/fuji_gx617_pro.pdf#page=7)。

Android 模拟器覆盖 10 个物理画幅的正、负片预览，以及 10 种物理画幅和 6 种无片边比例各自从原图导出 JPEG、16 位 PNG。另验证了 36 张在横卷、竖卷及胶片袋中的尺寸和间距，以及 120 在历史数据错误标记为有孔时仍不画孔。正负片只切换观片显示，整卷导出保持正片。
