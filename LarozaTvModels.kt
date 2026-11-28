// Models for JSON APIs captured on laroza-tv.xyz. Not wired up — use them in load()/loadLinks() if useful.
package com.larozatv

import com.fasterxml.jackson.annotation.JsonProperty

// GET https://laroza-tv.xyz/cdn-cgi/speculation  →  list at prefetch (1 items)
data class SpeculationItem(
    @JsonProperty("eagerness") val eagerness: String? = null,  // e.g. conservative
    @JsonProperty("source") val source: String? = null,  // e.g. document
    @JsonProperty("where") val where: Map<String, Any>? = null
)

// POST https://fmscc.com/sync-do  →  list at root (2 items)
// body: [{"name":"lead-cross","check":true,"prefix":"holiday-gift","defaultTtl":604800},{"name":"lead-teenage-cross","check":true,"prefix":"holiday-gift","defaultTtl":6
data class SyncDo2Item(
    @JsonProperty("name") val name: String? = null,  // e.g. lead-cross
    @JsonProperty("prefix") val prefix: String? = null,  // e.g. holiday-gift
    @JsonProperty("exist") val exist: Boolean? = null,  // e.g. false
    @JsonProperty("value") val value: String? = null,  // e.g. 
    @JsonProperty("remainingTtl") val remainingTtl: Int? = null  // e.g. 0
)

// GET https://melbet-7786.pro/bff-api/config/group/get?groups=b.core,d.core,d.customize,b.other,b.showcase,d.betting,d.dicts,d.footer,d.global,d.header,d.information,  →  list at -1020.networks (11 items)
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

// GET https://melbet-7786.pro/analytics-module-api/v1/analytics?projectId=2393&domain=melbet-7786.pro&country=iq  →  list at counters (3 items)
data class Analytics4Item(
    @JsonProperty("type") val type: Int? = null,  // e.g. 1
    @JsonProperty("code") val code: String? = null,  // e.g. G-X8RHWCWKLN
    @JsonProperty("payload") val payload: Any? = null
)

