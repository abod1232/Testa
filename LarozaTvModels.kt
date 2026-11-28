package com.larozatv

import com.fasterxml.jackson.annotation.JsonProperty
data class SpeculationItem(
    @JsonProperty("eagerness") val eagerness: String? = null,  // e.g. conservative
    @JsonProperty("source") val source: String? = null,  // e.g. document
    @JsonProperty("where") val where: Map<String, Any>? = null
)
data class SyncDo2Item(
    @JsonProperty("name") val name: String? = null,  // e.g. lead-cross
    @JsonProperty("prefix") val prefix: String? = null,  // e.g. holiday-gift
    @JsonProperty("exist") val exist: Boolean? = null,  // e.g. false
    @JsonProperty("value") val value: String? = null,  // e.g. 
    @JsonProperty("remainingTtl") val remainingTtl: Int? = null  // e.g. 0
)
data class Get3Item(
    @JsonProperty("placement") val placement: Int? = null,  // e.g. 1
    @JsonProperty("title") val title: String? = null,  // e.g. Facebook
    @JsonProperty("value") val value: String? = null,  // e.g. https://www.facebook.com/melbet.iraq.off
    @JsonProperty("labelKey") val labelKey: String? = null,  // e.g. mel_fb
    @JsonProperty("iconId") val iconId: String? = null,  // e.g. facebook
    @JsonProperty("iconPath") val iconPath: String? = null,  // e.g. 
    @JsonProperty("iconUrl") val iconUrl: String? = null,  // e.g. 
    @JsonProperty("iconSection") val iconSection: String? = null,  // e.g. logos
    @JsonProperty("templateType") val templateType: Int? = null,  // e.g. 14
    @JsonProperty("templateCode") val templateCode: String? = null  // e.g. facebook
)
data class Analytics4Item(
    @JsonProperty("type") val type: Int? = null,  // e.g. 1
    @JsonProperty("code") val code: String? = null,  // e.g. G-X8RHWCWKLN
    @JsonProperty("payload") val payload: Any? = null
)

