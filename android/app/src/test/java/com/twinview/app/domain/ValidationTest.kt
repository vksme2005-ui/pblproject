package com.twinview.app.domain

import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.InspectionCondition
import com.twinview.app.domain.model.MaintenanceType
import com.twinview.app.domain.validation.Issue
import com.twinview.app.domain.validation.Rules
import com.twinview.app.domain.validation.Specifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidationTest {
    @Test fun emailRules() {
        assertTrue(Rules.isEmail("tech@plant.co.in"))
        assertTrue(Rules.isEmail("  a.b+c@x.io "))
        assertFalse(Rules.isEmail("no-at.example.com"))
        assertFalse(Rules.isEmail("a@b"))
    }

    @Test fun passwordRulesMatchSupabaseLettersDigits() {
        assertEquals(Issue.PASSWORD_TOO_SHORT, Rules.passwordIssue("ab1"))
        assertEquals(Issue.PASSWORD_WEAK, Rules.passwordIssue("abcdefgh"))
        assertEquals(Issue.PASSWORD_WEAK, Rules.passwordIssue("12345678"))
        assertNull(Rules.passwordIssue("turbine42"))
    }

    @Test fun specificationsRoundTrip() {
        val parsed = Specifications.parse("Power: 5.5 kW\n\n Speed :3000 rpm\nPower: 7.5 kW")!!
        assertEquals(listOf("Speed", "Power"), parsed.keys.toList())
        assertEquals("7.5 kW", parsed["Power"])
        assertEquals(parsed, Specifications.parse(Specifications.format(parsed)))
    }

    @Test fun specificationsRejectLinesWithoutKey() {
        assertNull(Specifications.parse("just text"))
        assertNull(Specifications.parse(": value"))
        assertEquals(emptyMap<String, String>(), Specifications.parse("   \n"))
    }

    @Test fun enumsUseWireValuesWithSafeFallback() {
        assertEquals(AssetStatus.UNDER_MAINTENANCE, AssetStatus.from("under_maintenance"))
        assertEquals(AssetStatus.ACTIVE, AssetStatus.from("bogus"))
        assertEquals(MaintenanceType.INSPECTION_FOLLOW_UP, MaintenanceType.from("inspection_follow_up"))
        assertEquals(InspectionCondition.FAIR, InspectionCondition.from(null))
    }

    @Test fun parsers() {
        assertNull(Rules.parseDate("2026-02-30"))
        assertEquals("2026-02-28", Rules.parseDate(" 2026-02-28 ").toString())
        assertNull(Rules.parseMoney("12,5"))
        assertEquals(42, Rules.parseInt("42"))
    }
}
