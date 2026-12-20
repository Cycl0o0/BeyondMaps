package org.beyondmaps.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.provider.Settings
import androidx.core.net.toUri

/** Who opens a kind of map link on this phone. */
data class Opener(/** Null: Android asks each time. */ val app: String?, val name: String?, val own: Boolean)

/** The state of this app as the phone's map app. */
data class Openers(
    /** Positions and addresses tapped in other apps. */
    val places: Opener,
    /** Trips other apps ask to be guided on. */
    val trips: Opener,
    /** The sites whose links can open here, and whether they do. */
    val sites: Map<String, Boolean>,
    /** Another app that opens the links of Google Maps. */
    val google: Opener,
) {
    val links: Int get() = sites.count { it.value }
    val all: Boolean get() = places.own && trips.own && links > 0 && google.own
}

/**
 * Android has no single setting for the map app, as it has for the browser: each kind of link is given to an app once.
 * This reads who has them, and opens the right page of the system to change it.
 */
class DefaultApp(private val context: Context) {
    private val packages = context.packageManager

    fun read(): Openers {
        val state = context.getSystemService(DomainVerificationManager::class.java)?.let { runCatching { it.getDomainVerificationUserState(context.packageName) }.getOrNull() }
        val allowed = state?.isLinkHandlingAllowed == true
        return Openers(
            places = opener(PLACES),
            trips = opener(TRIPS),
            sites = state?.hostToStateMap.orEmpty().mapValues { (_, v) -> allowed && v != DomainVerificationUserState.DOMAIN_STATE_NONE }.toSortedMap(),
            google = opener("https://www.google.com/maps/place/x"),
        )
    }

    private fun opener(link: String): Opener {
        val info = packages.resolveActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addCategory(Intent.CATEGORY_DEFAULT).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        // Without a choice made, what answers is Android's own question.
        if (info == null || info.packageName == "android" || info.name.contains("ResolverActivity")) return Opener(null, null, false)
        return Opener(info.packageName, info.applicationInfo.loadLabel(packages).toString(), info.packageName == context.packageName)
    }

    /** Makes Android ask which app opens a kind of link: choosing this one "always" settles it. */
    fun ask(trips: Boolean): Intent = Intent(Intent.ACTION_VIEW, (if (trips) TRIPS else PLACES).toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The system's page where an app is given its links, or loses them. */
    fun page(app: String = context.packageName): Intent = Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, "package:$app".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    companion object {
        private const val MARK = "beyondmaps=default"
        private const val PLACES = "geo:0,0?$MARK"
        private const val TRIPS = "google.navigation:q=0,0&$MARK"

        /** The link was only sent to settle who opens it. */
        fun isCheck(link: String): Boolean = link.endsWith(MARK)
    }
}
