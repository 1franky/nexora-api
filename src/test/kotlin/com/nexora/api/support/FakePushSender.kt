package com.nexora.api.support

import com.nexora.api.notification.delivery.PushResult
import com.nexora.api.notification.delivery.PushSender
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary

data class SentPush(val token: String, val data: Map<String, String>)

/** Captura los push en memoria; [results] fija la respuesta de FCM por token (por defecto, SENT). */
class FakePushSender : PushSender {
    val attempts = mutableListOf<SentPush>()
    val results = mutableMapOf<String, PushResult>()

    override fun send(token: String, data: Map<String, String>): PushResult {
        attempts += SentPush(token, data)
        return results[token] ?: PushResult.SENT
    }

    fun attemptsFor(token: String): List<SentPush> = attempts.filter { it.token == token }
}

@TestConfiguration(proxyBeanMethods = false)
class TestPushConfig {
    @Bean
    @Primary
    fun fakePushSender(): FakePushSender = FakePushSender()
}
