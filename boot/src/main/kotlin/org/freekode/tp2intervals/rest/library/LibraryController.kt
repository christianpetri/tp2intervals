package org.freekode.tp2intervals.rest.library

import io.swagger.v3.oas.annotations.Operation
import org.freekode.tp2intervals.app.plan.CopyLibraryRequest
import org.freekode.tp2intervals.app.plan.CopyPlanResponse
import org.freekode.tp2intervals.app.plan.LibraryService
import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.domain.librarycontainer.LibraryContainer
import org.slf4j.LoggerFactory
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
class LibraryController(
    private val libraryService: LibraryService,
) {
    private val log = LoggerFactory.getLogger(this.javaClass)

    @GetMapping("/api/library-container")
    fun getLibraryContainers(
        @RequestParam platform: Platform,
    ): List<LibraryContainer> {
        log.debug("Received request for getting library containers: {}", platform)
        return libraryService.findByPlatform(platform)
    }

    @PostMapping("/api/library-container/copy")
    @Operation(summary = "Copy a library or plan", description = "Writes to the target provider. Obtain explicit approval.")
    fun copyLibraryContainer(
        @RequestBody request: CopyLibraryRequest,
    ): CopyPlanResponse {
        log.debug("Received library copy: source={}, target={}", request.sourcePlatform, request.targetPlatform)
        return libraryService.copyLibrary(request)
    }
}
