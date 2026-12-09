package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.evaluation

enum class EvaluateExpressionSafetyMode(
    val id: String,
    private val displayName: String,
    val explanation: String
) {
    UNRESTRICTED(
        id = "unrestricted",
        displayName = "无限制",
        explanation = "不做插件侧过滤。表达式可调用方法、修改被调试进程状态、访问文件系统或网络，并执行调试器求值器接受的任意操作。"
    ),
    DEFAULT_BLOCKLIST(
        id = "default_blocklist",
        displayName = "默认黑名单",
        explanation = "拦截内置高风险类别，包括进程执行、JVM 终止、文件系统访问、网络访问、反射/权限绕过、原生代码加载以及环境变量/系统属性访问。同时应用下方自定义正则规则。"
    ),
    READ_ONLY(
        id = "read_only",
        displayName = "只读模式",
        explanation = "包含默认黑名单与自定义正则规则，并额外拒绝赋值、自增/自减运算、代码片段、构造函数以及无法证明为只读的方法调用。"
    );

    override fun toString(): String = displayName

    companion object {
        val DEFAULT: EvaluateExpressionSafetyMode = UNRESTRICTED

        fun fromId(id: String?): EvaluateExpressionSafetyMode {
            return entries.firstOrNull { it.id == id } ?: DEFAULT
        }
    }
}
