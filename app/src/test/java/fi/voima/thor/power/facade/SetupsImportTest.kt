package fi.voima.thor.power.facade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.PowerStore
import fi.voima.thor.power.store.SetupFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SetupsImportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val tables = MutableStateFlow<Tables?>(Tables.read(FakeThor.fs()))
    private val core = PowerCore(
        store, FakeEngine(), FakeEnv(), MutableStateFlow(HelperStatus.Stopped), MutableStateFlow<AutoStatus?>(null),
        MutableStateFlow(null), tables, MutableStateFlow(PowerSample()), CoroutineScope(Dispatchers.Unconfined),
    )

    private fun saved() = store.value.setups.map { Triple(it.name, it.cpuKhz, it.gpuKhz) }

    @Test fun exportIsNullWithoutSetups() {
        assertNull(core.exportSetups())
    }

    @Test fun exportThenImportGivesTheSameSetups() {
        core.createSetup("Quiet", Limits(mapOf(0 to 1_497_600, 3 to 2_016_000, 7 to 2_419_200), 492_000))
        core.createSetup("Cool", Limits(mapOf(7 to 1_804_800), null))
        val before = saved()
        val json = core.exportSetups()!!

        val o = JSONObject(json)
        assertEquals(SetupFile.FORMAT, o.getString("format"))
        assertEquals(1, o.getInt("version"))
        assertEquals("QCS8550", o.getString("soc"))
        val first = o.getJSONArray("setups").getJSONObject(0)
        assertEquals(2_016_000, first.getJSONObject("cpu").getInt("3"))
        assertEquals(492_000, first.getInt("gpu"))

        core.deleteAllSetups()
        assertEquals(ImportResult.Imported(2), core.importSetups(json))
        assertEquals(before, saved())
        assertEquals("Imported 2 profiles", ImportResult.Imported(2).text)
        assertEquals("Imported 1 profile", ImportResult.Imported(1).text)
    }

    @Test fun importSnapsEveryValueToTheTables() {
        val json = """
            {"format":"voimathor-power-setups","version":1,"soc":"QCS8550","setups":[
              {"name":"Quiet","cpu":{"0":1500000,"3":2000000,"7":2300000},"gpu":500000},
              {"cpu":{"7":9999999}}
            ]}
        """.trimIndent()
        assertEquals(ImportResult.Imported(2), core.importSetups(json))
        assertEquals(
            listOf(
                Triple("Quiet", mapOf(0 to 1_401_600, 3 to 2_016_000, 7 to 2_419_200), 492_000),
                Triple(SetupFile.UNNAMED, mapOf(7 to 3_187_200), null),
            ),
            saved(),
        )
    }

    @Test fun nameClashesGetANumber() {
        core.createSetup("Quiet", Limits())
        val json = """{"format":"voimathor-power-setups","version":1,"setups":[
            {"name":"Quiet","cpu":{"0":2016000}},{"name":"Quiet","cpu":{"0":2016000}},{"name":"","gpu":295000}]}"""
        assertEquals(ImportResult.Imported(3), core.importSetups(json))
        assertEquals(listOf("Quiet", "Quiet (2)", "Quiet (3)", SetupFile.UNNAMED), store.value.setups.map { it.name })
    }

    @Test fun anotherSocSkipsTheFileAndAMissingSocIsAccepted() {
        val ours = """{"format":"voimathor-power-setups","version":1,"soc":"SM8650","setups":[{"name":"A","cpu":{"0":2016000}}]}"""
        assertEquals(ImportResult.Failed(ImportResult.otherSoc("SM8650")), core.importSetups(ours))
        assertTrue(store.value.setups.isEmpty())

        val noSoc = """{"format":"voimathor-power-setups","version":1,"setups":[{"name":"A","cpu":{"0":2016000}}]}"""
        assertEquals(ImportResult.Imported(1), core.importSetups(noSoc))
    }

    @Test fun garbageGivesAReason() {
        val notSetups = ImportResult.Failed(ImportResult.NOT_SETUPS)
        for (text in listOf("", "hello", "[1,2]", "{}", """{"format":"other","setups":[]}""", """{"format":"voimathor-power-setups","version":2,"setups":[]}""", """{"schemaVersion":1,"profiles":[]}""")) {
            assertEquals(text, notSetups, core.importSetups(text))
        }
        val nothing = ImportResult.Failed(ImportResult.NOTHING)
        assertEquals(nothing, core.importSetups("""{"format":"voimathor-power-setups","version":1,"setups":[]}"""))
        assertEquals(nothing, core.importSetups("""{"format":"voimathor-power-setups","version":1,"setups":[{"name":"X","cpu":{}}]}"""))
        assertEquals(nothing, core.importSetups("""{"format":"voimathor-power-setups","version":1,"setups":[{"name":"X","cpu":{"x":1}}]}"""))
        assertTrue(store.value.setups.isEmpty())
    }

    @Test fun withoutTablesValuesAreKeptAsRead() {
        tables.value = null
        core.importSetups("""{"format":"voimathor-power-setups","version":1,"setups":[{"name":"A","cpu":{"0":1500000},"gpu":500000}]}""")
        assertEquals(listOf(Triple("A", mapOf(0 to 1_500_000), 500_000)), saved())
    }
}
