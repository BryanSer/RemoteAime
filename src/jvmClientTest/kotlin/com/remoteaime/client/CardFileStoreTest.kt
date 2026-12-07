package com.remoteaime.client

import com.remoteaime.protocol.FileStatus
import com.remoteaime.protocol.MISSING_FILE_VERSION
import com.remoteaime.protocol.WriteCommand
import com.remoteaime.protocol.WriteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CardFileStoreTest {
    private lateinit var directory: Path
    private lateinit var store: CardFileStore

    @BeforeTest
    fun prepareDirectory() {
        directory = Files.createTempDirectory("remoteaime-client-test-")
        store = CardFileStore(directory)
    }

    @AfterTest
    fun removeDirectory() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun readsLeadingZerosWithBomAndWindowsLineEnding() {
        Files.writeString(store.path, "\uFEFF00001234567890123456\r\n")

        val snapshot = store.read()

        assertEquals(FileStatus.READY, snapshot.status)
        assertEquals("00001234567890123456", snapshot.card)
        assertEquals(sha256(Files.readAllBytes(store.path)), snapshot.version)
    }

    @Test
    fun createsMissingFileAndReturnsVerifiedSnapshot() {
        val before = store.read()
        assertEquals(FileStatus.MISSING, before.status)
        assertEquals(MISSING_FILE_VERSION, before.version)

        val result = store.write(WriteCommand("create", "00001234567890123456", before.version!!))

        assertEquals(WriteStatus.SUCCESS, result.status)
        assertEquals("00001234567890123456", Files.readString(store.path))
        assertEquals(store.read(), result.snapshot)
    }

    @Test
    fun replacementPreservesBomAndLineEndings() {
        for (prefix in listOf("", "\uFEFF")) {
            for (ending in listOf("", "\n", "\r\n")) {
                Files.writeString(store.path, "${prefix}00001234567890123456$ending")
                val before = store.read()

                val result = store.write(WriteCommand("format", "11112222333344445555", before.version!!))

                assertEquals(WriteStatus.SUCCESS, result.status)
                assertEquals("${prefix}11112222333344445555$ending", Files.readString(store.path))
                assertEquals(store.read(), result.snapshot)
            }
        }
    }

    @Test
    fun refusesDirectories() {
        Files.createDirectory(store.path)

        val snapshot = store.read()
        val result = store.write(WriteCommand("directory", "00001234567890123456", MISSING_FILE_VERSION))

        assertEquals(FileStatus.UNREADABLE, snapshot.status)
        assertEquals(WriteStatus.FILE_ERROR, result.status)
        assertTrue(Files.isDirectory(store.path))
    }

    @Test
    fun refusesDanglingSymbolicLinks() {
        org.junit.Assume.assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"))
        Files.createSymbolicLink(store.path, directory.resolve("missing.txt"))

        val snapshot = store.read()
        val result = store.write(WriteCommand("symlink", "00001234567890123456", MISSING_FILE_VERSION))

        assertEquals(FileStatus.UNREADABLE, snapshot.status)
        assertEquals(WriteStatus.FILE_ERROR, result.status)
        assertTrue(Files.isSymbolicLink(store.path))
    }

    @Test
    fun rejectsOutdatedVersionAfterExternalEdit() {
        Files.writeString(store.path, "00001234567890123456")
        val before = store.read()
        Files.writeString(store.path, "11112222333344445555")

        val result = store.write(WriteCommand("outdated", "99998888777766665555", before.version!!))

        assertEquals(WriteStatus.CONFLICT, result.status)
        assertEquals("11112222333344445555", Files.readString(store.path))
        assertNotEquals(before.version, result.snapshot.version)
    }

    @Test
    fun rejectsInvalidCardWithoutChangingFile() {
        Files.writeString(store.path, "00001234567890123456")
        val before = store.read()
        val invalidCards = listOf("1234", "1234567890123456789x", "１２３４５６７８９０１２３４５６７８９０")

        for (card in invalidCards) {
            val result = store.write(WriteCommand("invalid-$card", card, before.version!!))
            assertEquals(WriteStatus.FILE_ERROR, result.status)
            assertEquals(before, store.read())
        }
    }
}
