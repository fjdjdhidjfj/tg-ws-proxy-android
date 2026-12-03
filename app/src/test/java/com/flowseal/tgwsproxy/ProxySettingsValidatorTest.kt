package com.flowseal.tgwsproxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxySettingsValidatorTest {

    @Test
    fun `isValidIpv4 accepts valid addresses and rejects invalid ones`() {
        assertTrue(ProxySettingsValidator.isValidIpv4("127.0.0.1"))
        assertTrue(ProxySettingsValidator.isValidIpv4("0.0.0.0"))
        assertTrue(ProxySettingsValidator.isValidIpv4("255.255.255.255"))

        assertFalse(ProxySettingsValidator.isValidIpv4("256.0.0.1"))
        assertFalse(ProxySettingsValidator.isValidIpv4("1.2.3"))
        assertFalse(ProxySettingsValidator.isValidIpv4("1.2.3.4.5"))
        assertFalse(ProxySettingsValidator.isValidIpv4("localhost"))
        assertFalse(ProxySettingsValidator.isValidIpv4("1.2.-1.4"))
        assertFalse(ProxySettingsValidator.isValidIpv4("1..3.4"))
    }

    @Test
    fun `validateHost defaults empty to 127_0_0_1`() {
        val res = ProxySettingsValidator.validateHost("   ")
        assertEquals(ProxySettingsValidator.ValidationResult.Ok("127.0.0.1"), res)
        assertEquals(
            ProxySettingsValidator.ValidationResult.Ok("192.168.1.10"),
            ProxySettingsValidator.validateHost(" 192.168.1.10 "),
        )
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidHost),
            ProxySettingsValidator.validateHost("not-an-ip"),
        )
    }

    @Test
    fun `validatePort checks range 1 to 65535`() {
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(1), ProxySettingsValidator.validatePort("1"))
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(65535), ProxySettingsValidator.validatePort("65535"))
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidPort),
            ProxySettingsValidator.validatePort("0"),
        )
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidPort),
            ProxySettingsValidator.validatePort("65536"),
        )
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidPort),
            ProxySettingsValidator.validatePort("abc"),
        )
    }

    @Test
    fun `validateSecret accepts empty or 32 hex chars`() {
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(""), ProxySettingsValidator.validateSecret(""))
        val validHex = "0123456789abcdefABCDEF0123456789"
        assertEquals(
            ProxySettingsValidator.ValidationResult.Ok(validHex),
            ProxySettingsValidator.validateSecret(" $validHex "),
        )
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidSecret),
            ProxySettingsValidator.validateSecret("012345"),
        )
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidSecret),
            ProxySettingsValidator.validateSecret("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"),
        )
    }

    @Test
    fun `validateDcIps allows empty and comma or newline separated dc ip pairs`() {
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(""), ProxySettingsValidator.validateDcIps(" "))
        val multi = "2:149.154.167.220\n4:149.154.167.220"
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(multi), ProxySettingsValidator.validateDcIps(multi))
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidDcIp("0:1.2.3.4")),
            ProxySettingsValidator.validateDcIps("0:1.2.3.4"),
        )
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidDcIp("2:999.1.1.1")),
            ProxySettingsValidator.validateDcIps("2:149.154.167.220, 2:999.1.1.1"),
        )
    }

    @Test
    fun `validateBufKb poolSize and logMaxMb enforce defaults and bounds`() {
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(256), ProxySettingsValidator.validateBufKb(""))
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(4), ProxySettingsValidator.validateBufKb("4"))
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(65536), ProxySettingsValidator.validateBufKb("65536"))
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidBufKb),
            ProxySettingsValidator.validateBufKb("3"),
        )

        assertEquals(ProxySettingsValidator.ValidationResult.Ok(4), ProxySettingsValidator.validatePoolSize(""))
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(0), ProxySettingsValidator.validatePoolSize("0"))
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(64), ProxySettingsValidator.validatePoolSize("64"))
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidPoolSize),
            ProxySettingsValidator.validatePoolSize("65"),
        )

        assertEquals(ProxySettingsValidator.ValidationResult.Ok(5.0f), ProxySettingsValidator.validateLogMaxMb(""))
        assertEquals(ProxySettingsValidator.ValidationResult.Ok(2.5f), ProxySettingsValidator.validateLogMaxMb("2,5"))
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidLogMaxMb),
            ProxySettingsValidator.validateLogMaxMb("0.05"),
        )
        assertEquals(
            ProxySettingsValidator.ValidationResult.Err(ProxySettingsValidator.ValidationError.InvalidLogMaxMb),
            ProxySettingsValidator.validateLogMaxMb("NaN"),
        )
    }
}
