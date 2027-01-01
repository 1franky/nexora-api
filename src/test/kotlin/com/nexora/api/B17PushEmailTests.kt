package com.nexora.api

import com.jayway.jsonpath.JsonPath
import com.nexora.api.email.notificationDigestEmailContent
import com.nexora.api.notification.delivery.EmailDigestDispatcher
import com.nexora.api.notification.delivery.PushDispatcher
import com.nexora.api.notification.delivery.PushResult
import com.nexora.api.notification.delivery.pushResultFor
import com.nexora.api.notification.domain.Notification
import com.nexora.api.notification.domain.NotificationRepository
import com.nexora.api.notification.domain.NotificationService
import com.nexora.api.notification.domain.NotificationType
import com.nexora.api.support.FakeEmailSender
import com.nexora.api.support.FakePushSender
import com.nexora.api.support.TestEmailConfig
import com.nexora.api.support.TestPushConfig
import com.nexora.api.support.registerAuthenticateAndGetUserId
import com.nexora.api.user.domain.UserRepository
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.request.RequestPostProcessor
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pruebas de integración de B17 (push y email, plan-notificaciones-push-email.md). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class, TestEmailConfig::class, TestPushConfig::class)
class B17PushEmailTests {

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var notificationRepository: NotificationRepository

    @Autowired
    lateinit var notificationService: NotificationService

    @Autowired
    lateinit var userRepository: UserRepository

    @Autowired
    lateinit var pushDispatcher: PushDispatcher

    @Autowired
    lateinit var emailDigestDispatcher: EmailDigestDispatcher

    @Autowired
    lateinit var pushSender: FakePushSender

    @Autowired
    lateinit var emailSender: FakeEmailSender

    private val today: LocalDate = LocalDate.now()

    @Test
    fun `por defecto push activo y email apagado, y cambiar una categoria no toca las demas`() {
        val (auth, _) = newUser()
        val initial = preferences(auth)
        assertEquals(
            listOf("CARDS", "BUDGETS", "SAVINGS_GOALS", "SCHEDULED_CHARGES", "SAT"),
            JsonPath.read(initial, "$.preferences[*].category"),
        )
        assertEquals(List(5) { true }, JsonPath.read(initial, "$.preferences[*].pushEnabled"))
        assertEquals(List(5) { false }, JsonPath.read(initial, "$.preferences[*].emailEnabled"))

        setPreference(auth, "SAVINGS_GOALS", push = false, email = true)
        setPreference(auth, "SAVINGS_GOALS", push = false, email = true)

        val updated = preferences(auth)
        assertEquals(listOf(true, true, false, true, true), JsonPath.read(updated, "$.preferences[*].pushEnabled"))
        assertEquals(listOf(false, false, true, false, false), JsonPath.read(updated, "$.preferences[*].emailEnabled"))
    }

    @Test
    fun `un aviso llega una sola vez a cada telefono del usuario`() {
        val (auth, userId) = newUser()
        val first = registerDevice(auth)
        val second = registerDevice(auth)
        registerDevice(auth, first)
        val notification = notify(userId)
        assertEquals(2, JsonPath.read(preferences(auth), "$.pushDeviceCount"))

        pushDispatcher.dispatchPending()
        pushDispatcher.dispatchPending()

        assertEquals(1, pushSender.attemptsFor(second).size)
        assertEquals(
            mapOf(
                "notificationId" to notification.id.toString(),
                "type" to "SAVINGS_CONTRIBUTION_DUE",
                "title" to "Aportación a tu meta",
                "message" to "Es hoy.",
            ),
            pushSender.attemptsFor(first).single().data,
        )
    }

    @Test
    fun `no se envia push de lo apagado, lo leido, lo de otro dia ni lo antiguo`() {
        val (auth, userId) = newUser()
        val token = registerDevice(auth)
        setPreference(auth, "BUDGETS", push = false, email = false)
        notify(userId, NotificationType.BUDGET_EXCEEDED)
        notificationService.markAsRead(userId, requireNotNull(notify(userId).id))
        notify(userId, forDate = today.minusDays(1))
        pushDispatcher.dispatchPending()

        notify(userId, NotificationType.SAT_SYNC_COMPLETED)
        pushDispatcher.dispatchPending(now = Instant.now().plus(Duration.ofHours(25)))

        assertEquals(emptyList(), pushSender.attemptsFor(token))
    }

    @Test
    fun `un fallo temporal se reintenta y un token muerto se borra`() {
        val (auth, userId) = newUser()
        val token = registerDevice(auth)
        pushSender.results[token] = PushResult.RETRY
        notify(userId)
        pushDispatcher.dispatchPending()
        pushSender.results[token] = PushResult.INVALID_TOKEN
        pushDispatcher.dispatchPending()
        assertEquals(2, pushSender.attemptsFor(token).size)
        assertEquals(0, JsonPath.read(preferences(auth), "$.pushDeviceCount"))

        notify(userId)
        pushDispatcher.dispatchPending()
        assertEquals(2, pushSender.attemptsFor(token).size)
    }

    @Test
    fun `si un telefono ya lo recibio, el fallo de otro no lo repite`() {
        val (auth, userId) = newUser()
        val ok = registerDevice(auth)
        val failing = registerDevice(auth)
        pushSender.results[failing] = PushResult.RETRY
        notify(userId)

        pushDispatcher.dispatchPending()
        pushDispatcher.dispatchPending()

        assertEquals(1, pushSender.attemptsFor(ok).size)
    }

