package com.flowseal.tgwsproxy

object ProxySettingsValidator {

    private val SECRET_REGEX = Regex("^[0-9a-fA-F]{32}$")

    data class ValidatedSettings(
        val host: String,
        val port: Int,
        val secret: String,
        val dcIps: String,
        val bufKb: Int,
        val poolSize: Int,
        val logMaxMb: Float,
    )

    sealed class ValidationError {
        data object InvalidHost : ValidationError()
        data object InvalidPort : ValidationError()
        data object InvalidSecret : ValidationError()
        data class InvalidDcIp(val entry: String) : ValidationError()
        data object InvalidBufKb : ValidationError()
        data object InvalidPoolSize : ValidationError()
        data object InvalidLogMaxMb : ValidationError()
    }

    sealed class ValidationResult<out T> {
        data class Ok<T>(val value: T) : ValidationResult<T>()
        data class Err(val error: ValidationError) : ValidationResult<Nothing>()
    }

    fun isValidIpv4(raw: String): Boolean {
        val parts = raw.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() &&
                part.all { it in '0'..'9' } &&
                (part.toIntOrNull()?.let { it in 0..255 } == true)
        }
    }

    fun validateHost(raw: String): ValidationResult<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ValidationResult.Ok("127.0.0.1")
        return if (isValidIpv4(trimmed)) {
            ValidationResult.Ok(trimmed)
        } else {
            ValidationResult.Err(ValidationError.InvalidHost)
        }
    }

    fun validatePort(raw: String): ValidationResult<Int> {
        val port = raw.trim().toIntOrNull()
        return if (port != null && port in 1..65535) {
            ValidationResult.Ok(port)
        } else {
            ValidationResult.Err(ValidationError.InvalidPort)
        }
    }

    fun validateSecret(raw: String): ValidationResult<String> {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty() || SECRET_REGEX.matches(trimmed)) {
            ValidationResult.Ok(trimmed)
        } else {
            ValidationResult.Err(ValidationError.InvalidSecret)
        }
    }

    fun validateDcIps(raw: String): ValidationResult<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ValidationResult.Ok("")

        val entries = trimmed.split(',', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        for (entry in entries) {
            val colonIdx = entry.indexOf(':')
            if (colonIdx <= 0 || colonIdx != entry.lastIndexOf(':')) {
                return ValidationResult.Err(ValidationError.InvalidDcIp(entry))
            }
            val dcStr = entry.substring(0, colonIdx).trim()
            val ipStr = entry.substring(colonIdx + 1).trim()
            val dcId = dcStr.toIntOrNull()
            if (dcId == null || dcId <= 0 || !isValidIpv4(ipStr)) {
                return ValidationResult.Err(ValidationError.InvalidDcIp(entry))
            }
        }
        return ValidationResult.Ok(trimmed)
    }

    fun validateBufKb(raw: String): ValidationResult<Int> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ValidationResult.Ok(256)
        val value = trimmed.toIntOrNull()
        return if (value != null && value in 4..65536) {
            ValidationResult.Ok(value)
        } else {
            ValidationResult.Err(ValidationError.InvalidBufKb)
        }
    }

    fun validatePoolSize(raw: String): ValidationResult<Int> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ValidationResult.Ok(4)
        val value = trimmed.toIntOrNull()
        return if (value != null && value in 0..64) {
            ValidationResult.Ok(value)
        } else {
            ValidationResult.Err(ValidationError.InvalidPoolSize)
        }
    }

    fun validateLogMaxMb(raw: String): ValidationResult<Float> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ValidationResult.Ok(5.0f)
        val normalized = trimmed.replace(',', '.')
        val value = normalized.toFloatOrNull()
        return if (value != null && !value.isNaN() && !value.isInfinite() && value in 0.1f..1024.0f) {
            ValidationResult.Ok(value)
        } else {
            ValidationResult.Err(ValidationError.InvalidLogMaxMb)
        }
    }

    fun validateAll(
        hostRaw: String,
        portRaw: String,
        secretRaw: String,
        dcIpsRaw: String,
        bufKbRaw: String,
        poolSizeRaw: String,
        logMaxMbRaw: String,
    ): ValidationResult<ValidatedSettings> {
        val host = when (val r = validateHost(hostRaw)) {
            is ValidationResult.Ok -> r.value
            is ValidationResult.Err -> return r
        }
        val port = when (val r = validatePort(portRaw)) {
            is ValidationResult.Ok -> r.value
            is ValidationResult.Err -> return r
        }
        val secret = when (val r = validateSecret(secretRaw)) {
            is ValidationResult.Ok -> r.value
            is ValidationResult.Err -> return r
        }
        val dcIps = when (val r = validateDcIps(dcIpsRaw)) {
            is ValidationResult.Ok -> r.value
            is ValidationResult.Err -> return r
        }
        val bufKb = when (val r = validateBufKb(bufKbRaw)) {
            is ValidationResult.Ok -> r.value
            is ValidationResult.Err -> return r
        }
        val poolSize = when (val r = validatePoolSize(poolSizeRaw)) {
            is ValidationResult.Ok -> r.value
            is ValidationResult.Err -> return r
        }
        val logMaxMb = when (val r = validateLogMaxMb(logMaxMbRaw)) {
            is ValidationResult.Ok -> r.value
            is ValidationResult.Err -> return r
        }
        return ValidationResult.Ok(
            ValidatedSettings(
                host = host,
                port = port,
                secret = secret,
                dcIps = dcIps,
                bufKb = bufKb,
                poolSize = poolSize,
                logMaxMb = logMaxMb,
            )
        )
    }
}
