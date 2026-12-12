package dev.jellyboost.core.network.jellyboost.di

import dev.jellyboost.core.network.jellyboost.JellyboostAuthInterceptor
import dev.jellyboost.core.network.jellyboost.TestSession
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class JellyboostModuleTest {
    @Test
    fun `the auth interceptor is a network interceptor, so every redirect hop is checked`() {
        val interceptor = JellyboostAuthInterceptor(TestSession().provider)

        val client = JellyboostModule.provideJellyboostHttpClient(interceptor)

        client.networkInterceptors shouldBe listOf(interceptor)
        client.interceptors.shouldBeEmpty()
    }
}
