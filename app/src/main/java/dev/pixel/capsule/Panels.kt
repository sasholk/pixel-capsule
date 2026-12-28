package dev.pixel.capsule

import android.graphics.*
import kotlin.math.*

private val olive=0xffd6e5a8.toInt()

fun Canvas.cover(x:Float,y:Float,r:Float,ocean:Boolean) {
    save()
    clipPath(Path().apply { addCircle(x,y,r,Path.Direction.CW) })
    val p=Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader=LinearGradient(x,y-r,x,y+r,if(ocean) 0xff4089bd.toInt() else 0xffda6147.toInt(),
        if(ocean) 0xffd2f5ff.toInt() else 0xffffd581.toInt(),Shader.TileMode.CLAMP)
    drawCircle(x,y,r,p)
    p.shader=null
    p.color=0xfffdf2d0.toInt()
    drawCircle(x,y-r*.15f,r*.34f,p)
    for(k in 0..2) {
        p.color=(if(ocean) 0xff30648b else 0xff8e4840).toInt()-0x151515*k
        val path=Path()
        path.moveTo(x-r,y+r)
        for(i in -30..30) path.lineTo(x+r*i/30,y+r*(.05f+k*.24f+.16f*sin(i*.12f+k*2)))
        path.lineTo(x+r,y+r)
        drawPath(path,p)
    }
    restore()
}

fun Demo.panel(c:Canvas) = with(c) {
    when(s.card) {
        Card.MUSIC -> {
            val accent=if(s.ocean) 0xffbde8ff.toInt() else 0xffffc496.toInt()
            cover(75f,103f,43f,s.ocean)
            label(if(s.ocean) "Tide" else "Orbit",160f,76f,22f)
            label(if(s.ocean) "Luma" else "Mira",159f,102f,16f,Color.LTGRAY)
            for(i in 0..210) box(134f+i,130+4*sin(i/9f),3f,4f,if(i<94) accent else Color.DKGRAY)
            button(54f,171f,74f,"◀◀"){s.ocean=!s.ocean}
            button(262f,171f,74f,"▶▶"){s.ocean=!s.ocean}
            for(i in 0..11) box(185.5f+22*cos(i*PI/6).toFloat(),184.5f+22*sin(i*PI/6).toFloat(),19f,19f,accent)
            box(169f,168f,52f,52f,accent)
            label(if(s.playing) "Ⅱ" else "▶",195f,194f,23f,Color.BLACK)
            // The central control uses the same touch bounds as adjacent buttons.
            registerPlay()
        }
        Card.GYM -> {
            label("Відпочинок",195f,71f,16f,olive)
            label(time(),195f,121f,48f)
            button(33f,172f,100f,"Спочатку"){s.remaining=90000;s.running=false}
            button(145f,172f,100f,if(s.running) "Пауза" else "Старт",true){
                if(s.remaining==0L) s.remaining=90000
                s.running=!s.running
            }
            button(257f,172f,100f,"+15 с"){s.remaining+=15000}
        }
        Card.QUICK, Card.HOME -> {
            val home=s.card==Card.HOME
            label(s.card.title,195f,68f,20f)
            val names=if(home) listOf("Світло","Бойлер") else listOf("Ліхтарик","Звук","Bluetooth","Тиша")
            names.forEachIndexed { i,t ->
                val j=if(home) i+4 else i
                button(30f+i%2*170,100f+i/2*58,160f,t,s.switches[j]){s.switches[j]=!s.switches[j]}
            }
            if(home) label("Демо без підключення",195f,184f,14f,olive)
        }
        Card.MESSAGE -> {
            label("Telegram",195f,74f,18f,olive)
            label("Вип’ємо кави?",195f,123f,24f)
            button(88f,166f,214f,"Відповісти",true){note("Демо · повідомлення не надсилаються")}
        }
        Card.POWER -> {
            label("Заряджання",195f,75f,17f,olive)
            label("78%  ·  18 Вт",195f,127f,34f)
            box(55f,180f,280f,14f,Color.DKGRAY)
            box(55f,180f,218f,14f,olive)
        }
        Card.GRID -> {
            label("До відключення",195f,76f,18f,olive)
            label("02:15",195f,129f,48f)
            label("16:00 – 18:00  ·  приклад",195f,190f)
        }
        Card.CAR -> {
            label("Nissan Rogue",195f,86f,25f)
            label("Bluetooth  ·  демо",195f,126f,16f,olive)
            button(85f,168f,220f,"Музика",true){ s.select(Card.MUSIC) }
        }
    }
}
