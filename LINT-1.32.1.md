# 屏幕翻译 1.32.1 · Android Lint 复查

对比同一项目修复前后的 `:app:lintDebug` 报告。警告从 216 条降到 11 条，错误为 0。未添加 Lint 基线或关闭检查项。

| 检查项 | 修复前 | 修复后 |
| --- | ---: | ---: |
| `DefaultLocale` | 14 | 0 |
| `OldTargetApi` | 1 | 1 |
| `UnusedAttribute` | 1 | 0 |
| `BatteryLife` | 2 | 0 |
| `GradleDependency` | 6 | 9 |
| `SwitchIntDef` | 1 | 0 |
| `UseCompatLoadingForDrawables` | 1 | 0 |
| `ChromeOsAbiSupport` | 1 | 1 |
| `DrawAllocation` | 1 | 0 |
| `ObsoleteSdkInt` | 22 | 0 |
| `StaticFieldLeak` | 4 | 0 |
| `UseCompoundDrawables` | 1 | 0 |
| `DisableBaselineAlignment` | 1 | 0 |
| `NestedWeights` | 3 | 0 |
| `Overdraw` | 16 | 0 |
| `UnusedResources` | 43 | 0 |
| `UsableSpace` | 1 | 0 |
| `TooDeepLayout` | 1 | 0 |
| `TooManyViews` | 1 | 0 |
| `TypographyDashes` | 1 | 0 |
| `TypographyEllipsis` | 1 | 0 |
| `MonochromeLauncherIcon` | 1 | 0 |
| `AlwaysShowAction` | 1 | 0 |
| `ViewConstructor` | 5 | 0 |
| `ClickableViewAccessibility` | 4 | 0 |
| `SetTextI18n` | 65 | 0 |
| `HardcodedText` | 17 | 0 |

## 主要改动

- 把界面文案、动态数值和百分比移到字符串资源，明确格式参数类型及区域设置。清理失效资源和低于 Android 8 的兼容分支。
- 精简布局和重复背景，按需加载引擎配置。为悬浮窗等触控组件补充点击处理。缓存和历史记录仅保留所需文件路径。
- 电池优化改由用户在系统列表中管理，移除直接申请豁免的权限。
- 更新 AppCompat、Material、Lifecycle、协程和 Kotlin，移除未用的 Lifecycle Service 依赖。

## 剩余提醒

本轮联网刷新了可用版本，新增 4 条 CameraX 提醒。相机库升级需同时验证预览与成片的坐标对应关系。Lifecycle 2.10 的自带检查与现有 Lint 不兼容，采用 2.8.7。

- OldTargetApi — Not targeting the latest versions of Android; compatibility modes apply. Consider testing and updating this version. Consult the `android.os.Build.VERSION_CODES` javadoc for details.
- GradleDependency — A newer version of androidx.core:core-ktx than 1.13.1 is available: 1.20.0
- GradleDependency — A newer version of androidx.appcompat:appcompat than 1.7.1 is available: 1.8.0
- GradleDependency — A newer version of androidx.activity:activity-ktx than 1.9.1 is available: 1.13.1
- GradleDependency — A newer version of androidx.lifecycle:lifecycle-runtime-ktx than 2.8.7 is available: 2.11.1
- GradleDependency — A newer version of com.google.android.material:material than 1.13.0 is available: 1.14.0
- GradleDependency — A newer version of androidx.camera:camera-core than 1.3.4 is available: 1.7.0
- GradleDependency — A newer version of androidx.camera:camera-camera2 than 1.3.4 is available: 1.7.0
- GradleDependency — A newer version of androidx.camera:camera-lifecycle than 1.3.4 is available: 1.7.0
- GradleDependency — A newer version of androidx.camera:camera-view than 1.3.4 is available: 1.7.0
- ChromeOsAbiSupport — Missing x86_64 ABI support for ChromeOS

当前编译和目标 SDK 均为 35。本机已检查的 Core 1.18 和 Activity 1.11 已要求编译 SDK 36 及 Android Gradle 插件 8.9.1 以上。工程现用插件 8.6.0。升级工具链和切换目标 SDK 后，需要验证系统返回手势、悬浮窗和屏幕捕获等行为。

离线推理库仅提供 arm64-v8a 构建。支持 x86_64 还需为该架构编译并验证原生库。

Debug 构建成功，60 项单元测试全部通过，APK 签名校验、Material 和字符串检查通过。Kotlin 编译器关于旧屏幕尺寸及内存回调 API 的弃用提示独立于 Lint 统计。

本轮没有连接 Android 设备，未执行真机回归。
