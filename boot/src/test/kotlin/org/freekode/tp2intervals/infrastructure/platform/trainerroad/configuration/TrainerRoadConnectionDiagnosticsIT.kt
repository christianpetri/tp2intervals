package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.http.Fault
import config.BaseSpringITConfig
import config.captureLogs
import feign.FeignException
import org.freekode.tp2intervals.infrastructure.PlatformException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class TrainerRoadConnectionDiagnosticsIT : BaseSpringITConfig() {
    @Autowired
    lateinit var repository: TrainerRoadConfigurationRepository

    @Autowired
    lateinit var client: TrainerRoadValidationApiClient

    @Test
    fun `logs success status and selected headers without credentials or body`() {
        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withHeader("CF-RAY", "123abc-ZRH")
                    .withHeader("Set-Cookie", "response-secret")
                    .withBody("""{"MemberId":42,"Username":"private-user"}"""),
            ),
        )

        val logs =
            captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                assertEquals(TrainerRoadConnectionTestResponse(42, "private-user"), repository.testConnection("request-secret"))
            }
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("status=200 cf-mitigated=<missing> cf-ray=123abc-ZRH"))
        assertTrue(logs.single().contains("duration-ms="))
        assertTrue(logs.single().contains("outcome=response"))
        assertTrue(logs.single().contains("java-major="))
        assertFalse(logs.single().contains("secret"))
        assertFalse(logs.single().contains("private-user"))
    }

    @Test
    fun `logs redacted JSON without changing the decoded result or ordinary validation`() {
        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"MemberId":42,"Username":"athlete","token":"secret-token","details":{"password":"secret"}}"""),
            ),
        )
        val logs =
            captureLogs(TrainerRoadBodySanitizer::class.java) {
                assertEquals(TrainerRoadConnectionTestResponse(42, "athlete"), repository.testConnection("request-secret"))
                assertEquals(42L, client.getMember("request-secret")?.MemberId)
            }
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains(""""MemberId":42"""))
        assertTrue(logs.single().contains(""""Username":"athlete""""))
        assertTrue(logs.single().contains(""""details":{}"""))
        assertFalse(logs.single().contains("token"))
        assertFalse(logs.single().contains("password"))
        assertFalse(logs.single().contains("secret"))
    }

    @Test
    fun `logs sanitized challenge text without scripts or sensitive values`() {
        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                aResponse()
                    .withStatus(403)
                    .withHeader("Content-Type", "text/html; charset=utf-8")
                    .withBody(
                        "<title>Just a moment...</title><script>secret-token</script>" +
                            "<noscript>Enable JavaScript and cookies to continue</noscript>",
                    ),
            ),
        )
        val logs =
            captureLogs(TrainerRoadBodySanitizer::class.java) {
                assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
            }
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("<title>Just a moment...</title>"))
        assertTrue(logs.single().contains("<noscript>Enable JavaScript and cookies to continue</noscript>"))
        assertFalse(logs.single().contains("secret"))
        assertFalse(logs.single().contains("<script>"))
    }

    @Test
    fun `reports Cloudflare challenges regardless of HTTP status`() {
        for (status in listOf(200, 403, 404)) {
            wireMockServer.stubFor(
                get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                    aResponse()
                        .withStatus(status)
                        .withHeader("Cf-Mitigated", "challenge")
                        .withHeader("CF-RAY", "a6eb9ce9f8250d51-ZRH")
                        .withHeader("Content-Type", "text/html")
                        .withBody("<title>Just a moment...</title>"),
                ),
            )
            val logs =
                captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                    val error = assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
                    assertEquals(
                        "Cloudflare presented a security challenge that the app cannot complete. " +
                            "Contact TrainerRoad support. Ray ID: a6eb9ce9f8250d51-ZRH.",
                        error.message,
                    )
                }
            assertEquals(1, logs.size)
            assertTrue(logs.single().contains("status=$status cf-mitigated=challenge"))
        }
    }

    @Test
    fun `does not expose invalid ray identifiers or classify other responses as challenges`() {
        val diagnostics = TrainerRoadConnectionDiagnostics
        assertTrue(diagnostics.isCloudflareChallenge(mapOf("CF-MITIGATED" to listOf("Challenge"))))
        assertFalse(diagnostics.isCloudflareChallenge(mapOf("cf-mitigated" to listOf("other"))))

        for (ray in listOf(null, "private-value")) {
            val response = aResponse().withStatus(403).withHeader("cf-mitigated", "challenge")
            if (ray != null) response.withHeader("cf-ray", ray)
            wireMockServer.stubFor(get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(response))
            val error = assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
            assertEquals(
                "Cloudflare presented a security challenge that the app cannot complete. Contact TrainerRoad support.",
                error.message,
            )
        }

        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                aResponse()
                    .withStatus(403)
                    .withHeader("cf-mitigated", "other"),
            ),
        )
        val error = assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
        assertEquals("Access denied", error.message)
    }

    @Test
    fun `ordinary validation does not use connection-test challenge handling`() {
        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                aResponse()
                    .withStatus(403)
                    .withHeader("cf-mitigated", "challenge"),
            ),
        )
        assertThrows(FeignException::class.java) { client.getMember("request-secret") }
    }

    @Test
    fun `leaves oversized response intact without logging its contents`() {
        val padding = "x".repeat(1024 * 1024 + 1)
        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"MemberId":42,"Username":"athlete","padding":"$padding"}"""),
            ),
        )
        val logs =
            captureLogs(TrainerRoadBodySanitizer::class.java) {
                assertEquals(TrainerRoadConnectionTestResponse(42, "athlete"), repository.testConnection("request-secret"))
            }
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("<body too large>"))
        assertFalse(logs.single().contains("athlete"))
    }

    @Test
    fun `logs denied response and missing header without response content`() {
        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                aResponse()
                    .withStatus(403)
                    .withHeader("CF-Ray", "abc-ZRH")
                    .withHeader("Set-Cookie", "response-secret")
                    .withBody("private-body"),
            ),
        )
        val logs =
            captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                val error = assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
                assertEquals("Access denied", error.message)
            }
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("status=403 cf-mitigated=<missing> cf-ray=abc-ZRH"))
        assertTrue(logs.single().contains("outcome=http_error"))
        assertFalse(logs.single().contains("secret"))
        assertFalse(logs.single().contains("private-body"))
    }

    @Test
    fun `logs transport failure without pretending there was an HTTP response`() {
        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info"))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)),
        )
        val logs =
            captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
            }
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("status=<unavailable>"))
        assertTrue(logs.single().contains("duration-ms="))
        assertTrue(logs.single().contains("outcome=transport_error"))
        assertFalse(logs.single().contains("request-secret"))
    }

    @Test
    fun `logs decoding failure without exposing response body`() {
        wireMockServer.stubFor(
            get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("private-invalid-json"),
            ),
        )
        val logs =
            captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
            }
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("status=200"))
        assertTrue(logs.single().contains("outcome=decode_error"))
        assertFalse(logs.single().contains("private-invalid-json"))
        assertFalse(logs.single().contains("request-secret"))
    }

    @Test
    fun `logs dismissed 404 and does not log ordinary validation calls`() {
        wireMockServer.stubFor(get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(aResponse().withStatus(404)))
        val logs =
            captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                assertEquals(null, client.getMember("request-secret"))
                assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
            }
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("status=404 cf-mitigated=<missing> cf-ray=<missing>"))
    }

    @Test
    fun `preserves unauthorized and server error messages`() {
        for ((status, message) in listOf(401 to "Access denied", 500 to "HTTP request failed with status 500")) {
            wireMockServer.stubFor(get(urlEqualTo("/trainer-road/app/api/member-info")).willReturn(aResponse().withStatus(status)))
            val logs =
                captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                    val error = assertThrows(PlatformException::class.java) { repository.testConnection("request-secret") }
                    assertEquals(message, error.message)
                }
            assertTrue(logs.single().contains("status=$status cf-mitigated=<missing> cf-ray=<missing>"))
        }
    }

    @Test
    fun `rejects unsafe header values in logs`() {
        val logs =
            captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                TrainerRoadConnectionDiagnostics.logResponse(
                    403,
                    mapOf("CF-MITIGATED" to listOf("private value"), "Cf-Ray" to listOf("x".repeat(129))),
                    7,
                    TrainerRoadConnectionDiagnostics.Outcome.HTTP_ERROR,
                )
            }
        assertTrue(logs.single().contains("cf-mitigated=<invalid> cf-ray=<invalid>"))
        assertFalse(logs.single().contains("private"))
    }

    @Test
    fun `logs only selected safe response metadata`() {
        val logs =
            captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                TrainerRoadConnectionDiagnostics.logResponse(
                    403,
                    mapOf(
                        "SERVER" to listOf("Cloudflare"),
                        "Content-Type" to listOf("text/html; charset=secret"),
                        "CONTENT-LENGTH" to listOf("123"),
                        "Cf-Cache-Status" to listOf("dynamic"),
                        "Retry-After" to listOf("secret"),
                        "Set-Cookie" to listOf("secret"),
                        "Location" to listOf("https://private.example/secret"),
                        "CF-Chl-Out" to listOf("secret"),
                        "Content-Encoding" to listOf("gzip"),
                    ),
                    42,
                    TrainerRoadConnectionDiagnostics.Outcome.HTTP_ERROR,
                )
            }
        assertTrue(
            logs.single().contains(
                "server=cloudflare content-type=text/html content-length=123 cf-cache-status=DYNAMIC retry-after=<present>",
            ),
        )
        assertFalse(logs.single().contains("secret"))
        assertTrue(logs.single().contains("duration-ms=42"))
        assertTrue(logs.single().contains("content-encoding=gzip"))
        assertTrue(logs.single().contains("location=<present>"))
        assertTrue(logs.single().contains("cf-chl-out=<present>"))
        assertFalse(logs.single().contains("private.example"))
    }

    @Test
    fun `redacts unexpected metadata and distinguishes missing headers`() {
        val logs =
            captureLogs(TrainerRoadConnectionDiagnostics::class.java) {
                TrainerRoadConnectionDiagnostics.logResponse(
                    403,
                    mapOf(
                        "server" to listOf("private-server"),
                        "content-type" to listOf("private content"),
                        "content-length" to listOf("private-length"),
                        "cf-cache-status" to listOf("private-cache"),
                        "content-encoding" to listOf("private-encoding"),
                    ),
                    0,
                    TrainerRoadConnectionDiagnostics.Outcome.HTTP_ERROR,
                )
            }
        assertTrue(
            logs.single().contains(
                "server=<other> content-type=<invalid> content-length=<invalid> cf-cache-status=<other> retry-after=<missing>",
            ),
        )
        assertFalse(logs.single().contains("private"))
        assertTrue(logs.single().contains("content-encoding=<other>"))
    }
}
