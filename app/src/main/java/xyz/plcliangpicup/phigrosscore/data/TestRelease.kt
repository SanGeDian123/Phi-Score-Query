package xyz.plcliangpicup.phigrosscore.data

import xyz.plcliangpicup.phigrosscore.BuildConfig

internal object TestRelease {
    val enabled = BuildConfig.TEST_CHANNEL
    val changes = listOf(
        "重构部分界面UI，可选择是否开启新UI；",
        "优化曲绘、玩家头像等资源的加载速度，优化BP30、Best N成绩图的生成速度；",
        "B30新增样式“噪域”、“Legacy”；",
        "新增“推分建议”功能；",
        "新增Ban&Pick功能；",
        "新的APP样式现已上线！",
        "排行榜新增“快捷举报”功能，可快速对异常成绩进行举报；",
        "修复已知问题，优化使用体验。",
        "欢迎加入QQ交流群：1138504500，获取最新版本安装包。",
    )
    val notice = AppAnnouncement(
        id = "test-${BuildConfig.VERSION_NAME}",
        title = "感谢您参与 Phi Score Query 新版本测试！",
        body = listOf(
            "本版本非正式上线版本，实际表现请以正式版为准。",
            "如您在测试过程中发现任何Bug或有任何建议，请及时通过设置页面的反馈功能提交。",
            "",
            "新增内容一览：",
        ).plus(changes.map { "· $it" }).joinToString("\n"),
    )
}
