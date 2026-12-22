package fi.voima.thor.core

import org.junit.rules.ExternalResource

/** Runs each test as the build for [model], then puts this build's own back. */
class BuiltFor(private val model: ThorModel) : ExternalResource() {
    private val own = Thor.builtFor
    override fun before() { Thor.builtFor = model }
    override fun after() { Thor.builtFor = own }
}
