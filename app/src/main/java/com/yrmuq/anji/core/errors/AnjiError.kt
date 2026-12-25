package com.yrmuq.anji.core.errors

enum class AnjiErrorCode(val code: String) {
    DICT_BINARY_PARSE("ANJI-E001"),
    DICT_TEXT_PARSE("ANJI-E002"),
    DICT_DOWNLOAD("ANJI-E003"),
    PERSONAL_DICT_STORAGE("ANJI-E004"),
    PERSONAL_DICT_BACKUP("ANJI-E005"),
    DEEPSEEK_NOT_CONFIGURED("ANJI-E006"),
    DEEPSEEK_SENSITIVE_FIELD("ANJI-E007"),
    DEEPSEEK_NETWORK("ANJI-E008"),
    DEEPSEEK_HTTP("ANJI-E009"),
    DEEPSEEK_RESPONSE("ANJI-E010"),
    PREFERENCES_STORAGE("ANJI-E011"),
    ADAPTIVE_TOUCH_STORAGE("ANJI-E012"),
}

class AnjiException(
    val errorCode: AnjiErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception("[${errorCode.code}] $message", cause)
