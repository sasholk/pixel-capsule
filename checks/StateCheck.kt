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
    println("State checks passed")
}
