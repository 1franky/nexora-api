package com.nexora.api

import com.jayway.jsonpath.JsonPath
import com.nexora.api.notification.domain.NotificationService
import com.nexora.api.notification.domain.NotificationType
import com.nexora.api.scheduledcharge.domain.ScheduledChargeService
import com.nexora.api.support.registerAuthenticateAndGetUserId
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.request.RequestPostProcessor
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pruebas de integración de B16 (metas de ahorro, plan-metas-ahorro.md): HTTP -> seguridad ->
 * servicio -> Postgres (Testcontainers).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
class B16MetasAhorroTests {

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var notificationService: NotificationService

    private val today: LocalDate = ScheduledChargeService.today()

    @Test
    fun `la vista previa de 24 mil en 2027 quincenal da 24 aportaciones y seis planes que suman la meta`() {
        val (auth, _) = registerAndAuth("preview")
        val body = preview(auth, """{"targetAmount":24000,"frequency":"SEMIMONTHLY","startDate":"2027-01-01","endDate":"2027-12-31"}""")
            .andExpect(status().isOk).andReturn().response.contentAsString

        assertEquals(24, JsonPath.read<Int>(body, "$.periodCount"))
        assertEquals("2027-01-15", JsonPath.read(body, "$.dates[0]"))
        val strategies = JsonPath.read<List<String>>(body, "$.plans[*].strategy")
        assertEquals(listOf("FIXED", "LADDER_UP", "LADDER_DOWN", "LADDER_SHUFFLED", "BOARD", "ROULETTE"), strategies)
        for (i in strategies.indices) {
            val amounts = JsonPath.read<List<Any>>(body, "$.plans[$i].amounts").map { BigDecimal(it.toString()) }
            assertEquals(24, amounts.size)
            assertMoney("24000", amounts.fold(BigDecimal.ZERO, BigDecimal::add))
        }
        assertMoney("1000", JsonPath.read(body, "$.plans[0].amounts[0]"))
    }

    @Test
    fun `crear en orden aleatorio con la semilla de la vista previa guarda el mismo orden`() {
        val (auth, _) = registerAndAuth("seed")
        val savings = createAccount(auth, "SAVINGS", "0")
        val plan = """"targetAmount":24000,"frequency":"SEMIMONTHLY","startDate":"2027-01-01","endDate":"2027-12-31","ladderStep":50"""
        val previewBody = preview(auth, "{$plan}").andExpect(status().isOk).andReturn().response.contentAsString
        val seed = JsonPath.read<Int>(previewBody, "$.seed")
        val expected = JsonPath.read<List<Any>>(previewBody, "$.plans[3].amounts").map { BigDecimal(it.toString()) }

        val goal = createGoal(auth, savings, "LADDER_SHUFFLED", "$plan,\"seed\":$seed")
        val actual = JsonPath.read<List<Any>>(goal, "$.periods[*].amount").map { BigDecimal(it.toString()) }
        assertEquals(expected.map { it.stripTrailingZeros() }, actual.map { it.stripTrailingZeros() })
    }

