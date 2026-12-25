package ru.bruce.dispatcherinbox

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource
import java.io.File
import java.util.UUID

/** Только для чистого эмулятора: не даём материалам предыдущего UI-теста подменить
 * условие «новый пустой редактор». Оба журнала остаются в приватном каталоге приложения;
 * оригиналы, сохранённые события и содержимое Room не трогаем. */
internal class EmulatorDraftFixture : ExternalResource() {
    private lateinit var root: File
    private lateinit var saved: File
    private val filenames = listOf("capture-manual.json","capture-manual.json.bak","capture-manual.json.new")
    override fun before() {
        check(Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish")) {
            "Изолирующий тест разрешён только на эмуляторе, не на пользовательском телефоне"
        }
        root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        saved = File(root,"ui-fixtures/"+UUID.randomUUID()).apply { check(mkdirs()) }
        for (name in filenames) File(root,name).takeIf { it.isFile }?.let { check(it.renameTo(File(saved,"before-"+name))) }
    }
    override fun after() {
        for (name in filenames) {
            File(root,name).takeIf { it.isFile }?.let { check(it.renameTo(File(saved,"after-"+name))) }
            File(saved,"before-"+name).takeIf { it.isFile }?.let { check(it.renameTo(File(root,name))) }
        }
    }
}
