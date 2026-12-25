
package com.twinview.app.data.remote.dto

import com.google.gson.annotations.SerializedName

data class DinoComparisonResponse(
    val success: Boolean,

    val device: String,

    @SerializedName("similarity_score")
    val similarityScore: Double,

    @SerializedName("similarity_percentage")
    val similarityPercentage: Double,

    val message: String
)
