package com.nexora.api.notification.delivery

enum class PushResult {
    SENT,

    /** La app se desinstaló o el token caducó: hay que borrarlo. */
    INVALID_TOKEN,

    /** Fallo temporal (red, cuota, 5xx): vale la pena reintentar. */
    RETRY,

    /** Rechazo definitivo: reintentar daría lo mismo. */
    REJECTED,
}

/** Abstrae quién entrega el push, para sustituirlo por un fake en tests (igual que EmailSender). */
interface PushSender {
    fun send(token: String, data: Map<String, String>): PushResult
}
