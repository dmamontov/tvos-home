package com.dmamontov.tvoshome

/** Resource names shared by the shelf and the switcher. Four aliases are
 * specific to the switcher. Unknown packages use their installed artwork. */
object AppLogos {

    fun ink(path: String?): Int {
        if ("app-logos/com.netflix.ninja.png" == path) return 0xE50914
        if ("app-logos/com.spotify.tv.android.png" == path) return 0x1ED760
        return 0xFFFFFF
    }

    fun path(pkg: String?, recent: Boolean): String? {
        if (pkg == null) return null
        when (pkg) {
            "com.teamsmart.videomanager.tv" -> return if (recent) "app-logos/com.google.android.youtube.tv.png" else null
            "com.google.android.youtube.tv", "com.google.android.youtube.tvkids", "org.smarttube.stable", "com.liskovsoft.smarttubetv.beta" -> return "app-logos/com.google.android.youtube.tv.png"
            "com.netflix.mediaclient" -> return if (recent) "app-logos/com.netflix.ninja.png" else null
            "com.netflix.ninja" -> return "app-logos/com.netflix.ninja.png"
            "com.disney.disneyplus", "in.startv.hotstar" -> return "app-logos/com.disney.disneyplus.png"
            "com.amazon.amazonvideo.livingroom", "com.amazon.avod.thirdpartyclient" -> return "app-logos/com.amazon.amazonvideo.livingroom.png"
            "com.apple.atve.sony.appletv" -> return if (recent) "app-logos/com.apple.atve.androidtv.appletv.png" else null
            "com.apple.atve.androidtv.appletv" -> return "app-logos/com.apple.atve.androidtv.appletv.png"
            "com.spotify.tv.android", "com.spotify.music" -> return "app-logos/com.spotify.tv.android.png"
            "tv.twitch.android.viewer" -> return if (recent) "app-logos/tv.twitch.android.app.png" else null
            "tv.twitch.android.app" -> return "app-logos/tv.twitch.android.app.png"
            "com.wbd.stream", "com.hbo.hbonow" -> return "app-logos/com.wbd.stream.png"
            "com.cbs.ca", "com.cbs.ott" -> return "app-logos/com.cbs.ca.png"
            "au.net.abc.iview" -> return "app-logos/au.net.abc.iview.png"
            "com.sbs.ondemand.tv" -> return "app-logos/com.sbs.ondemand.tv.png"
            "au.com.ninenow.ctv" -> return "app-logos/au.com.ninenow.ctv.png"
            "com.swm.live" -> return "app-logos/com.swm.live.png"
            "au.com.tenplay" -> return "app-logos/au.com.tenplay.png"
            "au.com.stan.and" -> return "app-logos/au.com.stan.and.png"
            "au.com.kayosports.tv" -> return "app-logos/au.com.kayosports.tv.png"
            "au.com.streamotion.ares.tv" -> return "app-logos/au.com.streamotion.ares.tv.png"
            "au.com.foxtel.atv" -> return "app-logos/au.com.foxtel.atv.png"
            else -> return null
        }
    }
}
