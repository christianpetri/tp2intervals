package config.mock

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.delete
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.junit5.WireMockExtension

object ProviderHttpStubs {
    const val foldersPath = "/intervals/api/v1/athlete/i112233/folders"
    const val bulkWorkoutsPath = "/intervals/api/v1/athlete/i112233/workouts/bulk"

    fun intervalsFolders(server: WireMockExtension, planStartDate: String = "2024-03-04") {
        listOf("FOLDER", "PLAN").forEach { type ->
            server.stubFor(
                post(urlPathEqualTo(foldersPath))
                    .withRequestBody(matchingJsonPath("$.type", equalTo(type)))
                    .willReturn(
                        aResponse().withHeader("Content-Type", "application/json")
                            .withBody(
                                """{"id":"folder-1","type":"$type","name":"Synthetic folder","start_date_local":"$planStartDate","num_workouts":0}"""
                            )
                    )
            )
        }
        server.stubFor(post(urlPathEqualTo(bulkWorkoutsPath)).willReturn(aResponse().withStatus(200)))
        server.stubFor(delete(urlPathEqualTo("$foldersPath/folder-1")).willReturn(aResponse().withStatus(200)))
    }
}
