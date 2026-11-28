package com.eshk

import android.content.Context
import com.egydead.*
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class egydeadPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(EgyDead(context))

        // Byse
        registerExtractorAPI(ByseSxExtractor())
        registerExtractorAPI(ByseQekahoExtractor())
        registerExtractorAPI(ByseRaguciExtractor())
        registerExtractorAPI(ByseZejataosExtractor())

        // MegaMax / Vidstack
        registerExtractorAPI(Share4MaxExtractor())
        registerExtractorAPI(UpnShareExtractor())
        registerExtractorAPI(UpnShareTukTukExtractor())
        registerExtractorAPI(UpnShareBioExtractor())
        registerExtractorAPI(UpnShareMegaMaxExtractor())
        registerExtractorAPI(StreamP2PExtractor())
        registerExtractorAPI(StreamP2PMegaMaxExtractor())
        registerExtractorAPI(P2PStreamVipExtractor())
        registerExtractorAPI(RpmShareExtractor())
        registerExtractorAPI(RpmShareMegaMaxExtractor())

        // Others
        registerExtractorAPI(TukTukVipExtractor())
        registerExtractorAPI(ArabicFireStreamExtractor())
        registerExtractorAPI(ArabicVidaraExtractor())
        registerExtractorAPI(ArabicYonaPlayExtractor())
        registerExtractorAPI(DotPlayExtractor())
        registerExtractorAPI(VidHideExtractor())
        registerExtractorAPI(EarnVidsExtractor())
        registerExtractorAPI(StreamHgExtractor())
        registerExtractorAPI(HanerixExtractor())
        registerExtractorAPI(FilelionsExtractor())
        registerExtractorAPI(VideolandExtractor())
        registerExtractorAPI(UpDownExtractor())
        registerExtractorAPI(OkStreamExtractor())
        registerExtractorAPI(LuluStreamExtractor())
        registerExtractorAPI(PlaymogoExtractor())
        registerExtractorAPI(MyVidPlayExtractor())
        registerExtractorAPI(ArabicVoeExtractor())
        registerExtractorAPI(ArabicStreamTapeExtractor())
        registerExtractorAPI(ArabicMixdropExtractor())
        registerExtractorAPI(ArabicMp4UploadExtractor())
    }
}
