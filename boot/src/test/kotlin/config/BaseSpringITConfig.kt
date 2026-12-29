package config

import com.github.tomakehurst.wiremock.core.WireMockConfiguration
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.extension.RegisterExtension
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource


@SpringBootTest
@ActiveProfiles("it", "dev")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
abstract class BaseSpringITConfig {

    companion object {
        @JvmStatic
        @RegisterExtension
        protected var wireMockServer = WireMockExtension.newInstance()
            .options(WireMockConfiguration.wireMockConfig().bindAddress("127.0.0.1").dynamicPort())
            .build()

        @JvmStatic
        @DynamicPropertySource
        fun dynamicProperties(registry: DynamicPropertyRegistry) {
            registry.add("app.trainer-road.api-url") { "${wireMockServer.baseUrl()}/trainer-road" }
            registry.add("app.training-peaks.api-url") { "${wireMockServer.baseUrl()}/training-peaks" }
            registry.add("app.intervals.api-url") { "${wireMockServer.baseUrl()}/intervals" }
            registry.add("app.default-config[intervals.api-key]") { "synthetic-api-key" }
            registry.add("app.default-config[intervals.athlete-id]") { "i112233" }
            registry.add("app.default-config[training-peaks.auth-cookie]") { "Production_tpAuth=synthetic" }
            registry.add("app.default-config[trainer-road.auth-cookie]") { "SharedTrainerRoadAuth=synthetic" }
            registry.add("spring.datasource.url") { "jdbc:sqlite::memory:" }
            registry.add("spring.datasource.username") { "" }
            registry.add("spring.datasource.password") { "" }
        }

        @JvmStatic
        @BeforeAll
        fun beforeAll() {
            Thread.sleep(1000) // wait for default properties to save
        }
    }
}