    @Test
    fun `el telefono pasa al usuario que inicia sesion y solo su dueno puede darlo de baja`() {
        val (previous, previousId) = newUser()
        val (current, currentId) = newUser()
        val token = registerDevice(previous)
        registerDevice(current, token)
        unregisterDevice(previous, token)

        notify(previousId)
        pushDispatcher.dispatchPending()
        assertEquals(0, pushSender.attemptsFor(token).size)

        notify(currentId)
        pushDispatcher.dispatchPending()
        assertEquals(1, pushSender.attemptsFor(token).size)

        unregisterDevice(current, token)
        notify(currentId)
        pushDispatcher.dispatchPending()
        assertEquals(1, pushSender.attemptsFor(token).size)
    }

    @Test
    fun `el resumen junta los avisos activos en un solo correo y no se repite`() {
        val (auth, userId) = newUser()
        setPreference(auth, "SAVINGS_GOALS", push = true, email = true)
        setPreference(auth, "SAT", push = true, email = true)
        notify(userId, message = "Tu aportación a «Viaje» es hoy.")
        notify(userId, NotificationType.SAT_SYNC_COMPLETED, message = "3 facturas nuevas.")
        notify(userId, NotificationType.BUDGET_EXCEEDED, message = "Presupuesto sin correo.")
        notify(userId, message = "Recordatorio de ayer.", forDate = today.minusDays(1))

        emailDigestDispatcher.dispatchPending()
        emailDigestDispatcher.dispatchPending()

        val email = emailsTo(userId).single()
        assertEquals("Tienes 2 avisos en Nexora", email.subject)
        assertTrue("Viaje" in email.textBody && "3 facturas nuevas." in email.textBody)
        assertFalse("Presupuesto sin correo." in email.textBody || "Recordatorio de ayer." in email.textBody)
    }

    @Test
    fun `sin activar el email no llega ningun correo`() {
        val (_, userId) = newUser()
        notify(userId)
        emailDigestDispatcher.dispatchPending()
        assertEquals(emptyList(), emailsTo(userId))
    }

    @Test
    fun `el correo escapa el texto que escribe el usuario`() {
        val content = notificationDigestEmailContent(listOf("Meta" to "Aportación a «<b>Año</b>»"))
        assertEquals("Meta", content.subject)
        assertTrue("&lt;b&gt;Año&lt;/b&gt;" in content.html)
        assertTrue("<b>Año</b>" in content.text)
    }

    @Test
    fun `solo un 404 UNREGISTERED borra el token`() {
        assertEquals(PushResult.INVALID_TOKEN, pushResultFor(404, """{"error":{"details":[{"errorCode":"UNREGISTERED"}]}}"""))
        assertEquals(PushResult.REJECTED, pushResultFor(404, "proyecto no encontrado"))
        assertEquals(PushResult.REJECTED, pushResultFor(400, "INVALID_ARGUMENT"))
        listOf(401, 429, 500, 503).forEach { assertEquals(PushResult.RETRY, pushResultFor(it, "")) }
    }

    @Test
    fun `exige sesion y un token valido`() {
        mockMvc.perform(get("/api/v1/notifications/preferences")).andExpect(status().isUnauthorized)
        val (auth, _) = newUser()
        mockMvc.perform(
            post("/api/v1/notifications/devices").with(auth).contentType(MediaType.APPLICATION_JSON).content("""{"token":" "}"""),
        ).andExpect(status().isBadRequest)
    }

    private fun newUser(): Pair<RequestPostProcessor, UUID> = mockMvc.registerAuthenticateAndGetUserId("b17")

    private fun notify(
        userId: UUID,
        type: NotificationType = NotificationType.SAVINGS_CONTRIBUTION_DUE,
        message: String = "Es hoy.",
        forDate: LocalDate = today,
    ): Notification = notificationRepository.save(
        Notification(userId, type, "Aportación a tu meta", message, UUID.randomUUID(), forDate),
    )

    private fun registerDevice(auth: RequestPostProcessor, token: String = "token-${UUID.randomUUID()}"): String {
        mockMvc.perform(
            post("/api/v1/notifications/devices").with(auth).contentType(MediaType.APPLICATION_JSON).content("""{"token":"$token"}"""),
        ).andExpect(status().isNoContent)
        return token
    }

    private fun unregisterDevice(auth: RequestPostProcessor, token: String) {
        mockMvc.perform(
            post("/api/v1/notifications/devices/unregister").with(auth)
                .contentType(MediaType.APPLICATION_JSON).content("""{"token":"$token"}"""),
        ).andExpect(status().isNoContent)
    }

    private fun preferences(auth: RequestPostProcessor): String =
        mockMvc.perform(get("/api/v1/notifications/preferences").with(auth))
            .andExpect(status().isOk).andReturn().response.contentAsString

    private fun setPreference(auth: RequestPostProcessor, category: String, push: Boolean, email: Boolean) {
        mockMvc.perform(
            put("/api/v1/notifications/preferences").with(auth).contentType(MediaType.APPLICATION_JSON)
                .content("""{"preferences":[{"category":"$category","pushEnabled":$push,"emailEnabled":$email}]}"""),
        ).andExpect(status().isOk)
    }

    private fun emailsTo(userId: UUID) = userRepository.findById(userId).get().email.let { email ->
        emailSender.sent.filter { it.to == email }
    }
}
