package org.freekode.tp2intervals

import config.BaseSpringITConfig
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext

class ApplicationContextIT : BaseSpringITConfig() {
    @Autowired
    lateinit var context: ApplicationContext

    @Test
    fun `should start context`() {
        Assertions.assertNotNull(context)
    }

    @Test
    fun `should isolate provider URLs and datasource`() {
        val environment = context.environment
        Assertions.assertEquals("${wireMockServer.baseUrl()}/trainer-road", environment.getProperty("app.trainer-road.api-url"))
        Assertions.assertEquals("${wireMockServer.baseUrl()}/training-peaks", environment.getProperty("app.training-peaks.api-url"))
        Assertions.assertEquals("${wireMockServer.baseUrl()}/intervals", environment.getProperty("app.intervals.api-url"))
        Assertions.assertEquals("jdbc:sqlite::memory:", environment.getProperty("spring.datasource.url"))
    }
}
