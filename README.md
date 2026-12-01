# 偏好插件

独立的 Kotlin K2 偏好插件项目，包含三个产物：

| 组件 | 标识或依赖坐标 |
| --- | --- |
| Gradle 插件 | `yangfentuozi.preference-data`，版本 `1.0` |
| 编译器插件 | `yangfentuozi.preferences:preference-compiler:1.0` |
| Android 运行时 | `yangfentuozi.preferences:preference-runtime:1.0` |

运行时提供 `@PreferenceData`、`ConfigItem<T>`、通用配置项和事件、ViewModel 注解。编译器插件生成 SharedPreferences 读写方法、字段变更事件、派生 `StateFlow` 和更新分发。不依赖 BatteryRecorder 的业务代码。

## 开发环境

- JDK 21。
- Gradle 版本由本仓库的 Wrapper 管理。
- Kotlin、AGP 和协程版本由本仓库的 `gradle/libs.versions.toml` 管理。访问器名称为 `preferencesLibs`，避免与消费项目的 `libs` 在 IDE 导航中混淆。
- Android 运行时使用 compileSdk 37.2、minSdk 29。通过 `ANDROID_HOME` 或本仓库的 `local.properties` 中的 `sdk.dir` 指定 Android SDK。

Kotlin 编译器插件使用编译器内部 API。消费项目的 Kotlin 版本须与本仓库一致。Android 项目还须检查 AGP 内置 Kotlin 的版本。

项目版本统一在根 `build.gradle.kts` 中设置。Gradle 插件从生成的资源中读取编译器产物版本，避免单独维护版本常量。

## 通过组合构建接入

在消费项目的 `settings.gradle.kts` 中加入：

```kotlin
pluginManagement {
    includeBuild("preferences")
}

includeBuild("preferences") {
    dependencySubstitution {
        substitute(module("yangfentuozi.preferences:preference-compiler"))
            .using(project(":preference-compiler"))
        substitute(module("yangfentuozi.preferences:preference-runtime"))
            .using(project(":preference-runtime"))
    }
}
```

对需要生成代码的模块应用 `id("yangfentuozi.preference-data")`。消费项目将 `yangfentuozi.preferences:preference-runtime:1.0` 加入自己的版本目录，再使用 `api` 或 `implementation` 引入。不要把运行时目录注册为消费项目的子模块。

## 独立构建与发布

以下命令在本仓库目录运行。第一条命令仅构建 JVM 插件并检查 Gradle 插件声明。第二条命令还会构建 Android 运行时，并将所有产物及 Gradle 插件标记发布到本机 Maven 仓库。

```bash
./gradlew jar :preference-compiler:jar validatePlugins
./gradlew publishToMavenLocal
```

使用本机 Maven 产物时，在消费项目的插件仓库和依赖仓库中加入 `mavenLocal()`，去掉组合构建配置，然后按版本应用 Gradle 插件并引用运行时。编译器产物由 Gradle 插件自动添加。当前未配置远程发布仓库。

## Git 管理

本目录是独立 Git 仓库。BatteryRecorder 的 `.gitignore` 忽略整个 `preferences/`，不跟踪此目录中的源码或 Git 元数据。当前未配置 Git 子模块、远程仓库或初始提交。

克隆 BatteryRecorder 后，须另行将本插件仓库克隆到 `preferences/`，再同步 Gradle。主仓库不会自动获取插件，也不会固定插件的提交版本。

在 BatteryRecorder 根目录检查插件状态：

```bash
git -C preferences status
```
