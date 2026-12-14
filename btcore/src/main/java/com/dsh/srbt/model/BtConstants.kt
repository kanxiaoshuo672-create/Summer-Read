package com.dsh.srbt.model

import java.util.UUID

/**
 * Wire protocol and transfer limits shared by the watch app and the phone companion.
 * Changing [PROTOCOL_VERSION] or [SERVICE_UUID] breaks compatibility with older builds.
 */
object BtConstants {
    val SERVICE_UUID: UUID = UUID.fromString("8e6f2a4c-1b7d-4c9e-9a3f-5d2b8c7e1f60")

    /**
     * Second classic service record used for an unauthenticated RFCOMM channel. It is a
     * separate UUID because Android's SDP database keys a service record by UUID: two
     * listeners sharing [SERVICE_UUID] would overwrite each other.
     */
    val SERVICE_UUID_INSECURE: UUID = UUID.fromString("8e6f2a4c-1b7d-4c9e-9a3f-5d2b8c7e1f63")

    /** The well-known Serial Port Profile UUID, tried after the custom one. */
    val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

    /** GATT characteristic that carries phone -> watch bytes (write, write without response). */
    val GATT_RX_UUID: UUID = UUID.fromString("8e6f2a4c-1b7d-4c9e-9a3f-5d2b8c7e1f61")

    /** GATT characteristic that carries watch -> phone bytes (notify). */
    val GATT_TX_UUID: UUID = UUID.fromString("8e6f2a4c-1b7d-4c9e-9a3f-5d2b8c7e1f62")

    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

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

    /** Per-channel connect budgets. The ladder stops as soon as one channel answers. */
    const val CONNECT_TIMEOUT_MS = 10_000L
    const val L2CAP_TIMEOUT_MS = 4_500L
    const val GATT_TIMEOUT_MS = 9_000L
    const val RFCOMM_TIMEOUT_MS = 5_000L
    const val BLE_LOOKUP_TIMEOUT_MS = 6_000L

    const val HANDSHAKE_TIMEOUT_MS = 8_000L
    const val SETTLE_MS = 700L
    const val ACK_TIMEOUT_MS = 8_000L
    const val SEND_RETRIES = 4
    const val OFFER_TIMEOUT_MS = 60_000L
    const val VERIFY_TIMEOUT_MS = 90_000L
    const val RECONNECT_ATTEMPTS = 5
    const val RECONNECT_DELAY_MS = 5_000L

    /** GATT: ask for the largest common MTU, keep a small window of unacknowledged writes. */
    const val GATT_MTU_REQUEST = 517
    const val GATT_WRITE_WINDOW = 4

    const val MAX_FILES_PER_QUEUE = 32
    const val MAX_FILE_BYTES = 256L * 1024 * 1024
    /** 对端可同时保留的未完成接收任务上限，避免未知设备用 OFFER 灌满任务表。 */
    const val MAX_PENDING_RECEIVE_TASKS = 64
    const val MIN_FREE_SPACE_MARGIN = 16L * 1024 * 1024
    const val RESUME_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    const val ROLE_DIALER = "dialer"
    const val ROLE_RESPONDER = "responder"
}
