// 根脚本已配置 paper-api 与 lc-api 的 compileOnly 依赖，本模块无额外依赖。
dependencies {
    testRuntimeOnly(rootProject.extra["sqlite"] as String)
}
