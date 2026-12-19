import ru.bruce.dispatcherinbox.ui.capture.WaveRibbon
import ru.bruce.dispatcherinbox.assistant.OneFrameGate
import ru.bruce.dispatcherinbox.ui.queue.*
import java.awt.Color
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import java.io.File
import kotlin.math.*

fun main(args: Array<String>) {
    check(deliverySection("synced",true,false)==DeliverySection.HIDDEN)
    check(deliverySection("synced",true,true)==DeliverySection.HIDDEN)
    check(deliverySection("synced",false,false)==DeliverySection.UNVERIFIED)
    check(deliverySection("synced",false,true)==DeliverySection.SENT)
    for (s in listOf("queued","syncing","error")) for (hidden in listOf(false,true))
        check(deliverySection(s,hidden,false)==DeliverySection.PENDING)
    println("Разделение: прежний архив, нет квитанции, доставлено, активные статусы: OK")
    fun simulate(step: Long, until: Long): Pair<WaveRibbon, Int> {
        val ribbon = WaveRibbon(); var changed = 0; var prev = 0f
        for (t in 0L..until step step) {
            val stamp = (t / 128) * 128
            ribbon.frame(t, minOf(stamp,1024), if (stamp in 128..1024) 0.6f else 0f)
            val h = ribbon.height(31)
            if (t <= 100) check(h == 0f)
            if (h != prev && t % 128 != 0L) changed++
            check(h in 0f..1f); prev = h
        }
        return ribbon to changed
    }
    val fast = simulate(8, 960); val slow = simulate(16, 960)
    check(fast.second > 20)
    check((0..31).maxOf { abs(fast.first.height(it) - slow.first.height(it)) } < 0.065)
    check((0..31).all { simulate(16,5008).first.height(it) == 0f })
    val stalled = WaveRibbon()
    for (t in 0L..4000 step 16) stalled.frame(t,0,1f)
    check((0..31).all { stalled.height(it) == 0f })
    var disposed = 0; var accepted = 0; var denied = 0; var live = true
    val gate = OneFrameGate<Int> { disposed++ }
    val done: (Int?,String?)->Unit = { value,_ -> if (value==null) denied++ else accepted++ }
    gate.open("a",{live},done); check(gate.live("a")); gate.finish("a",10,null); gate.finish("a",10,null)
    gate.open("b",{live},done); gate.finish("a",10,null); live=false; gate.finish("b",10,null)
    gate.open("c",{true},done); gate.finish("c",null,"Отмена"); gate.finish("c",1,null)
    val fresh = OneFrameGate<Int> { disposed++ }; fresh.finish("c",1,null)
    check(accepted==1 && denied==2 && disposed==5)
    println("Модель Kotlin: тишина, пропажа данных, независимые 8/16 мс, плавность; снимок: успех, дубль, старый запрос, потеря фокуса, отмена, новый процесс: OK")
    for (width in listOf(360,390)) {
        val height=60
        val image=BufferedImage(width,height,BufferedImage.TYPE_INT_RGB)
        val g=image.createGraphics();g.color=Color(0x23242c);g.fillRect(0,0,width,height)
        val n=((width-72)*.94).toInt(); val x0=(width-n)/2
        g.color=Color(0x5b476e);g.drawLine(x0,height/2,x0+n,height/2)
        val wave=WaveRibbon()
        for(t in 0L..1760 step 16) {
            val s=t/80*80;wave.frame(t,s,if (s in 320..1440)(0.2+0.65*abs(sin(s/240.0))).toFloat() else 0f)
        }
        g.color=Color(0xbea6f4)
        repeat(32){ val v=(wave.height(it)*height*.92).toInt();if(v>0)g.fillRoundRect(x0+(it+.5f).times(n/32f).toInt(),(height-v)/2,3,v,3,3) }
        g.dispose();ImageIO.write(image,"png",File(args.first(),"wave-${width}.png"))
    }
}
