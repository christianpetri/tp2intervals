package org.freekode.tp2intervals.app.workout

import org.freekode.tp2intervals.domain.Platform
import org.freekode.tp2intervals.infrastructure.PlatformException

class SyncPreviewConflictException(
    platform: Platform,
    message: String,
) : PlatformException(platform, message)
