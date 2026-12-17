package com.nexora.api.common.web

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

/**
 * BCrypt solo usa los primeros 72 bytes de la contraseña, y desde Spring Security 6.3
 * `BCryptPasswordEncoder.encode` lanza `IllegalArgumentException` si recibe más. El límite
 * es en bytes UTF-8, no en caracteres: "ñ" o "á" ocupan 2 bytes, así que una contraseña
 * con acentos llega antes al tope.
 */
const val BCRYPT_MAX_PASSWORD_BYTES = 72

fun exceedsBcryptLimit(rawPassword: String): Boolean =
    rawPassword.toByteArray(Charsets.UTF_8).size > BCRYPT_MAX_PASSWORD_BYTES

/**
 * El valor, codificado en UTF-8, no puede superar [max] bytes. `@Size` no sirve para esto
 * porque cuenta caracteres (UTF-16), no bytes. `null` se considera válido (lo cubre
 * `@NotBlank`/`@NotNull`).
 */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [MaxUtf8BytesValidator::class])
annotation class MaxUtf8Bytes(
    val max: Int,
    val message: String = "Supera el tamaño máximo permitido.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class MaxUtf8BytesValidator : ConstraintValidator<MaxUtf8Bytes, String> {
    private var max = 0

    override fun initialize(constraintAnnotation: MaxUtf8Bytes) {
        max = constraintAnnotation.max
    }

    override fun isValid(value: String?, context: ConstraintValidatorContext): Boolean =
        value == null || value.toByteArray(Charsets.UTF_8).size <= max
}
