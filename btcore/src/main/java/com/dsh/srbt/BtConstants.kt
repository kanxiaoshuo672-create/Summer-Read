package com.dsh.srbt

import java.util.UUID

/**
 * Wire protocol and transfer limits shared by the watch app and the phone companion.
 * Changing [PROTOCOL_VERSION] or [SERVICE_UUID] breaks compatibility with older builds.
 */
object BtConstants {
    val SERVICE_UUID: UUID = UUID.fromString("8e6f2a4c-1b7d-4c9e-9a3f-5d2b8c7e1f60")
    const val SERVICE_NAME = "SummerRead-BT"
    const val PROTOCOL_VERSION = 1

    /** 16 KiB is the negotiated default; both ends may lower it in ACCEPT. */
    const val CHUNK_SIZE = 16 * 1024
    const val MIN_CHUNK_SIZE = 1024
    const val MAX_CHUNK_SIZE = 64 * 1024

    const val MAX_FRAME_BYTES = 512 * 1024
    const val MAX_TEXT_BYTES = 8 * 1024
    const val WINDOW_CHUNKS = 8
    const val ACK_EVERY_CHUNKS = 4

    const val CONNECT_TIMEOUT_MS = 15_000L
    const val HANDSHAKE_TIMEOUT_MS = 8_000L
    const val SETTLE_MS = 700L
    const val ACK_TIMEOUT_MS = 8_000L
    const val SEND_RETRIES = 4
    const val OFFER_TIMEOUT_MS = 60_000L
    const val VERIFY_TIMEOUT_MS = 90_000L
    const val RECONNECT_ATTEMPTS = 5
    const val RECONNECT_DELAY_MS = 5_000L

    const val MAX_FILES_PER_QUEUE = 32
    const val MAX_FILE_BYTES = 256L * 1024 * 1024
    const val MIN_FREE_SPACE_MARGIN = 16L * 1024 * 1024
    const val RESUME_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    const val ROLE_DIALER = "dialer"
    const val ROLE_RESPONDER = "responder"
}
