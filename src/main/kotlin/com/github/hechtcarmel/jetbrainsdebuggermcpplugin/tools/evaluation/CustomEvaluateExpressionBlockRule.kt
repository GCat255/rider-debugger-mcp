package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.evaluation

data class CustomEvaluateExpressionBlockRule(
    var enabled: Boolean = true,
    var pattern: String = "",
    var reason: String = ""
) {
    fun copyForPersistence(): CustomEvaluateExpressionBlockRule {
        return copy(
            pattern = pattern.trim(),
            reason = reason.trim()
        )
    }
}

object CustomEvaluateExpressionBlockRuleValidator {
    const val MAX_RULES = 50
    const val MAX_PATTERN_LENGTH = 500

    data class ValidationError(
        val row: Int,
        val message: String
    )

    fun findValidationError(rules: List<CustomEvaluateExpressionBlockRule>): ValidationError? {
        if (rules.size > MAX_RULES) {
            return ValidationError(
                row = 0,
                message = "最多允许配置 $MAX_RULES 条 evaluate_expression 自定义正则规则。"
            )
        }

        rules.forEachIndexed { index, rule ->
            val row = index + 1
            val pattern = rule.pattern.trim()

            if (rule.enabled && pattern.isBlank()) {
                return ValidationError(
                    row = row,
                    message = "第 $row 条自定义正则规则已启用，但正则表达式为空。"
                )
            }

            if (pattern.length > MAX_PATTERN_LENGTH) {
                return ValidationError(
                    row = row,
                    message = "第 $row 条自定义正则规则长度超过 $MAX_PATTERN_LENGTH 个字符。"
                )
            }

            if (rule.enabled && pattern.isNotBlank()) {
                try {
                    pattern.toRegex()
                } catch (e: IllegalArgumentException) {
                    return ValidationError(
                        row = row,
                        message = "第 $row 条自定义正则规则无效：'$pattern'。${e.message.orEmpty()}".trim()
                    )
                }
            }
        }

        return null
    }
}
