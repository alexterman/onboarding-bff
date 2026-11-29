package onboarding.bff.integrations.recaptcha

data class RecaptchaSettings(
    val projectId: String,
    val siteKey: String,
    val credentialsFile: String,
) {
    companion object {
        fun from(config: RecaptchaConfig): RecaptchaSettings? {
            val required =
                mapOf(
                    "project-id" to config.projectId(),
                    "site-key" to config.siteKey(),
                    "credentials-file" to config.credentialsFile(),
                )
            val missing = required.filterValues { it.isEmpty }.keys
            if (missing.size == required.size) return null

            check(missing.isEmpty()) { "reCAPTCHA settings are incomplete, missing: ${missing.joinToString()}" }
            return RecaptchaSettings(
                config.projectId().get(),
                config.siteKey().get(),
                config.credentialsFile().get(),
            )
        }
    }
}
