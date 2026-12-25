
package com.twinview.app.data.repository

import com.twinview.app.data.remote.api.DinoApi
import com.twinview.app.data.remote.dto.DinoComparisonResponse
import com.twinview.app.domain.repository.DinoRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File

class DinoRepositoryImpl(
    private val api: DinoApi
) : DinoRepository {

    override suspend fun compareImages(
        image1: File,
        image2: File
    ): Result<DinoComparisonResponse> = withContext(Dispatchers.IO) {

        runCatching {
            require(image1.exists() && image1.isFile) {
                "First image does not exist"
            }

            require(image2.exists() && image2.isFile) {
                "Second image does not exist"
            }

            require(image1.length() > 0 && image2.length() > 0) {
                "Selected image is empty"
            }

            fun createPart(name: String, file: File): MultipartBody.Part {
                val body = file.asRequestBody(
                    "image/jpeg".toMediaType()
                )

                return MultipartBody.Part.createFormData(
                    name,
                    file.name,
                    body
                )
            }

            api.compareImages(
                image1 = createPart("image1", image1),
                image2 = createPart("image2", image2)
            )
        }
    }
}
