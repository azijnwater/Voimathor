package fi.voima.thor.core

import org.junit.rules.ExternalResource
import org.robolectric.shadows.ShadowBuild

/** Runs each test on a Base Thor, for tests that see a driver's file written: an unknown device gets none. Robolectric's own model is unknown. */
class OnAThor : ExternalResource() {
    override fun before() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel(ThorModel.THOR.soc)
    }
}

/** Runs each test as the build for [model], then puts this build's own back. */
class BuiltFor(private val model: ThorModel) : ExternalResource() {
    private val own = Thor.builtFor
    override fun before() { Thor.builtFor = model }
    override fun after() { Thor.builtFor = own }
}
