package com.dsh.watchreader.imports

import org.junit.Assert.assertEquals
import org.junit.Test

class TransferRouterTest {
    @Test
    fun mapsSupportedRoutesWithoutOpeningASocket() {
        assertEquals(TransferRouter.Route.PAGE, TransferRouter.resolve("GET", "/"))
        assertEquals(TransferRouter.Route.PAGE, TransferRouter.resolve("GET", ""))
        assertEquals(TransferRouter.Route.FAVICON, TransferRouter.resolve("GET", "/favicon.ico"))
        assertEquals(TransferRouter.Route.STATUS, TransferRouter.resolve("GET", "/status"))
        assertEquals(TransferRouter.Route.BOOKS, TransferRouter.resolve("GET", "/api/books"))
        assertEquals(TransferRouter.Route.DELETE, TransferRouter.resolve("POST", "/api/books/delete"))
        assertEquals(TransferRouter.Route.DELETE, TransferRouter.resolve("DELETE", "/api/books/delete"))
        assertEquals(TransferRouter.Route.DOWNLOAD, TransferRouter.resolve("GET", "/api/download"))
        assertEquals(TransferRouter.Route.DOWNLOAD, TransferRouter.resolve("GET", "/download"))
        assertEquals(TransferRouter.Route.STATS_EXPORT, TransferRouter.resolve("GET", "/api/stats/export"))
        assertEquals(TransferRouter.Route.STATS_IMPORT, TransferRouter.resolve("POST", "/api/stats/import"))
        assertEquals(TransferRouter.Route.UPLOAD_CHECK, TransferRouter.resolve("GET", "/api/upload-check"))
        assertEquals(TransferRouter.Route.UPLOAD, TransferRouter.resolve("POST", "/upload"))
    }

    @Test
    fun rejectsWrongMethodsAndUnknownPaths() {
        assertEquals(TransferRouter.Route.NOT_FOUND, TransferRouter.resolve("POST", "/"))
        assertEquals(TransferRouter.Route.NOT_FOUND, TransferRouter.resolve("GET", "/api/books/delete"))
        assertEquals(TransferRouter.Route.NOT_FOUND, TransferRouter.resolve("DELETE", "/upload"))
        assertEquals(TransferRouter.Route.NOT_FOUND, TransferRouter.resolve("GET", "/api/stats/import"))
        assertEquals(TransferRouter.Route.NOT_FOUND, TransferRouter.resolve("GET", "/unknown"))
        assertEquals(TransferRouter.Route.NOT_FOUND, TransferRouter.resolve(null, "/"))
        assertEquals(TransferRouter.Route.NOT_FOUND, TransferRouter.resolve("GET", null))
    }
}
