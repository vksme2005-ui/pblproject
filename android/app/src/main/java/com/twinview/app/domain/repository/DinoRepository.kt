
package com.twinview.app.domain.repository

import com.twinview.app.data.remote.dto.DinoComparisonResponse
import java.io.File

interface DinoRepository {
    suspend fun compareImages(
        image1: File,
        image2: File
    ): Result<DinoComparisonResponse>
}
