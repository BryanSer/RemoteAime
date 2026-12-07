package com.remoteaime.client

import com.remoteaime.protocol.AgentEvent
import com.remoteaime.protocol.FileSnapshot
import com.remoteaime.protocol.FileStatus
import com.remoteaime.protocol.MISSING_FILE_VERSION
import com.remoteaime.protocol.WriteCommand
import com.remoteaime.protocol.WriteStatus
import com.remoteaime.protocol.isValidCard
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

class CardFileStore(directory: Path) {
    val path: Path = directory.resolve("aime.txt")

    fun read(): FileSnapshot = readFile().snapshot

    private fun readFile(): ReadResult = try {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!attributes.isRegularFile || attributes.isSymbolicLink) {
            ReadResult(FileSnapshot(FileStatus.UNREADABLE))
        } else {
            // Bound reads so an accidentally replaced large file cannot exhaust memory.
            val bytes = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
                .use { it.readNBytes(257) }
            if (bytes.size > 256) {
                ReadResult(FileSnapshot(FileStatus.INVALID))
            } else {
                val raw = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
                val content = raw
                    .removePrefix("\uFEFF")
                    .trimEnd('\r', '\n')
                if (isValidCard(content)) {
                    ReadResult(FileSnapshot(FileStatus.READY, content, sha256(bytes)), raw)
                } else {
                    ReadResult(FileSnapshot(FileStatus.INVALID))
                }
            }
        }
    } catch (_: NoSuchFileException) {
        ReadResult(FileSnapshot(FileStatus.MISSING, version = MISSING_FILE_VERSION))
    } catch (_: java.nio.charset.CharacterCodingException) {
        ReadResult(FileSnapshot(FileStatus.INVALID))
    } catch (_: Exception) {
        ReadResult(FileSnapshot(FileStatus.UNREADABLE))
    }

    fun write(command: WriteCommand): AgentEvent.Result {
        val original = readFile()
        val before = original.snapshot
        if (!isValidCard(command.card)) {
            return result(command, WriteStatus.FILE_ERROR, before, "卡号必须恰好包含 20 位数字。")
        }
        if (before.status != FileStatus.READY && before.status != FileStatus.MISSING) {
            return result(command, WriteStatus.FILE_ERROR, before, "aime.txt 内容无效或无法读取，请先检查该文件。")
        }
        if (before.version != command.expectedVersion) {
            return result(command, WriteStatus.CONFLICT, before, "文件已被修改，请刷新当前卡号后重试。")
        }
        if (before.card == command.card) {
            val after = read()
            return if (after == before) {
                result(command, WriteStatus.SUCCESS, after)
            } else {
                result(command, WriteStatus.CONFLICT, after, "文件已被修改，请刷新当前卡号后重试。")
            }
        }

        var temporaryFile: Path? = null
        return try {
            temporaryFile = Files.createTempFile(path.parent, ".remote-aime-", ".tmp")
            val raw = original.raw.orEmpty()
            val prefix = if (raw.startsWith("\uFEFF")) "\uFEFF" else ""
            val lineEnding = raw.removePrefix("\uFEFF").drop(20)
            val replacement = "$prefix${command.card}$lineEnding".toByteArray(StandardCharsets.UTF_8)
            FileChannel.open(temporaryFile, StandardOpenOption.WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(replacement)
                while (buffer.hasRemaining()) {
                    channel.write(buffer)
                }
                channel.force(true)
            }
            preservePermissions(temporaryFile, before)

            // Check again after preparing the replacement to catch external edits.
            val latest = read()
            if (latest.version != command.expectedVersion) {
                result(command, WriteStatus.CONFLICT, latest, "文件已被修改，请刷新当前卡号后重试。")
            } else {
                replaceFile(temporaryFile)
                val after = read()
                if (after.status == FileStatus.READY && after.card == command.card) {
                    result(command, WriteStatus.SUCCESS, after)
                } else {
                    result(command, WriteStatus.FILE_ERROR, after, "写入后读取的卡号不一致，请检查文件是否被其他程序修改。")
                }
            }
        } catch (_: Exception) {
            result(command, WriteStatus.FILE_ERROR, read(), "无法写入 aime.txt，请检查文件权限、磁盘空间及文件是否被其他程序占用。")
        } finally {
            temporaryFile?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun preservePermissions(temporaryFile: Path, before: FileSnapshot) {
        if (before.status == FileStatus.READY && Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(temporaryFile, Files.getPosixFilePermissions(path))
        }
    }

    private fun replaceFile(temporaryFile: Path) {
        try {
            Files.move(temporaryFile, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporaryFile, path, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun result(
        command: WriteCommand,
        status: WriteStatus,
        snapshot: FileSnapshot,
        message: String? = null,
    ) = AgentEvent.Result(command.requestId, status, snapshot, message)

    private data class ReadResult(val snapshot: FileSnapshot, val raw: String? = null)
}

internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
