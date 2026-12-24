package org.freekode.tp2intervals.infrastructure.platform.trainerroad.configuration

import com.fasterxml.jackson.databind.ObjectMapper
import feign.Capability
import feign.Client
import org.springframework.context.annotation.Bean
import java.io.ByteArrayInputStream
import java.io.SequenceInputStream

class TrainerRoadValidationFeignConfig {
    @Bean
    fun trainerRoadBodyCapture(objectMapper: ObjectMapper): Capability = TrainerRoadBodyCapture(objectMapper)
}

class TrainerRoadBodyCapture(
    private val objectMapper: ObjectMapper,
) : Capability {
    override fun enrich(client: Client): Client =
        Client { request, options ->
            val response = client.execute(request, options)
            val method = request.requestTemplate()?.methodMetadata()?.method()
            val body = response.body()
            if (method?.declaringClass != TrainerRoadValidationApiClient::class.java ||
                method.name != "getMemberForConnectionTest"
            ) {
                response
            } else {
                val capturedResponse =
                    if (body == null) {
                        response
                    } else {
                        val stream = body.asInputStream()
                        val captured = stream.readNBytes(MAX_BODY_BYTES + 1)
                        if (captured.size > MAX_BODY_BYTES) {
                            TrainerRoadBodySanitizer.logOmitted("body too large")
                            response.toBuilder().body(SequenceInputStream(ByteArrayInputStream(captured), stream), body.length()).build()
                        } else {
                            body.close()
                            TrainerRoadBodySanitizer.logResponse(response.headers(), captured, objectMapper)
                            response.toBuilder().body(captured).build()
                        }
                    }
                if (TrainerRoadConnectionDiagnostics.isCloudflareChallenge(capturedResponse.headers())) {
                    capturedResponse.close()
                    throw TrainerRoadChallengeException(capturedResponse.status(), capturedResponse.headers())
                }
                capturedResponse
            }
        }

    companion object {
        private const val MAX_BODY_BYTES = 1024 * 1024
    }

    class TrainerRoadChallengeException(
        val status: Int,
        val headers: Map<String, Collection<String>>,
    ) : RuntimeException()
}
