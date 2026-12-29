package com.nexora.api.savingsgoal.web

import com.nexora.api.common.web.ApiError
import com.nexora.api.savingsgoal.domain.SavingsGoalService
import com.nexora.api.user.security.NexoraUserDetails
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Metas de ahorro (B16, plan-metas-ahorro.md): un monto a juntar en un plazo, repartido en
 * aportaciones quincenales o mensuales a una cuenta de ahorro fija. Cada aportación es una
 * transferencia manual cuyo origen se elige al pagar; no es un cargo programado.
 */
@Tag(name = "Metas de ahorro", description = "Metas con plan de aportaciones (fijo, escaleras, tablero o ruleta) y recordatorios.")
@RestController
@RequestMapping("/api/v1/savings-goals")
class SavingsGoalController(
    private val savingsGoalService: SavingsGoalService,
) {

    @Operation(
        summary = "Vista previa de planes",
        description = "Calcula los seis planes (FIXED, LADDER_UP, LADDER_DOWN, LADDER_SHUFFLED, BOARD, ROULETTE) para el " +
            "monto y plazo dados, sin guardar nada. Todos suman exactamente la meta.",
    )
    @ApiResponse(responseCode = "200", description = "Los seis planes con sus montos.")
    @ApiResponse(
        responseCode = "400",
        description = "Meta con centavos o menor a \$1 por aportación, plazo sin fechas o incremento demasiado grande.",
        content = [Content(schema = Schema(implementation = ApiError::class))],
    )
    @PostMapping("/preview")
    fun preview(@Valid @RequestBody request: SavingsPlanPreviewRequest): SavingsPlanPreviewResponse =
        SavingsPlanPreviewResponse.from(savingsGoalService.preview(request.toInput()))

    @Operation(summary = "Crear una meta de ahorro")
    @ApiResponse(responseCode = "201", description = "Meta creada con sus periodos y casillas.")
    @ApiResponse(
        responseCode = "400",
        description = "La cuenta no es de ahorro o está archivada, o el plan no es válido.",
        content = [Content(schema = Schema(implementation = ApiError::class))],
    )
    @PostMapping
    fun create(
        @AuthenticationPrincipal principal: NexoraUserDetails,
        @Valid @RequestBody request: SavingsGoalRequest,
    ): ResponseEntity<SavingsGoalResponse> {
        val view = savingsGoalService.create(principal.userId, request.name, request.accountId, request.strategy, request.toInput())
        return ResponseEntity.status(HttpStatus.CREATED).body(SavingsGoalResponse.from(view))
    }

    @Operation(summary = "Listar metas de ahorro", description = "Activas primero, luego cumplidas y canceladas.")
    @GetMapping
    fun list(@AuthenticationPrincipal principal: NexoraUserDetails): List<SavingsGoalResponse> =
        savingsGoalService.listForUser(principal.userId).map(SavingsGoalResponse::from)

    @Operation(summary = "Consultar una meta de ahorro")
    @GetMapping("/{id}")
    fun get(
        @AuthenticationPrincipal principal: NexoraUserDetails,
        @Parameter(description = "Id de la meta.") @PathVariable id: UUID,
    ): SavingsGoalResponse = SavingsGoalResponse.from(savingsGoalService.getOwned(principal.userId, id))

    @Operation(summary = "Editar nombre y meta", description = "La diferencia de monto se reparte entre las aportaciones pendientes.")
    @PutMapping("/{id}")
    fun update(
        @AuthenticationPrincipal principal: NexoraUserDetails,
        @Parameter(description = "Id de la meta.") @PathVariable id: UUID,
        @Valid @RequestBody request: SavingsGoalUpdateRequest,
    ): SavingsGoalResponse =
        SavingsGoalResponse.from(savingsGoalService.update(principal.userId, id, request.name, request.targetAmount))

    @Operation(summary = "Cancelar una meta", description = "Baja lógica: las transferencias ya hechas se conservan.")
    @ApiResponse(responseCode = "204", description = "Meta cancelada.")
    @DeleteMapping("/{id}")
    fun cancel(
        @AuthenticationPrincipal principal: NexoraUserDetails,
        @Parameter(description = "Id de la meta.") @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        savingsGoalService.cancel(principal.userId, id)
        return ResponseEntity.noContent().build()
    }

    @Operation(
        summary = "Registrar una aportación",
        description = "Crea una transferencia de la cuenta de origen a la cuenta de la meta. Si el monto es menor al que " +
            "toca, lo que falta se reparte entre las aportaciones pendientes; si es mayor, las pendientes no cambian.",
    )
    @ApiResponse(responseCode = "201", description = "Aportación registrada; devuelve la meta actualizada.")
    @PostMapping("/{id}/contributions")
    fun contribute(
        @AuthenticationPrincipal principal: NexoraUserDetails,
        @Parameter(description = "Id de la meta.") @PathVariable id: UUID,
        @Valid @RequestBody request: ContributionRequest,
    ): ResponseEntity<SavingsGoalResponse> {
        val view = savingsGoalService.contribute(principal.userId, id, request.toInput())
        return ResponseEntity.status(HttpStatus.CREATED).body(SavingsGoalResponse.from(view))
    }

    @Operation(
        summary = "Borrar una aportación",
        description = "Borra también su transferencia. El periodo vuelve a quedar pendiente.",
    )
    @DeleteMapping("/{id}/contributions/{contributionId}")
    fun deleteContribution(
        @AuthenticationPrincipal principal: NexoraUserDetails,
        @Parameter(description = "Id de la meta.") @PathVariable id: UUID,
        @Parameter(description = "Id de la aportación.") @PathVariable contributionId: UUID,
    ): SavingsGoalResponse =
        SavingsGoalResponse.from(savingsGoalService.deleteContribution(principal.userId, id, contributionId))

    @Operation(
        summary = "Girar la ruleta",
        description = "Solo metas ROULETTE: sortea el monto del periodo entre los que quedan. No se puede volver a girar.",
    )
    @PostMapping("/{id}/periods/{periodId}/spin")
    fun spin(
        @AuthenticationPrincipal principal: NexoraUserDetails,
        @Parameter(description = "Id de la meta.") @PathVariable id: UUID,
        @Parameter(description = "Id del periodo.") @PathVariable periodId: UUID,
    ): SavingsGoalResponse = SavingsGoalResponse.from(savingsGoalService.spin(principal.userId, id, periodId))
}
