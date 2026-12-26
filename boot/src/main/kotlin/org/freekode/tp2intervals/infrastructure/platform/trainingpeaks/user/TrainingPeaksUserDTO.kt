package org.freekode.tp2intervals.infrastructure.platform.trainingpeaks.user

import com.fasterxml.jackson.annotation.JsonProperty

class TrainingPeaksUserDTO(
    var userId: String?,
    val accountStatus: TPUserAccountStatusDTO,
) {
    var timeZone: String? = null
    var settingsPremium: Boolean? = null

    @JsonProperty("user")
    private fun mapUserId(map: Map<String, Any>) {
        this.userId = (map["userId"] as Int).toString()
        this.timeZone = (map["timeZone"] as? String)?.takeIf { it.isNotBlank() }
        val settings = map["settings"] as? Map<*, *>
        val account = settings?.get("account") as? Map<*, *>
        this.settingsPremium = account?.get("isPremium") as? Boolean
    }

    class TPUserAccountStatusDTO(
        val isAthlete: Boolean,
        val isPremium: Boolean? = null,
    )
}
