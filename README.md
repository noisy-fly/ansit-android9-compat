# AnsIt 兼容版（Android 9 适配）

基于已连接 Android 9 设备中安装的 `ltd.tgwgroup.ansit.legacy.verify`（`v1.2-compat`）通过 ADB 提取并完整重建的基线源码工程，用于版本控制与后续 P0/P1 稳定性及性能优化。

## 工程结构

- `app/src/main/AndroidManifest.xml`：应用与组件声明
- `app/src/main/java/ltd/tgwgroup/ansit/`：全部 15 个核心 Java 源码类
- `app/src/main/res/drawable/ic_launcher_flat.xml`：应用图标
- `app/src/main/assets/LICENSE`：MIT License
