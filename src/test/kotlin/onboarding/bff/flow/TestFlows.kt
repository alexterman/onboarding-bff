package onboarding.bff.flow

/** Reads a flow document from `src/test/resources/flows`. */
fun flowJson(name: String): String = object {}.javaClass.getResource("/flows/$name")!!.readText()
