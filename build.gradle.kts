plugins {
	kotlin("jvm") version "2.3.21"
	kotlin("plugin.spring") version "2.3.21"
	id("org.springframework.boot") version "4.1.1"
	id("io.spring.dependency-management") version "1.1.7"
	kotlin("plugin.jpa") version "2.3.21"
}

group = "com.nexora"
version = "0.0.1-SNAPSHOT"
description = "API central de Nexora - plataforma de finanzas personales"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(21)
	}
}

repositories {
	mavenCentral()
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.flywaydb:flyway-database-postgresql")
	implementation("org.jetbrains.kotlin:kotlin-reflect")
	implementation("tools.jackson.module:jackson-module-kotlin")
	implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.1.0")
	// Integración SAT (B11, ver plan-integracion-sat.md): firma XML del token
	// WS-Security del Web Service de Descarga Masiva (santuario) y lectura de
	// certificado/llave privada de la e.firma en formato X.509/PKCS#8 DER
	// (bouncycastle — el JCE por defecto no trae todos los proveedores que
	// hacen falta para el formato exacto en que el SAT entrega la llave).
	implementation("org.apache.santuario:xmlsec:4.0.4")
	implementation("org.bouncycastle:bcprov-jdk18on:1.79")
	implementation("org.bouncycastle:bcpkix-jdk18on:1.79")
	// Representación impresa (PDF) de un CFDI a partir de su XML ya guardado
	// (CfdiInvoice.xmlContent) — se arma un HTML con los datos del comprobante
	// y se renderiza a PDF; el QR de verificación contra el portal del SAT se
	// genera aparte y se incrusta como imagen.
	implementation("com.openhtmltopdf:openhtmltopdf-pdfbox:1.0.10")
	implementation("com.google.zxing:core:3.5.3")
	implementation("com.google.zxing:javase:3.5.3")
	// Push (B17): obtiene y renueva el access token de la cuenta de servicio de Firebase.
	// El envío en sí es un POST con RestClient, sin el SDK completo de firebase-admin.
	implementation("com.google.auth:google-auth-library-oauth2-http:1.61.0")
	runtimeOnly("org.postgresql:postgresql")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
	compilerOptions {
		freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
	}
}

allOpen {
	annotation("jakarta.persistence.Entity")
	annotation("jakarta.persistence.MappedSuperclass")
	annotation("jakarta.persistence.Embeddable")
}

tasks.withType<Test> {
	useJUnitPlatform()
	// Contrato OpenAPI versionado (openapi/openapi-v1.yaml): OpenApiExportTests lo compara con el código y, con
	// -PupdateOpenApi, lo regenera. El archivo es entrada de la prueba para que un cambio en él la vuelva a correr.
	systemProperty("openapi.update", providers.gradleProperty("updateOpenApi").map { it != "false" }.orElse(false).get())
	inputs.files(fileTree("openapi"))
	// Igual que en producción, el secreto viene de una variable de entorno;
	// este es un valor fijo solo para que los tests sean deterministas.
	environment("JWT_SECRET", "test-only-secret-not-for-production-0123456789-0123456789")
	// Igual que JWT_SECRET, pero para la integración SAT (B11) — ver SatCryptoService.
	environment("NEXORA_SAT_ENCRYPTION_KEY", "test-only-sat-key-not-for-production-0123456789-0123456789")
	// Spring cachea el ApplicationContext entre clases de test con la misma
	// configuración: el RateLimitFilter es el mismo singleton para todo el
	// suite, y decenas de tests registran usuarios repetidamente desde la
	// misma IP simulada. Se sube el límite para que no se dispare entre
	// tests de otros módulos; el comportamiento de 429 en sí se prueba
	// aparte, de forma aislada (RateLimitFilterTests, sin Spring context).
	// forgot-password/reset-password (B10) tienen su propio límite, más bajo
	// que el default — sin subirlo aparte, un solo test de B10PasswordResetTests
	// (que llama reset-password 6+ veces para probar el máximo de intentos)
	// ya alcanzaría el 429 antes de terminar.
	environment("NEXORA_RATE_LIMIT_MAX_REQUESTS", "100000")
	environment("NEXORA_RATE_LIMIT_FORGOT_PASSWORD_MAX_REQUESTS", "100000")
	environment("NEXORA_RATE_LIMIT_RESET_PASSWORD_MAX_REQUESTS", "100000")
	// Los tests despachan push y correos a mano; los jobs reales competirían con ellos por los avisos.
	environment("NEXORA_PUSH_CRON", "-")
	environment("NEXORA_MAIL_DIGEST_CRON", "-")
	// Puerto sin nada escuchando: toda llamada de FrankfurterExchangeRateClient falla rápido y
	// determinista (sin red real, sin flakiness), ejercitando el respaldo de ExchangeRateService.
	// Los tests que necesitan una conversión ya resuelta insertan el ExchangeRate directamente.
	environment("NEXORA_EXCHANGE_RATE_API_BASE_URL", "http://127.0.0.1:1")
}
