package com.eshk

import android.content.Context
import com.egydead.*
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class egydeadPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(EgyDead(context))
        
        registerExtractorAPI(OkStreamExtractor())
        registerExtractorAPI(LuluStreamExtractor())
    }
}
