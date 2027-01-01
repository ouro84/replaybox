package com.replaybox.app.ui

import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme

// Rules of the « En direct » row and the « Direct » screen, without any Compose or Android type.

/**
 * Where the focus goes among the Chaînes of one place (Home's row, the « Direct » screen): the card
 * focused last there, until a Chaîne plays; then the last Chaîne watched, whichever card opened the
 * player (the viewer may have zapped); else the first one.
 */
class LiveFocus {
    private var browsed: LiveChannelId? = null
    private var browsedAt = 0

    /** What [bringsIntoView] was last true for. */
    private var broughtLast: LiveChannelId? = null
    private var broughtAt = 0

    /** [plays] is LastLiveChannels.plays: a later value means that a Chaîne played since. */
    fun onFocused(id: LiveChannelId, plays: Int) {
        browsed = id
        browsedAt = plays
    }

    /** Forgets the card focused last: the next target is the last Chaîne watched. */
    fun reset() {
        browsed = null
    }

    /** Null when no Chaîne is [listed]. */
    fun target(listed: List<LiveChannelId>, last: LiveChannelId?, plays: Int): LiveChannelId? =
        browsed?.takeIf { browsedAt == plays && it in listed }
            ?: resting(listed, last)

    /** The target of a place nobody browsed yet, or left by Back to the top of Home. */
    fun resting(listed: List<LiveChannelId>, last: LiveChannelId?): LiveChannelId? =
        last?.takeIf { it in listed } ?: listed.firstOrNull()

    /**
     * On a phone, where no focus holds a card: whether to scroll to the [last] Chaîne now. Once, then
     * only after a Chaîne played or [last] changed; meanwhile the scroll is the viewer's.
     */
    fun bringsIntoView(listed: List<LiveChannelId>, last: LiveChannelId?, plays: Int): Boolean {
        if (last == null || last !in listed) return false
        if (last == broughtLast && plays == broughtAt) return false
        broughtLast = last
        broughtAt = plays
        return true
    }
}

/**
 * The focus the « Direct » screen places by itself, for one time on screen. The sources answer one by
 * one: until all did, the focus follows its target, unless the viewer pressed a key ([touched]).
 * Then only the focused Chaîne leaving the list moves it.
 */
internal class LivePlacement(private val focus: LiveFocus) {
    /** The viewer pressed a key in the grid. */
    var touched = false
    private var placed = false
    private var settled = false

    /** The Chaîne to focus and bring into view; null leaves everything where it is. */
    fun next(
        listed: List<LiveChannelId>,
        focused: LiveChannelId?,
        /** Every source answered, or failed. */
        answered: Boolean,
        last: LiveChannelId? = null,
        plays: Int = 0,
        mobile: Boolean = false,
    ): LiveChannelId? {
        if (listed.isEmpty()) return null
        val brings = mobile && focus.bringsIntoView(listed, last, plays)
        // Touch focuses nothing: once placed, only the last Chaîne coming in with the first answers
        // moves the grid. One that was down and comes back later does not.
        val stays = if (mobile && focused == null) placed && (settled || !brings) else focused in listed && (touched || settled)
        placed = true
        settled = answered
        if (stays) return null
        return focus.target(listed, last, plays).takeIf { it != focused }
    }
}

/**
 * « 2 · France 2 », « 28 · Bretagne »; the name alone when the TNT number is unknown (0), as in the live
 * player. A local antenna has its short name: [liveCardLine] says whose it is.
 */
internal fun liveCardTitle(channel: LiveChannel): String {
    val name = channel.antenna?.name ?: channel.name
    return if (channel.number > 0) "${channel.number} · $name" else name
}

/** The second line of a card: the programme, else [onAir] (« En direct »), after « France 3 » for its antennas. */
internal fun liveCardLine(channel: LiveChannel, onAir: String): String =
    channel.now?.title ?: channel.antenna?.let { "${it.network} · $onAir" } ?: onAir

/** « 20:55 – 22:40 ». */
internal fun hours(programme: LiveProgramme): String = "${clockTime(programme.startAt)} – ${clockTime(programme.endAt)}"

/** Home's detail panel for a live card: its programme, else the Chaîne with [onAir] (« En direct »). */
internal fun liveFeatured(channel: LiveChannel, onAir: String): Featured {
    val now = channel.now ?: return Featured(channel.name, onAir, null, null)
    return Featured(
        title = now.title,
        meta = "${channel.name} · ${hours(now)}",
        detail = now.subtitle,
        backdropUrl = now.imageUrl,
    )
}

internal const val RAIL_LIVE = "rail:live"

private const val LIVE_KEY = "live:"

/** Home focus key of a live card. */
internal fun liveKey(id: LiveChannelId): String = LIVE_KEY + id.value

/** The Chaîne of a Home focus key; null for any other card or button. */
internal fun liveChannelOf(focusKey: String?): LiveChannelId? =
    focusKey?.takeIf { it.startsWith(LIVE_KEY) }?.let { LiveChannelId(it.removePrefix(LIVE_KEY)) }

/** Home's rails with « En direct » in its place: right under « À suivre », else first. */
internal fun withLiveRail(rails: List<String>): List<String> {
    val at = liveRailIndex(rails)
    return rails.take(at) + RAIL_LIVE + rails.drop(at)
}

private fun liveRailIndex(rails: List<String>): Int = if (rails.firstOrNull() == RAIL_UP_NEXT) 1 else 0

/**
 * Whether « En direct » can take its place in [rails] (Home's, without it) and leave alone what the
 * viewer is on. Above the first visible rail ([firstVisibleKey]) the list keeps its anchor: nothing
 * on screen moves. Below it, everything under « À suivre » moves down one rail: fine while the focus
 * ([focusKey]) is higher, or, without any focus in the rails, while the list is [atRest] (not
 * scrolled at all). Otherwise it waits; a focused card pushed off the screen loses the focus.
 */
internal fun liveRailMayEnter(rails: List<String>, firstVisibleKey: Any?, atRest: Boolean, focusKey: String?): Boolean {
    val at = liveRailIndex(rails)
    val firstVisible = rails.indexOf(firstVisibleKey)
    if (firstVisible < 0 || at <= firstVisible) return true
    val focusRail = railOf(focusKey) ?: return atRest
    return rails.indexOf(focusRail) < at
}
