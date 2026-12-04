package onboarding.bff.integrations.rest

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class RestOriginShould {
    @ParameterizedTest
    @CsvSource(
        "https://api.example.com/check, https://api.example.com:443",
        "https://api.example.com:443/check, https://api.example.com:443",
        "https://API.Example.com/check, https://api.example.com:443",
        "HTTP://localhost/check, http://localhost:80",
        "http://localhost:18101/post-onboarding, http://localhost:18101",
        "http://localhost:18101/a?x=1, http://localhost:18101",
    )
    fun `give the same origin for the same host however the url is written`(
        url: String,
        expectedOrigin: String,
    ) {
        // When
        val origin = toOrigin(url)

        // Then
        assertThat(origin).isEqualTo(expectedOrigin)
    }
}
