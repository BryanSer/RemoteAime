package com.remoteaime.config

internal object ClientConnectionToken {
    private const val environmentName = "REMOTE_AIME_CLIENT_TOKEN"
    private const val resourceName = "/com/remoteaime/config/client-token.txt"
    private val bearerToken = Regex("[A-Za-z0-9._~+/-]+=*")

    fun configured(): String? {
        val token = System.getenv(environmentName)?.trim()?.takeIf(String::isNotEmpty)
            ?: ClientConnectionToken::class.java.getResourceAsStream(resourceName)
                ?.bufferedReader()?.use { it.readText().trim() }
        return token?.let(::validate)
    }

    fun validate(token: String): String {
        require(token.length in 1..256 && bearerToken.matches(token)) {
            "客户端连接令牌必须是 1–256 个符合 HTTP Bearer 格式的字符。"
        }
        return token
    }
}
