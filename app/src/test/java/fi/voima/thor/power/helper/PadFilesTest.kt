package fi.voima.thor.power.helper

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.helper.FakeDevice
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.core.helper.key
import fi.voima.thor.core.helper.records
import fi.voima.thor.core.helper.syn
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

/** The button reader on files that stand in for event nodes, with and without the kernel's mask. */
class PadFilesTest {
    @get:Rule val folder = TemporaryFolder()

    /** Read while the reader threads still add to it. */
    private val log = CopyOnWriteArrayList<String>()
    private val warnings = Collections.synchronizedList(mutableListOf<String>())
    private val pushed = Collections.synchronizedList(mutableListOf<HelperPush>())
    private val names = Collections.synchronizedMap(mutableMapOf<FileInputStream, String>())
    private val holds = ComboHolds { 0 }

    private val device = FakeDevice().apply {
        fs.files[InputDeviceList.PATH] = """
            N: Name="gpio-keys"
            H: Handlers=event0
            B: KEY=4 0 8000000000000 0

            N: Name="touchscreen"
            H: Handlers=event3
            B: KEY=400 0 0 0 0 0

            N: Name="Thor Gamepad"
            H: Handlers=event5 js0
            B: KEY=7fff000000000000 0 0 0 0

            N: Name="Paired controller"
            H: Handlers=event9 js1
            B: KEY=7fff000000000000 0 0 0 0
        """.trimIndent()
    }

    /** Two stick packets, then Select and Start down together, then the stick again. */
    @Before fun nodes() {
        val stick = records(abs(0, 900), abs(1, -40), syn())
        put("event0", ByteArray(0))
        put("event5", records(stick, stick, key(314, 1), abs(0, 901), syn(), key(315, 1), syn(), stick))
        put("event9", ByteArray(0))
        holds.watch(listOf(HoldCombo(9, setOf(314, 315), 0, ButtonPress.CLICK)))
    }

    private fun abs(code: Int, value: Int) = InputRecord(InputRecord.EV_ABS, code, value).bytes()

    private fun put(name: String, bytes: ByteArray) = File(folder.root, name).writeBytes(bytes)

    private fun openLogged(node: String): FileInputStream {
        val name = node.substringAfterLast('/')
        log += "open $name"
        return object : FileInputStream(File(folder.root, name)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                log += "read $name"
                return super.read(b, off, len)
            }
        }.also { names[it] = name }
    }

    private fun files(load: () -> Unit = {}, mask: (FileInputStream) -> Int = { 0 }) =
        PadFiles(load, { file -> log += "mask ${names[file]}"; mask(file) }, { warnings += it }, ::openLogged)

    private fun watcher(files: PadFiles) = ButtonWatcher(device, files::open, { holds.active }, { r, _ -> holds.onRecord(r) }) { pushed += it }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!done()) {
            assertTrue("$what never came", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    private fun assertTheComboFires(files: PadFiles) {
        val watcher = watcher(files)
        watcher.update()
        waitFor("the combo") { pushed.isNotEmpty() }
        watcher.close()
        assertEquals(listOf<HelperPush>(HelperPush.Held(9)), pushed.toList())
    }

    @Test fun everyNodeTheWatcherOpensIsMaskedBeforeItsFirstReadAndNoOther() {
        assertTheComboFires(files())
        waitFor("a read of every node") { listOf("event0", "event5", "event9").all { "read $it" in log } }
        val seen = log.toList()
        for (node in listOf("event0", "event5", "event9")) {
            assertEquals(listOf("open $node", "mask $node", "read $node"), seen.filter { it.endsWith(node) }.take(3))
            assertEquals(1, seen.count { it == "mask $node" })
        }
        assertTrue(seen.none { "event3" in it })
        assertEquals(emptyList<String>(), warnings)
    }

    @Test fun aNodeOpenedAgainIsMaskedAgain() {
        val watcher = watcher(files())
        repeat(2) { round ->
            watcher.update()
            waitFor("the mask") { log.count { it == "mask event5" } == round + 1 }
            watcher.close()
        }
    }

    /** The real loader with a path that has no library, as after a broken install. */
    @Test fun withoutTheLibraryTheButtonsStillWork() {
        assertTheComboFires(files(load = { KeyMask.load(folder.root.path) }))
        assertTrue(log.none { it.startsWith("mask") })
        assertEquals(1, warnings.size)
    }

    @Test fun withoutTheLibraryFolderTheButtonsStillWork() {
        assertTheComboFires(files(load = { KeyMask.load(emptyArray<String>()[2]) }))
        assertEquals(1, warnings.size)
    }

    @Test fun whenTheKernelRefusesTheButtonsStillWork() {
        assertTheComboFires(files(mask = { 22 }))
        assertEquals(1, warnings.size)
        assertTrue(warnings.single(), "errno 22" in warnings.single())
    }

    @Test fun whenTheCallItselfFailsTheButtonsStillWork() {
        assertTheComboFires(files(mask = { throw UnsatisfiedLinkError("set") }))
        assertEquals(1, warnings.size)
    }

    /** A node that is gone is the watcher's to skip, as before. */
    @Test fun aPadThatDisconnectsWhileItOpensLeavesTheOthers() {
        File(folder.root, "event9").delete()
        assertTheComboFires(files())
        assertTrue("mask event9" !in log)
    }

    /** What the kernel passes with the mask on gives the same pushes as the whole stream. */
    @Test fun keysAloneGiveTheSamePushes() {
        put("event5", records(key(314, 1), syn(), key(315, 1), syn()))
        assertTheComboFires(files())
    }
}
