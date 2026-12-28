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
    println("State checks passed")
}
