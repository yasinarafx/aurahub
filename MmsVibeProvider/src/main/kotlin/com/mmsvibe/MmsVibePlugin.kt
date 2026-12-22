package com.mmsvibe

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MmsVibePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MmsVibeProvider())
    }
}
