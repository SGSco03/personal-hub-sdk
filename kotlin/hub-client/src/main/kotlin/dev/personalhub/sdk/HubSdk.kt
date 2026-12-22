package dev.personalhub.sdk

/** The SDK itself. */
object HubSdk {
    /** This SDK's version (from version.properties). */
    const val VERSION: String = GENERATED_VERSION

    /** The version of the Hub's app API this SDK speaks (spec/APPS.md). */
    const val PROTOCOL: Int = 1
}
