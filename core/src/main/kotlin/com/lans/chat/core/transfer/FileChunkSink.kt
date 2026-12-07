package com.lans.chat.core.transfer

import com.lans.chat.core.application.ChunkSink
import com.lans.chat.core.application.CheckpointStore
import com.lans.chat.core.domain.TransferId
import com.lans.chat.core.domain.VerifiedPrefix
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * 按分片序号定位写入的落盘实现。
 *
 * `write` 必须把数据真正刷到存储再返回 true：断点是在它返回之后才记录的，
 * 否则断电后会得到一个「断点超前于数据」的坏文件（I9）。
 */
class FileChunkSink(
    val file: File,
    private val chunkSize: Int,
    startChunk: Int,
    private val syncOnWrite: Boolean = true,
) : ChunkSink, AutoCloseable {

    private val randomAccess: RandomAccessFile = RandomAccessFile(file, "rw")

    init {
        // 丢弃未校验的尾部：断点之后的数据一律不认
        val keep = startChunk.toLong() * chunkSize
        if (randomAccess.length() > keep) {
            randomAccess.setLength(keep)
        }
    }

    override fun write(index: Int, data: ByteArray): Boolean = try {
        randomAccess.seek(index.toLong() * chunkSize)
        randomAccess.write(data)
        if (syncOnWrite) randomAccess.fd.sync()
        true
    } catch (e: IOException) {
        false
    }

    fun length(): Long = randomAccess.length()

    override fun close() {
        try {
            randomAccess.close()
        } catch (_: IOException) {
        }
    }
}

/**
 * 断点文件：只存一个整数（连续已校验前缀，单位是分片）。
 *
 * 写入用「临时文件 + 改名」，避免出现写了一半的断点。
 */
class FsCheckpointStore(private val dir: File) : CheckpointStore {

    init {
        if (!dir.exists()) dir.mkdirs()
    }

    override fun save(transferId: TransferId, prefix: VerifiedPrefix): Boolean = try {
        val target = checkpointFile(transferId)
        val temp = File(dir, "${target.name}.tmp")
        temp.writeText(prefix.value.toString())
        if (target.exists() && !target.delete()) {
            temp.delete()
            false
        } else {
            val renamed = temp.renameTo(target)
            if (!renamed) temp.delete()
            renamed
        }
    } catch (e: IOException) {
        false
    }

    fun load(transferId: TransferId): Int? = try {
        val file = checkpointFile(transferId)
        if (!file.exists()) null else file.readText().trim().toIntOrNull()
    } catch (e: IOException) {
        null
    }

    fun clear(transferId: TransferId) {
        checkpointFile(transferId).delete()
    }

    private fun checkpointFile(transferId: TransferId) = File(dir, "${transferId.value}.ckpt")
}
