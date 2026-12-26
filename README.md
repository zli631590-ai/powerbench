# Powerbench / 整机能效记录仪

Android 整机能效记录仪 v0.2。不申请任何权限、不联网、不引入第三方库。

## 功能

- 电流：mA / A 自动显示
- 电压：mV
- 实时功率：W，并标注放电 / 充电
- 屏幕亮度
- 机型

## ColorOS 适配

真我 / OPPO / 一加设备上，`BATTERY_PROPERTY_CURRENT_NOW` 实测返回 mA，且放电为正、充电为负。v0.2 已做单位换算和方向统一（放电为正、充电为负）。

## 构建

推送到 `main` 后会触发 GitHub Actions，自动构建并上传 `app-debug` 产物，APK 路径为 `app/build/outputs/apk/debug/app-debug.apk`。
