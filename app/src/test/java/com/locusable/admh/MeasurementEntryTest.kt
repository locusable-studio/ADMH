package com.locusable.admh

import com.locusable.admh.domain.card.MeasurementEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasurementEntryTest {
    @Test fun acceptsExplicitReadingsWithTheirOriginalUnits() {
        assertTrue(MeasurementEntry("体重", "68.4", "公斤").hasEvidence("今天体重68.4 公斤"))
        assertTrue(MeasurementEntry("里程", "8万", "公里").hasEvidence("车的总里程8万公里"))
        assertTrue(MeasurementEntry("温度", "零下三", "度").hasEvidence("室温零下三度"))
        assertTrue(MeasurementEntry("用电量", "24", "千瓦时").hasEvidence("用电量24千瓦时"))
    }

    @Test fun rejectsCurrencyEvenWhenTheModelOmitsTheUnit() {
        assertFalse(MeasurementEntry("金额", "20", "").hasEvidence("午饭花了20元"))
        assertFalse(MeasurementEntry("金额", "200", "").hasEvidence("余额是CNY 200"))
        assertFalse(MeasurementEntry("金额", "5", "").hasEvidence("花了$5"))
        assertTrue(runCatching { MeasurementEntry("金额", "20", "元") }.isFailure)
    }

    @Test fun rejectsTruncationAndInventedUnits() {
        assertFalse(MeasurementEntry("里程", "8", "").hasEvidence("里程8万公里"))
        assertFalse(MeasurementEntry("体重", "8.4", "公斤").hasEvidence("体重68.4公斤"))
        assertFalse(MeasurementEntry("温度", "3", "度").hasEvidence("室温零下3度"))
        assertFalse(MeasurementEntry("距离", "80", "公里").hasEvidence("距离80米"))
    }
}
