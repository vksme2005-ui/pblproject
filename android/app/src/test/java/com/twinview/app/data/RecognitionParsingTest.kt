package com.twinview.app.data

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.dto.EnvelopeDto
import com.twinview.app.data.remote.dto.MachineRecognitionDataDto
import com.twinview.app.data.remote.dto.RecognitionSessionDto
import com.twinview.app.ui.assets.MachineIdentificationReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionParsingTest {
    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private val sessionRowsType = TypeToken.getParameterized(List::class.java, RecognitionSessionDto::class.java).type
    private val recognitionResponseType = TypeToken.getParameterized(
        EnvelopeDto::class.java,
        MachineRecognitionDataDto::class.java,
    ).type

    @Test fun postgrestNullRecognitionResultIsParsedAsUnavailable() {
        val rows: List<RecognitionSessionDto> = gson.fromJson(
            """[{"id":"session-1","client_session_id":"client-1","status":"draft",
                "ocr_results":null,"quality_summary":null,"recognition_result":null,
                "candidate_matches":null,"created_at":null,"updated_at":null}]""",
            sessionRowsType,
        )

        val dto = rows.single()
        assertTrue(dto.recognitionResult!!.isJsonNull)
        val session = Mappers.recognitionSession(dto)!!
        assertNull(session.recognitionResultJson)
        assertNull(session.ocrResultsJson)
        assertNull(session.createdAt)
        assertNull(session.updatedAt)
    }

    @Test fun emptyRecognitionObjectIsNotTreatedAsAnAiResult() {
        val dto = gson.fromJson(
            """{"id":"session-2","client_session_id":"client-2","recognition_result":{}}""",
            RecognitionSessionDto::class.java,
        )

        assertNull(Mappers.recognitionSession(dto)!!.recognitionResultJson)
    }

    @Test fun validRecognitionObjectIsPreservedForReview() {
        val rawResult = """{
            "schema":"twinview.machine-recognition.v1",
            "unknown_machine":false,
            "confidence":0.91,
            "fields":{"designation":{"value":"Hydraulic pump","source":"ocr_vision","confidence":0.88}}
        }"""
        val dto = gson.fromJson(
            """{"id":"session-3","client_session_id":"client-3","status":"identified",
                "recognition_result":$rawResult,"ocr_results":{"reading":{"fields":[]}},
                "quality_summary":{"photos":1},"candidate_matches":[],"created_at":"2026-12-11T00:00:00Z"}""",
            RecognitionSessionDto::class.java,
        )

        val mapped = Mappers.recognitionSession(dto)!!
        assertNotNull(mapped.recognitionResultJson)
        assertTrue(mapped.recognitionResultJson!!.contains("Hydraulic pump"))
        assertTrue(mapped.ocrResultsJson!!.contains("reading"))
    }

    @Test fun omittedPreRecognitionFieldsMapToAnIncompleteDraft() {
        val dto = gson.fromJson(
            """{"id":"session-4","client_session_id":"client-4"}""",
            RecognitionSessionDto::class.java,
        )

        val session = Mappers.recognitionSession(dto)!!
        assertEquals("draft", session.status)
        assertNull(session.ocrResultsJson)
        assertNull(session.recognitionResultJson)
        assertNull(session.recognitionEngine)
        assertNull(session.recognitionError)
        assertNull(session.confirmedAssetId)
        assertNull(session.createdAt)
        assertNull(session.updatedAt)
        assertNull(MachineIdentificationReview.parse(session.recognitionResultJson.orEmpty()))
    }

    @Test fun successfulFunctionEnvelopeMapsToAnEditableReview() {
        val json = """{
            "data":{
                "session_id":"session-5","cached":false,"created":true,
                "result":{
                    "schema":"twinview.machine-recognition.v2",
                    "unknown_machine":false,
                    "confidence":0.91,
                    "fields":{
                        "designation":{"value":"Hydraulic pump","source":"ocr_vision","confidence":0.88,"evidence":"label and housing","verification_status":"cross_checked_unverified"},
                        "manufacturer":{"value":"Acme","source":"ocr","confidence":0.96,"evidence":"ACME","verification_status":"ocr_unverified"}
                    },
                    "visible_components":[{"value":"Electric motor","source":"vision","confidence":0.8}],
                    "technical_specifications":[{"name":"Power","value":"15","unit":"kW","source":"ocr","confidence":0.9}],
                    "industrial_intelligence":{"source":"general_knowledge","overview":"A pump transfers fluid.","operating_principle":"An impeller moves fluid.","typical_applications":["General fluid transfer"],"component_functions":[{"component":"impeller","function":"Moves fluid."}],"inspection_points":["Check for visible leakage."],"maintenance_considerations":["Use manufacturer instructions."],"scope_notice":"General information only; not verified for this asset."},
                    "uncertainty":[]
                }
            },
            "error":null
        }"""
        val envelope: EnvelopeDto<MachineRecognitionDataDto> = gson.fromJson(json, recognitionResponseType)
        val reply = Mappers.machineIdentificationReply(envelope.data)

        assertNotNull(reply)
        assertEquals("session-5", reply!!.sessionId)
        assertFalse(reply.cached)
        val review = MachineIdentificationReview.parse(reply.resultJson)
        assertNotNull(review)
        assertFalse(review!!.unknownMachine)
        assertEquals(0.91, review.confidence!!, 0.0001)
        assertEquals("Hydraulic pump", review.field("designation").value)
        assertEquals("ocr_vision", review.field("designation").source)
        assertEquals("Acme", review.field("manufacturer").value)
        assertEquals("Electric motor", review.components.single().value)
        assertEquals("Power: 15 kW", review.specifications.single().display)
        assertEquals("cross_checked_unverified", review.field("designation").verificationStatus)
        assertEquals("label and housing", review.field("designation").evidence)
        assertEquals("A pump transfers fluid.", review.industrialIntelligence?.overview)
        assertEquals("impeller" to "Moves fluid.", review.industrialIntelligence?.componentFunctions?.single())
    }

    @Test fun nullOrIncompleteFunctionResultIsNotReportedAsSuccess() {
        val nullResult: EnvelopeDto<MachineRecognitionDataDto> = gson.fromJson(
            """{"data":{"session_id":"session-6","result":null,"cached":false},"error":null}""",
            recognitionResponseType,
        )
        assertNull(Mappers.machineIdentificationReply(nullResult.data))

        val incompleteResult: EnvelopeDto<MachineRecognitionDataDto> = gson.fromJson(
            """{"data":{"session_id":"session-6","result":{},"cached":false},"error":null}""",
            recognitionResponseType,
        )
        assertNull(Mappers.machineIdentificationReply(incompleteResult.data))
    }

    @Test fun reviewParserHandlesNullableIdentityConfidenceProvenanceAndArrays() {
        val review = MachineIdentificationReview.parse(
            """{"schema":"twinview.machine-recognition.v1","unknown_machine":true,
                "confidence":null,"fields":{"model_number":{"value":null,"source":null,"confidence":null}},
                "visual_description":null,"visible_components":null,"technical_specifications":null,
                "uncertainty":null}""",
        )

        assertNotNull(review)
        assertNull(review!!.confidence)
        assertTrue(review.unknownMachine)
        assertNull(review.field("model_number").value)
        assertEquals("none", review.field("model_number").source)
        assertTrue(review.components.isEmpty())
        assertTrue(review.specifications.isEmpty())
        assertTrue(review.uncertainty.isEmpty())
    }
}
