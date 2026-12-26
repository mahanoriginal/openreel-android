package com.mahanoriginal.openreel.tracker

object PerfBudget {
    // JS & DOM budgets
    const val MAX_TRACKER_PAYLOAD_BYTES = 12 * 1024
    const val MAX_BRIDGE_PAYLOAD_BYTES = 64 * 1024
    const val MAX_JS_TEXT_EXCERPT_CHARS = 2500
    const val MAX_DOM_SCAN_NODES = 1200
    const val MAX_CANDIDATES = 80
    const val MAX_IMAGES = 8
    const val MAX_IMAGES_SHRUNK = 5
    const val OBSERVER_DEBOUNCE_MS = 400L
    const val OBSERVER_MAX_WAIT_MS = 1500L
    const val OBSERVER_ARM_WINDOW_MS = 15_000L
    const val MIN_EXTRACTION_INTERVAL_MS = 2000L
    const val MAX_EXTRACTIONS_PER_PAGE = 7 // 1 initial + 6 updates
    const val MAX_IDENTICAL_SNAPSHOTS = 3

    // Rule engine budgets
    const val MAX_RULE_SELECTOR_CHARS = 300
    const val MAX_RULE_REGEX_CHARS = 160
    const val MAX_RULE_REGEX_INPUT_CHARS = 500
    const val MAX_RULE_CANDIDATES_PER_FIELD = 3
    const val MAX_STORED_RULES = 200
    const val MAX_RULE_BYTES = 2048
    const val MAX_IMPORT_RULES = 1000
    const val MAX_IMPORT_FIELD_CHARS = 500

    // Cache budgets
    const val RESULT_CACHE_TTL_MS = 30L * 24L * 60L * 60L * 1000L
    const val RESULT_CACHE_MAX_DISK = 300
    const val RESULT_CACHE_MAX_MEM = 100
    const val CACHE_FLUSH_DEBOUNCE_MS = 5000L

    // AI & Network budgets
    const val AI_MODEL_ID = "gemini-3.5-flash-lite"
    const val AI_MAX_INPUT_TOKENS = 4000
    const val AI_TARGET_INPUT_TOKENS = 3000
    const val AI_MAX_OUTPUT_TOKENS = 2048
    const val AI_TEST_MAX_OUTPUT_TOKENS = 256
    const val AI_CONNECT_TIMEOUT_MS = 5000
    const val AI_READ_TIMEOUT_MS = 10_000
    const val AI_TEST_READ_TIMEOUT_MS = 60_000
    const val AI_MAX_REQUEST_BYTES = 10 * 1024
    const val AI_MAX_RESPONSE_BYTES = 32 * 1024
    const val AI_PACING_MS = 4500L
    const val AI_AUTO_MAX_PER_HOUR = 6
    const val AI_AUTO_MAX_PER_DAY = 20
    const val AI_QUOTA_DAILY_LIMIT = 500
    const val AI_QUOTA_WARN_THRESHOLD = 450
    const val AI_DOMAIN_RULE_COOLDOWN_MS = 6L * 60L * 60L * 1000L
    const val AI_FAILURE_COOLDOWN_MS = 15L * 60L * 1000L
    const val AI_429_AUTO_MIN_MS = 60L * 60L * 1000L
    const val AI_CIRCUIT_BREAKER_FAILURES = 3
    const val AI_CIRCUIT_BREAKER_MS = 60L * 60L * 1000L

    // Backup & Memory budgets
    const val MAX_BACKUP_IMPORT_BYTES = 25L * 1024L * 1024L
    const val LOW_AVAIL_MEM_BYTES = 800L * 1024L * 1024L
    const val COVER_VALIDATE_TIMEOUT_MS = 5000
    const val COVER_MAX_BYTES = 3 * 1024 * 1024
}
