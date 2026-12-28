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
    check(LivePolicy.visible(true,true,false,true,true))
    for(i in 0..4) {
        check(!LivePolicy.visible(i!=0, i!=1, i==2, i!=3, i!=4))
    }
    check(LivePolicy.position(200, 100, 500, 1.5f, 900) == 800L)
    check(LivePolicy.position(200, 100, 500, 0f, 900) == 200L)
    check(LivePolicy.position(200, 100, 900, 1f, 900) == 900L)
    check(LivePolicy.position(-1, 100, 900, 1f, 900) == 0L)
    val candidates = listOf("other" to 4, LivePolicy.YTM to 1, LivePolicy.YTM to 2)
    check(LivePolicy.choose(candidates, {it.first}, {it.second}) == candidates.last())
    check(LivePolicy.choose(candidates.take(1), {it.first}, {it.second}) == null)
    println("State checks passed")
}