    @Test
    fun `una aportacion transfiere a la cuenta de la meta y no se puede borrar desde movimientos`() {
        val (auth, _) = registerAndAuth("aporta")
        val debit = createAccount(auth, "DEBIT", "5000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val goal = createGoal(auth, savings, "FIXED", monthly("1200", months = 12))
        val goalId = JsonPath.read<String>(goal, "$.id")
        val firstPeriod = JsonPath.read<String>(goal, "$.periods[0].id")

        val after = contribute(auth, goalId, firstPeriod, debit).andExpect(status().isCreated).andReturn().response.contentAsString
        assertMoney("100", JsonPath.read(after, "$.contributedAmount"))
        assertEquals("PAID", JsonPath.read(after, "$.periods[0].status"))
        assertEquals(1, JsonPath.read<Int>(after, "$.paidPeriodCount"))
        assertMoney("4900", balance(auth, debit))
        assertMoney("100", balance(auth, savings))

        val movements = mockMvc.perform(get("/api/v1/transactions").with(auth).param("accountId", savings.toString()))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertEquals(goalId, JsonPath.read(movements, "$[0].savingsGoalId"))
        val transactionId = JsonPath.read<String>(movements, "$[0].id")
        mockMvc.perform(delete("/api/v1/transactions/$transactionId").with(auth)).andExpect(status().isBadRequest)

        // Pagar dos veces el mismo periodo no se puede.
        contribute(auth, goalId, firstPeriod, debit).andExpect(status().isBadRequest)

        val contributionId = JsonPath.read<String>(after, "$.periods[0].contributions[0].id")
        val reverted = mockMvc.perform(delete("/api/v1/savings-goals/$goalId/contributions/$contributionId").with(auth))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertMoney("0", JsonPath.read(reverted, "$.contributedAmount"))
        assertEquals("PENDING", JsonPath.read(reverted, "$.periods[0].status"))
        assertMoney("5000", balance(auth, debit))
        assertMoney("0", balance(auth, savings))
    }

    @Test
    fun `aportar de mas no cambia lo pendiente y aportar de menos si se reparte`() {
        val (auth, _) = registerAndAuth("reparte")
        val debit = createAccount(auth, "DEBIT", "50000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val goal = createGoal(auth, savings, "FIXED", monthly("24000", months = 24))
        val goalId = JsonPath.read<String>(goal, "$.id")
        val periods = JsonPath.read<List<String>>(goal, "$.periods[*].id")

        val over = contributeOk(auth, goalId, periods[0], debit, "1100")
        assertMoney("1100", JsonPath.read(over, "$.periods[0].amount"))
        assertPendingAmounts(over, List(23) { "1000" })

        // $100 de menos entre 22: $4 a cada una y el residuo a la última.
        val under = contributeOk(auth, goalId, periods[1], debit, "900")
        assertPendingAmounts(under, List(21) { "1004" } + "1016")
        assertMoney("2000", JsonPath.read(under, "$.contributedAmount"))
    }

    @Test
    fun `llegar a la meta antes de tiempo no la cierra, se completa al pagar todos los periodos`() {
        val (auth, _) = registerAndAuth("cumple")
        val debit = createAccount(auth, "DEBIT", "5000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val goal = createGoal(auth, savings, "FIXED", monthly("300", months = 3))
        val goalId = JsonPath.read<String>(goal, "$.id")
        val periods = JsonPath.read<List<String>>(goal, "$.periods[*].id")

        contributeOk(auth, goalId, periods[0], debit)
        val reached = contributeOk(auth, goalId, periods[1], debit, "200")
        assertEquals("ACTIVE", JsonPath.read(reached, "$.status"))
        assertMoney("100", JsonPath.read(reached, "$.percent"))
        assertMoney("0", JsonPath.read(reached, "$.remainingAmount"))
        assertPendingAmounts(reached, listOf("100"))

        val done = contributeOk(auth, goalId, periods[2], debit)
        assertEquals("COMPLETED", JsonPath.read(done, "$.status"))
        assertMoney("400", JsonPath.read(done, "$.contributedAmount"))
        assertNull(JsonPath.read(done, "$.nextPeriod"))
        val notifications = mockMvc.perform(get("/api/v1/notifications").with(auth))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertTrue(JsonPath.read<List<String>>(notifications, "$[*].type").contains("SAVINGS_GOAL_COMPLETED"))
        contribute(auth, goalId, periods[2], debit).andExpect(status().isBadRequest)
    }

    @Test
    fun `borrar una aportacion con excedente deja la casilla en lo que tocaba`() {
        val (auth, _) = registerAndAuth("borraextra")
        val debit = createAccount(auth, "DEBIT", "5000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val goal = createGoal(auth, savings, "FIXED", monthly("300", months = 3))
        val goalId = JsonPath.read<String>(goal, "$.id")
        val periods = JsonPath.read<List<String>>(goal, "$.periods[*].id")

        val over = contributeOk(auth, goalId, periods[0], debit, "1000")
        assertPendingAmounts(deleteContribution(auth, goalId, over, 0), List(3) { "100" })

        // Ya sin nada pendiente: borrar la última, pagada de más, tampoco arrastra el excedente.
        contributeOk(auth, goalId, periods[0], debit)
        contributeOk(auth, goalId, periods[1], debit)
        val done = contributeOk(auth, goalId, periods[2], debit, "500")
        assertEquals("COMPLETED", JsonPath.read(done, "$.status"))
        val reopened = deleteContribution(auth, goalId, done, 2)
        assertEquals("ACTIVE", JsonPath.read(reopened, "$.status"))
        assertPendingAmounts(reopened, listOf("100"))
    }

    @Test
    fun `pagar de menos la ultima deja pendiente solo lo que falta para la meta`() {
        val (auth, _) = registerAndAuth("ultima")
        val debit = createAccount(auth, "DEBIT", "5000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val goal = createGoal(auth, savings, "FIXED", monthly("200", months = 2))
        val goalId = JsonPath.read<String>(goal, "$.id")
        val periods = JsonPath.read<List<String>>(goal, "$.periods[*].id")

        contributeOk(auth, goalId, periods[0], debit, "130")
        val partial = contributeOk(auth, goalId, periods[1], debit, "40")
        assertEquals("ACTIVE", JsonPath.read(partial, "$.status"))
        assertPendingAmounts(partial, listOf("30"))
        val done = contributeOk(auth, goalId, periods[1], debit)
        assertEquals("COMPLETED", JsonPath.read(done, "$.status"))

        // El excedente de la primera cubría $30 de la última: al borrarla vuelve todo lo que falta.
        assertPendingAmounts(deleteContribution(auth, goalId, done, 0), listOf("130"))
    }

    @Test
    fun `ruleta pide girar antes de aportar, no se gira dos veces y no repite montos`() {
        val (auth, _) = registerAndAuth("ruleta")
        val debit = createAccount(auth, "DEBIT", "50000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val goal = createGoal(auth, savings, "ROULETTE", monthly("1200", months = 6) + ",\"ladderStep\":20")
        val goalId = JsonPath.read<String>(goal, "$.id")
        val periods = JsonPath.read<List<String>>(goal, "$.periods[*].id")
        assertTrue(JsonPath.read<List<Any?>>(goal, "$.cells[*].amount").all { it == null })

        contribute(auth, goalId, periods[0], debit).andExpect(status().isBadRequest)

        val spun = spin(auth, goalId, periods[0]).andExpect(status().isOk).andReturn().response.contentAsString
        val firstCell = JsonPath.read<String>(spun, "$.periods[0].cellId")
        spin(auth, goalId, periods[0]).andExpect(status().isBadRequest)
        contribute(auth, goalId, periods[0], debit).andExpect(status().isCreated)

        val second = spin(auth, goalId, periods[1]).andExpect(status().isOk).andReturn().response.contentAsString
        assertNotEquals(firstCell, JsonPath.read<String>(second, "$.periods[1].cellId"))
    }

    @Test
    fun `tablero pide elegir casilla y no deja tachar la misma dos veces`() {
        val (auth, _) = registerAndAuth("tablero")
        val debit = createAccount(auth, "DEBIT", "50000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val goal = createGoal(auth, savings, "BOARD", monthly("1200", months = 6) + ",\"ladderStep\":20")
        val goalId = JsonPath.read<String>(goal, "$.id")
        val periods = JsonPath.read<List<String>>(goal, "$.periods[*].id")
        val cells = JsonPath.read<List<String>>(goal, "$.cells[*].id")

        contribute(auth, goalId, periods[0], debit).andExpect(status().isBadRequest)
        val after = contribute(auth, goalId, periods[0], debit, cellId = cells[5]).andExpect(status().isCreated)
            .andReturn().response.contentAsString
        assertEquals("PAID", JsonPath.read(after, "$.cells[5].status"))
        assertEquals(cells[5], JsonPath.read(after, "$.periods[0].cellId"))
        contribute(auth, goalId, periods[1], debit, cellId = cells[5]).andExpect(status().isBadRequest)
    }

    @Test
    fun `la cuenta destino debe ser de ahorro y el origen de debito o ahorro distinto al destino`() {
        val (auth, _) = registerAndAuth("cuentas")
        val debit = createAccount(auth, "DEBIT", "5000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val otherSavings = createAccount(auth, "SAVINGS", "5000")
        val card = createCreditCardAccount(auth)

        postGoal(auth, debit, "FIXED", monthly("1200", months = 12)).andExpect(status().isBadRequest)

        val goal = createGoal(auth, savings, "FIXED", monthly("1200", months = 12))
        val goalId = JsonPath.read<String>(goal, "$.id")
        val period = JsonPath.read<String>(goal, "$.periods[0].id")
        contribute(auth, goalId, period, savings).andExpect(status().isBadRequest)
        contribute(auth, goalId, period, card).andExpect(status().isBadRequest)
        contribute(auth, goalId, period, otherSavings).andExpect(status().isCreated)
    }

    @Test
    fun `editar la meta reparte la diferencia y cancelar conserva las transferencias`() {
        val (auth, _) = registerAndAuth("edita")
        val debit = createAccount(auth, "DEBIT", "5000")
        val savings = createAccount(auth, "SAVINGS", "0")
        val goal = createGoal(auth, savings, "FIXED", monthly("1200", months = 12))
        val goalId = JsonPath.read<String>(goal, "$.id")
        contribute(auth, goalId, JsonPath.read(goal, "$.periods[0].id"), debit).andExpect(status().isCreated)

        val edited = mockMvc.perform(
            put("/api/v1/savings-goals/$goalId").with(auth).contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Vacaciones","targetAmount":2300}""")
        ).andExpect(status().isOk).andReturn().response.contentAsString
        assertEquals("Vacaciones", JsonPath.read(edited, "$.name"))
        assertMoney("200", JsonPath.read(edited, "$.periods[1].amount"))
        assertCellsAddUpToTarget(edited)

        mockMvc.perform(delete("/api/v1/savings-goals/$goalId").with(auth)).andExpect(status().isNoContent)
        val cancelled = mockMvc.perform(get("/api/v1/savings-goals/$goalId").with(auth))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertEquals("CANCELLED", JsonPath.read(cancelled, "$.status"))
        assertMoney("100", balance(auth, savings))
    }

    @Test
    fun `recuerda la aportacion dias antes y el mismo dia, sin duplicar`() {
        val (auth, userId) = registerAndAuth("recuerda")
        val savings = createAccount(auth, "SAVINGS", "0")
        val due = today.plusDays(2)
        createGoal(
            auth, savings, "FIXED",
            """"targetAmount":1200,"frequency":"MONTHLY","dayOfMonth":${due.dayOfMonth},"startDate":"$due","endDate":"${due.plusMonths(11)}"""",
        )

        val soon = savingsReminders(userId, today)
        assertEquals(listOf(NotificationType.SAVINGS_CONTRIBUTION_DUE_SOON), soon.map { it.type })
        assertTrue(soon.single().message.contains("100.00"))
        assertTrue(savingsReminders(userId, today).isEmpty())

        val dueDay = savingsReminders(userId, due)
        assertEquals(listOf(NotificationType.SAVINGS_CONTRIBUTION_DUE), dueDay.map { it.type })
    }

    // --- helpers ---

    private fun registerAndAuth(prefix: String): Pair<RequestPostProcessor, UUID> =
        mockMvc.registerAuthenticateAndGetUserId("b16$prefix")

    private fun savingsReminders(userId: UUID, day: LocalDate) =
        notificationService.generateForUser(userId, day).filter {
            it.type == NotificationType.SAVINGS_CONTRIBUTION_DUE || it.type == NotificationType.SAVINGS_CONTRIBUTION_DUE_SOON
        }

    /** Meta mensual el día 1, empezando el mes siguiente, para que todo sea futuro. */
    private fun monthly(target: String, months: Long): String {
        val start = today.withDayOfMonth(1).plusMonths(1)
        return """"targetAmount":$target,"frequency":"MONTHLY","dayOfMonth":1,"startDate":"$start","endDate":"${start.plusMonths(months).minusDays(1)}""""
    }

    private fun preview(auth: RequestPostProcessor, body: String): ResultActions =
        mockMvc.perform(post("/api/v1/savings-goals/preview").with(auth).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun postGoal(auth: RequestPostProcessor, accountId: UUID, strategy: String, plan: String): ResultActions =
        mockMvc.perform(
            post("/api/v1/savings-goals").with(auth).contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Ahorro","accountId":"$accountId","strategy":"$strategy",$plan}""")
        )

    private fun createGoal(auth: RequestPostProcessor, accountId: UUID, strategy: String, plan: String): String =
        postGoal(auth, accountId, strategy, plan).andExpect(status().isCreated).andReturn().response.contentAsString

    private fun contribute(
        auth: RequestPostProcessor,
        goalId: String,
        periodId: String,
        from: UUID,
        amount: String? = null,
        cellId: String? = null,
    ): ResultActions {
        val extra = listOfNotNull(amount?.let { "\"amount\":$it" }, cellId?.let { "\"cellId\":\"$it\"" })
            .joinToString("") { ",$it" }
        return mockMvc.perform(
            post("/api/v1/savings-goals/$goalId/contributions").with(auth).contentType(MediaType.APPLICATION_JSON)
                .content("""{"periodId":"$periodId","fromAccountId":"$from"$extra}""")
        )
    }

    private fun contributeOk(auth: RequestPostProcessor, goalId: String, periodId: String, from: UUID, amount: String? = null): String =
        contribute(auth, goalId, periodId, from, amount).andExpect(status().isCreated).andReturn().response.contentAsString

    /** Borra la primera aportación del periodo [periodIndex] de [goal] y devuelve la meta actualizada. */
    private fun deleteContribution(auth: RequestPostProcessor, goalId: String, goal: String, periodIndex: Int): String {
        val id = JsonPath.read<String>(goal, "$.periods[$periodIndex].contributions[0].id")
        return mockMvc.perform(delete("/api/v1/savings-goals/$goalId/contributions/$id").with(auth))
            .andExpect(status().isOk).andReturn().response.contentAsString
    }

    private fun assertPendingAmounts(goal: String, expected: List<String>) {
        val pending = JsonPath.read<List<Any>>(goal, "$.periods[?(@.status == 'PENDING')].amount").map { BigDecimal(it.toString()) }
        assertEquals(expected.map { BigDecimal(it).setScale(2) }, pending.map { it.setScale(2) })
    }

    private fun spin(auth: RequestPostProcessor, goalId: String, periodId: String): ResultActions =
        mockMvc.perform(post("/api/v1/savings-goals/$goalId/periods/$periodId/spin").with(auth))

    private fun createAccount(auth: RequestPostProcessor, type: String, openingBalance: String): UUID {
        val response = mockMvc.perform(
            post("/api/v1/accounts").with(auth).contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Cuenta $type ${UUID.randomUUID()}","type":"$type","currency":"MXN","openingBalance":$openingBalance}""")
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(JsonPath.read(response, "$.id"))
    }

    /** Id de la cuenta (no de la tarjeta) de una tarjeta de crédito nueva. */
    private fun createCreditCardAccount(auth: RequestPostProcessor): UUID {
        val response = mockMvc.perform(
            post("/api/v1/credit-cards").with(auth).contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"BBVA Azul","bank":"BBVA","last4":"1234","creditLimit":50000,"closingDay":15,"paymentDueDay":5,"currency":"MXN"}""")
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(JsonPath.read(response, "$.accountId"))
    }

    private fun balance(auth: RequestPostProcessor, accountId: UUID): Any? {
        val response = mockMvc.perform(get("/api/v1/accounts/$accountId").with(auth))
            .andExpect(status().isOk).andReturn().response.contentAsString
        return JsonPath.read(response, "$.balance")
    }

    private fun assertCellsAddUpToTarget(goal: String) {
        val cells = JsonPath.read<List<Any>>(goal, "$.cells[*].amount").map { BigDecimal(it.toString()) }
        assertMoney(JsonPath.read<Any>(goal, "$.targetAmount").toString(), cells.fold(BigDecimal.ZERO, BigDecimal::add))
    }

    private fun assertMoney(expected: String, actual: Any?) =
        assertEquals(0, BigDecimal(expected).compareTo(BigDecimal(actual.toString())), "esperaba $expected, llegó $actual")
}
