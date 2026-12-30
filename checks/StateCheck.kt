import dev.pixel.capsule.*
fun main() {
    val s = State()
    s.swipe(35f, 2f)
    check(!s.expanded && s.card == Card.MUSIC)
    s.swipe(60f, 4f)
    check(s.card == Card.CAR && s.expanded)
    s.swipe(-60f, 4f)
    check(s.card == Card.MUSIC)
    s.swipe(0f, -50f)
    check(!s.expanded)
    s.tick(91000)
    check(s.remaining == 90000L)
    s.running = true
    s.tick(91000)
    check(s.card == Card.GYM && !s.running && s.remaining == 0L)
    check(LivePolicy.visible(true,true,false,true,true,false))
    for(i in 0..5) {
        check(!LivePolicy.visible(i!=0, i!=1, i==2, i!=3, i!=4, i==5))
    }
    check(LivePolicy.position(200, 100, 500, 1.5f, 900) == 800L)
    check(LivePolicy.position(200, 100, 500, 0f, 900) == 200L)
    check(LivePolicy.position(200, 100, 900, 1f, 900) == 900L)
    check(LivePolicy.position(-1, 100, 900, 1f, 900) == 0L)
    val paused = LivePolicy.YTM to false
    val playing = LivePolicy.YTM to true
    fun pick(vararg sessions: Pair<String, Boolean>) =
        LivePolicy.choose(sessions.toList(), { it.first }, { it.second })
    check(pick("other" to true, paused) == null)
    check(pick(paused, playing) == playing)
    check(pick(paused) == null)
    check(pick(playing) == playing)
    fun shown(shade: Boolean, session: Pair<String, Boolean>) =
        LivePolicy.visible(true, true, false, true, true, shade) && pick(session) != null
    check(shown(false, playing))
    check(!shown(true, playing))
    check(!shown(true, paused))
    check(!shown(false, paused))
    check(!shown(true, playing))
    check(shown(false, playing))
    checkPanelMotion()
    checkOverlay()
    checkActivities()
    println("State checks passed")
}

private fun checkPanelMotion() {
    check(PanelMotion.detailsAlpha(0f) == 0f && PanelMotion.detailsAlpha(1f) == 1f)
    check(PanelMotion.compactAlpha(0f) == 1f && PanelMotion.controlsAlpha(1f) == 1f)
    for (row in 0..3) check(PanelMotion.rowAlpha(.45f, row) == 0f && PanelMotion.rowAlpha(1f, row) == 1f)
    val end = PanelMotion.SETTLE_MS / 1000f
    // Slightly below ROOM: the panel also covers a part of the camera row.
    val limit = PanelMotion.ROOM - .005f
    for (hz in listOf(60, 90, 120)) {
        val frames = (end * hz).toInt()
        for (turn in 1..frames) {
            val x = Spring(0f)
            val y = Spring(0f)
            PanelMotion.aim(x, y, true)
            var peak = 0f
            for (i in 0..turn) {
                val before = x.value
                x.at(i.toFloat() / hz)
                y.at(i.toFloat() / hz)
                check(x.value in before..1f)
                peak = maxOf(peak, y.value)
            }
            // Reverse from every sampled frame: no jump, and the window can shrink at the end.
            val from = x.value to y.value
            PanelMotion.aim(x, y, false)
            x.at(0f)
            y.at(0f)
            check(kotlin.math.abs(x.value - from.first) < 1e-4f && kotlin.math.abs(y.value - from.second) < 1e-4f)
            for (i in 1..frames) { y.at(i.toFloat() / hz); peak = maxOf(peak, y.value) }
            y.at(end)
            check(kotlin.math.abs(y.value) < .005f)
            // And open again halfway through the return.
            y.at(.08f)
            PanelMotion.aim(x, y, true)
            for (i in 0..frames) { y.at(i.toFloat() / hz); peak = maxOf(peak, y.value) }
            y.at(end)
            check(kotlin.math.abs(y.value - 1f) < .005f)
            check(peak <= limit) { "Spring leaves the window: $peak" }
            if (turn == frames) check(peak > 1.02f) { "No visible spring" }
        }
    }
    println("Panel motion checks passed (60/90/120 Hz samples and reversals)")
}

private fun checkOverlay() {
    for (mask in 0..15) {
        check(overlayChange(false, mask and 1 != 0, mask and 2 != 0,
            mask and 4 != 0, mask and 8 != 0) == OverlayChange.REMOVE)
    }
    check(overlayChange(true,true,false,false,true) == OverlayChange.ENTER)
    check(overlayChange(true,true,true,false,true) == OverlayChange.REFRESH)
    check(overlayChange(true,false,true,false,true) == OverlayChange.EXIT)
    check(overlayChange(true,false,true,true,true) == OverlayChange.IGNORE)
    check(overlayChange(true,true,true,true,true) == OverlayChange.RESUME)
    check(overlayChange(true,false,true,false,false) == OverlayChange.REMOVE)
    println("Overlay transition and privacy checks passed")
}

private fun checkActivities() {
    val timer = LiveItem("timer", "Таймер", "01:30", true)
    val watch = LiveItem("watch", "Секундомір", "00:14", true)
    val plug = LiveItem("power", "Живлення", "83%")
    val audio = LiveItem("audio", "Аудіо", "Bluetooth")
    val queue = Activities.ordered(listOf(watch, timer), listOf(audio, plug), true)
    check(queue.map { it.kind } == listOf("audio", "power", "timer", "watch", "music"))
    check(Activities.cycle(queue, "music") == "audio")
    check(Activities.cycle(queue, "timer") == "watch")
    check(Activities.cycle(queue, "audio", -1) == "music")
    check(Activities.cycle(emptyList(), "music") == null)
    check(Activities.ordered(listOf(timer.copy(finished = true)), listOf(plug), true).first().finished)
    check(Activities.ordered(listOf(watch), emptyList(), false) == listOf(watch))
    val done = timer.copy(finished = true)
    val crowded = Activities.ordered(listOf(done), listOf(plug), true)
    check(Activities.current(crowded, listOf(plug), true, "music") == plug)
    check(Activities.current(crowded, listOf(plug), false, "music")?.kind == "music")
    check(Activities.current(crowded, emptyList(), true, null) == done)
    val outage = LiveItem("grid", "Відключення", "28 хв")
    check(Activities.ordered(emptyList(), emptyList(), true, outage).map { it.kind } == listOf("music", "grid"))
    check(Activities.ordered(emptyList(), listOf(outage), true, outage).map { it.kind } == listOf("grid", "music"))
    check(Activities.percent(3, 4) == "75%" && Activities.percent(1, 0) == "—")
}
