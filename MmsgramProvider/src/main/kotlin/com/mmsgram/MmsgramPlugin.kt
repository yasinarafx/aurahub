package com.mmsgram

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MmsgramPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MmsgramProvider())
    }
}
