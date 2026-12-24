package ir.rahgozar.vpn.data

import android.content.Context
import ir.rahgozar.vpn.net.LinkParser

/**
 * Public links tested on the build day and shipped inside the APK.
 *
 * Without one working server nothing can be downloaded and no tunnel can come
 * up, so a network that resets the fetch to a channel leaves the app with an
 * empty list and no way out. These give it one foot in the door; the sources
 * replace them as soon as a connection exists.
 */
object Bootstrap {

    private const val ASSET = "bootstrap.txt"
    const val SOURCE = "builtin"

    fun profiles(context: Context): List<Profile> = runCatching {
        context.assets.open(ASSET).bufferedReader().useLines { lines ->
            lines.map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .mapIndexedNotNull { index, link -> LinkParser.parse(link, SOURCE, index)?.profile }
                .toList()
        }
    }.getOrDefault(emptyList())
}
