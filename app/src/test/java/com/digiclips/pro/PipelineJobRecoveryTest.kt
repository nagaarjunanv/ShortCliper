package com.digiclips.pro

import com.digiclips.pro.service.JobStatus
import com.digiclips.pro.service.PersistedPipelineJob
import com.digiclips.pro.service.PipelineJobStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PipelineJobRecoveryTest {
    @Test
    fun persistsInterruptedJobAndSupportsSafeCancellation() {
        val tmp = File.createTempFile("job_test", ".json")
        try {
            val store = PipelineJobStore(tmp)
            val job = PersistedPipelineJob(
                jobId = "j1", sourceUriString = "content://video/1", youtubeUrl = "",
                sourceLabel = "Test", durationMs = 180_000L, numClips = 3, clipDurationSec = 30,
                isVertical916 = true, resolutionName = "HD_720", captionsEnabled = true,
                captionLanguageName = "TANGLISH", activeWordColorHex = 0xFFFACC15L,
                hookEnabled = true, customHookText = "", status = JobStatus.RUNNING, lastStage = 2
            )
            store.save(job)
            assertTrue(store.hasInterruptedJob())
            assertEquals(2, store.load()?.lastStage)

            store.updateStatus(JobStatus.CANCELLED, 2)
            assertFalse(store.hasInterruptedJob())
            assertEquals(JobStatus.CANCELLED, store.load()?.status)
        } finally {
            tmp.delete()
        }
    }
}
