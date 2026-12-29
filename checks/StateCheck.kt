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
    val full = PanelMotion.durationMs(0f, 1f)
    check(full in 245L..255L)
    check(PanelMotion.durationMs(.75f, 1f) in 120L..130L)
    check(PanelMotion.durationMs(.6f, .6f) == 0L)
    check(PanelMotion.ease(0f) == 0f && PanelMotion.ease(1f) == 1f)
    check(PanelMotion.detailsAlpha(0f) == 0 && PanelMotion.detailsAlpha(1f) == 255)
    check(PanelMotion.needsLargeWindow(true, 0f))
    check(!PanelMotion.needsLargeWindow(false, 0f))
    for (hz in listOf(60, 90, 120)) {
        val frames = (full * hz / 1000).toInt()
        var previous = 0f
        for (i in 1..frames) {
            val current = PanelMotion.ease(i.toFloat() / frames)
            check(current > previous && current <= 1f)
            check(PanelMotion.detailsAlpha(current) >= PanelMotion.detailsAlpha(previous))
            // Reverse from every sampled frame. The window must survive until the final frame.
            var last = current
            val steps = maxOf(1, (PanelMotion.durationMs(current, 0f) * hz / 1000).toInt())
            for (j in 0..steps) {
                val closing = current * (1f - PanelMotion.ease(j.toFloat() / steps))
                if (j == 0) check(closing == current)
                check(closing in 0f..last)
                check(PanelMotion.needsLargeWindow(false, closing) == (j < steps))
                last = closing
            }
            previous = current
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
