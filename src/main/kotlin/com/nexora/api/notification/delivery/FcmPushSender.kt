package com.nexora.api.notification.delivery

import com.google.auth.oauth2.ServiceAccountCredentials
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import java.time.Duration
import java.util.Base64

private const val FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging"

/** JSON de la cuenta de servicio de Firebase en base64 (una sola línea, para que quepa en el .env). */
@ConfigurationProperties(prefix = "nexora.push")
data class PushProperties(val fcmServiceAccountBase64: String?)

@Configuration
@EnableConfigurationProperties(PushProperties::class)
class PushConfig

/**
 * Envía push con la API HTTP v1 de Firebase Cloud Messaging.
 *
 * Manda mensajes de solo datos: es la app quien arma la notificación, así decide qué mostrar con
 * la pantalla bloqueada y no muestra nada si ya no hay sesión.
 *
 * Sin credencial, o con una ilegible, el push queda apagado pero la API arranca: un canal
 * secundario no debe tumbar el resto.
 */
@Component
class FcmPushSender(properties: PushProperties) : PushSender {

    private val log = LoggerFactory.getLogger(javaClass)
    private val credentials = loadCredentials(properties.fcmServiceAccountBase64)
    private val client = RestClient.builder()
        .baseUrl("https://fcm.googleapis.com")
        .requestFactory(
            SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(Duration.ofSeconds(5))
                setReadTimeout(Duration.ofSeconds(10))
            },
        )
        .build()

    override fun send(token: String, data: Map<String, String>): PushResult {
        if (credentials == null) return PushResult.REJECTED
        return try {
            credentials.refreshIfExpired()
            client.post()
                .uri("/v1/projects/{project}/messages:send", credentials.projectId)
                .header("Authorization", "Bearer ${credentials.accessToken?.tokenValue}")
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    mapOf(
                        "message" to mapOf(
                            "token" to token,
                            "data" to data,
                            "android" to mapOf("priority" to "HIGH", "ttl" to "86400s"),
                        ),
                    ),
                )
                .retrieve()
                .toBodilessEntity()
            PushResult.SENT
        } catch (ex: RestClientResponseException) {
            resultFor(ex)
        } catch (ex: Exception) {
            log.warn("No se pudo contactar a FCM", ex)
            PushResult.RETRY
        }
    }

    private fun resultFor(ex: RestClientResponseException): PushResult {
        val result = pushResultFor(ex.statusCode.value(), ex.responseBodyAsString)
        if (result != PushResult.INVALID_TOKEN) log.warn("FCM respondió {}: {}", ex.statusCode, ex.responseBodyAsString)
        return result
    }

    private fun loadCredentials(base64: String?): ServiceAccountCredentials? {
        if (base64.isNullOrBlank()) {
            log.warn("FCM_SERVICE_ACCOUNT_BASE64 no configurado: no se enviarán notificaciones push")
            return null
        }
        return runCatching {
            val json = Base64.getMimeDecoder().decode(base64)
            val account = ServiceAccountCredentials.fromStream(json.inputStream())
            requireNotNull(account.projectId) { "La cuenta de servicio no trae project_id" }
            account.createScoped(FCM_SCOPE) as ServiceAccountCredentials
        }.onFailure { log.error("FCM_SERVICE_ACCOUNT_BASE64 no es válido: no se enviarán notificaciones push", it) }
            .getOrNull()
    }
}

/**
 * Un 404 solo significa «token muerto» si FCM lo dice (UNREGISTERED). Con otro 404, por ejemplo un
 * proyecto equivocado, borrar el token dejaría a todos sin push por un error de configuración.
 */
internal fun pushResultFor(status: Int, body: String): PushResult = when {
    status == HttpStatus.NOT_FOUND.value() && "UNREGISTERED" in body -> PushResult.INVALID_TOKEN
    status == HttpStatus.TOO_MANY_REQUESTS.value() || status == HttpStatus.UNAUTHORIZED.value() || status >= 500 -> PushResult.RETRY
    else -> PushResult.REJECTED
}
