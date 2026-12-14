package dev.jellyboost.data.userdata

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import io.kotest.matchers.shouldBe
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

internal class WorkManagerUserDataSyncSchedulerTest {
    private val context = mockk<Context>()
    private val workManager = mockk<WorkManager>(relaxed = true)
    private val scheduler = WorkManagerUserDataSyncScheduler(context)

    @BeforeEach
    fun stubWorkManager() {
        mockkObject(WorkManager.Companion)
        every { WorkManager.Companion.getInstance(any()) } returns workManager
    }

    @AfterEach
    fun tearDown() = unmockkAll()

    @Test
    fun `a trigger drains at once under its own name, whatever the backoff drain is doing`() {
        val request = slot<OneTimeWorkRequest>()

        scheduler.enqueueTriggered()

        // Nothing about the backoff drain is read: a long backoff it is parked in cannot hold this one up.
        verify(exactly = 1) {
            workManager.enqueueUniqueWork("user-data-sync-trigger", ExistingWorkPolicy.REPLACE, capture(request))
        }
        confirmVerified(workManager)
        request.captured.workSpec.input
            .getString(UserDataSyncWorker.KEY_DRAIN) shouldBe Drain.TRIGGERED.name
    }

    @Test
    fun `a failed run's drain keeps the one already scheduled, under the backoff name`() {
        val request = slot<OneTimeWorkRequest>()

        scheduler.enqueue()

        verify(exactly = 1) {
            workManager.enqueueUniqueWork("user-data-sync", ExistingWorkPolicy.KEEP, capture(request))
        }
        confirmVerified(workManager)
        request.captured.workSpec.input
            .getString(UserDataSyncWorker.KEY_DRAIN) shouldBe Drain.BACKOFF.name
    }
}
