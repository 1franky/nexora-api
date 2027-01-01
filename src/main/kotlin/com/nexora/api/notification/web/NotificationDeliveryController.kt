package com.nexora.api.notification.web

import com.nexora.api.notification.delivery.ChannelSettings
import com.nexora.api.notification.delivery.NotificationCategory
import com.nexora.api.notification.delivery.NotificationPreferenceService
import com.nexora.api.notification.delivery.PushDeviceService
import com.nexora.api.user.security.NexoraUserDetails
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@Schema(description = "Canales activos de una categoría de avisos. Dentro de la app se ven siempre.")
data class NotificationPreferenceDto(
    val category: NotificationCategory,
    @field:Schema(description = "Push a los teléfonos registrados.")
    val pushEnabled: Boolean,
    @field:Schema(description = "Incluir en el correo resumen diario.")
    val emailEnabled: Boolean,
)

data class NotificationPreferencesResponse(
    @field:Schema(description = "Siempre trae todas las categorías.")
    val preferences: List<NotificationPreferenceDto>,
    @field:Schema(description = "Teléfonos del usuario registrados para recibir push.")
    val pushDeviceCount: Long,
)

data class UpdateNotificationPreferencesRequest(
    @field:NotEmpty(message = "Indica al menos una categoría.")
    @field:Schema(description = "Las categorías que no se incluyan se quedan como estaban.")
    val preferences: List<NotificationPreferenceDto>,
)

data class PushDeviceRequest(
    @field:NotBlank(message = "El token es obligatorio.")
    @field:Size(max = 512, message = "El token no puede superar 512 caracteres.")
    @field:Schema(description = "Token de registro que Firebase Cloud Messaging entregó a la app.")
    val token: String,
)

@Tag(name = "Entrega de notificaciones", description = "Preferencias de push y email, y teléfonos que reciben push (B17).")
@RestController
@RequestMapping("/api/v1/notifications")
class NotificationDeliveryController(
    private val preferenceService: NotificationPreferenceService,
    private val deviceService: PushDeviceService,
) {

    @Operation(summary = "Preferencias de push y email")
    @GetMapping("/preferences")
    fun preferences(@AuthenticationPrincipal principal: NexoraUserDetails): NotificationPreferencesResponse =
        responseFor(principal.userId)

    @Operation(summary = "Cambiar preferencias de push y email")
    @PutMapping("/preferences")
    fun updatePreferences(
        @AuthenticationPrincipal principal: NexoraUserDetails,
        @Valid @RequestBody request: UpdateNotificationPreferencesRequest,
    ): NotificationPreferencesResponse {
        preferenceService.update(
            principal.userId,
            request.preferences.associate { it.category to ChannelSettings(it.pushEnabled, it.emailEnabled) },
        )
        return responseFor(principal.userId)
    }

    @Operation(
        summary = "Registrar un teléfono para recibir push",
        description = "Se puede repetir sin efecto. Si el token era de otro usuario, pasa al actual.",
    )
    @PostMapping("/devices")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun registerDevice(@AuthenticationPrincipal principal: NexoraUserDetails, @Valid @RequestBody request: PushDeviceRequest) {
        deviceService.register(principal.userId, request.token)
    }

    @Operation(summary = "Dejar de enviar push a un teléfono", description = "La app lo llama al cerrar sesión.")
    @PostMapping("/devices/unregister")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unregisterDevice(@AuthenticationPrincipal principal: NexoraUserDetails, @Valid @RequestBody request: PushDeviceRequest) {
        deviceService.unregister(principal.userId, request.token)
    }

    private fun responseFor(userId: UUID) = NotificationPreferencesResponse(
        preferences = preferenceService.forUser(userId).map { (category, settings) ->
            NotificationPreferenceDto(category, settings.pushEnabled, settings.emailEnabled)
        },
        pushDeviceCount = deviceService.countForUser(userId),
    )
}
