
package com.twinview.app.data.remote.api

import com.twinview.app.data.remote.dto.DinoComparisonResponse
import okhttp3.MultipartBody
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part

interface DinoApi {

    @Multipart
    @POST("compare-images")
    suspend fun compareImages(
        @Part image1: MultipartBody.Part,
        @Part image2: MultipartBody.Part
    ): DinoComparisonResponse
}
