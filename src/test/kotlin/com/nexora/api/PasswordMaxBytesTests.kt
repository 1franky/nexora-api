package com.nexora.api

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * BCrypt no acepta contraseñas de más de 72 bytes (UTF-8). Antes de validar ese tope, una
 * contraseña larga hacía que `BCryptPasswordEncoder.encode` lanzara `IllegalArgumentException`;
 * Spring reenviaba el error a `/error`, que exigía token, y el cliente recibía un 401 vacío.
 *
 * Corre con un servidor real (RANDOM_PORT) porque MockMvc no reenvía a `/error`: la última
 * prueba solo reproduce el 401 vacío contra Tomcat.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
class PasswordMaxBytesTests {

    @Autowired
    lateinit var mockMvc: MockMvc

    @Value("\${local.server.port}")
    var port: Int = 0

    @Test
    fun `registro con contrasena de 72 bytes es valido`() {
        register(uniqueEmail("p72"), "a".repeat(72)).andExpect(status().isCreated)
    }

    @Test
    fun `registro con contrasena de mas de 72 bytes devuelve 400 con el error del campo`() {
        register(uniqueEmail("p101"), "a".repeat(101))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(jsonPath("$.fieldErrors[0].field").value("password"))
    }

    @Test
    fun `el limite es en bytes - 40 enes son 40 caracteres pero 80 bytes`() {
        register(uniqueEmail("pnn"), "ñ".repeat(40))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.fieldErrors[0].field").value("password"))
    }

    @Test
    fun `login con la contrasena real mas un sufijo no inicia sesion`() {
        val email = uniqueEmail("psufijo")
        val password = "b".repeat(72)
        register(email, password).andExpect(status().isCreated)

        login(email, password).andExpect(status().isOk)
        // BCrypt ignora todo lo que pase de 72 bytes: sin el corte en AuthService.login esto daría 200.
        login(email, password + "cualquier-cosa").andExpect(status().isUnauthorized)
    }

    @Test
    fun `reset de contrasena con mas de 72 bytes devuelve 400`() {
        mockMvc.perform(
            post("/api/v1/auth/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"email":"${uniqueEmail("preset")}","code":"123456","newPassword":"${"a".repeat(73)}"}""")
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"))
    }

    @Test
    fun `un error no manejado llega al cliente con su status real y no como 401`() {
        // JSON malformado: lo resuelve Spring (no GlobalExceptionHandler) reenviando a /error.
        val response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port/api/v1/users"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{malformado"))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(400, response.statusCode())
        assertTrue(response.body().contains("\"status\":400"), response.body())
    }

    private fun uniqueEmail(prefix: String) = "$prefix+${System.nanoTime()}@nexora.test"

    private fun register(email: String, password: String): ResultActions = mockMvc.perform(
        post("/api/v1/users")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"email":"$email","password":"$password","displayName":"Test User"}""")
    )

    private fun login(email: String, password: String): ResultActions = mockMvc.perform(
        post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"email":"$email","password":"$password"}""")
    )
}
