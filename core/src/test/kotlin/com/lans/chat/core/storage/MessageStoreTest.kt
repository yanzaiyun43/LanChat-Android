package com.lans.chat.core.storage

import com.lans.chat.core.domain.MessageId
import com.lans.chat.core.transport.ChatMessage
import com.lans.chat.core.transport.FileRef
import com.lans.chat.core.transport.MessageKind
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 聊天记录落盘：存得下、读得回、坏行不拖垮整份记录。 */
class MessageStoreTest {

    private lateinit var dir: File

    @BeforeEach
    fun setUp() {
        dir = Files.createTempDirectory("lanchat-store").toFile()
    }

    @AfterEach
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun message(
        text: String,
        mine: Boolean = false,
        kind: MessageKind = MessageKind.TEXT,
        file: FileRef? = null,
        wallAt: Long = 1_700_000_000_000L,
    ) = ChatMessage(
        id = MessageId("m-${text.hashCode()}"),
        sender = if (mine) "我" else "小红",
        text = text,
        at = 0L,
        mine = mine,
        kind = kind,
        file = file,
        wallAt = wallAt,
    )

    @Test
    fun `文本往返保留全部字段`() {
        val store = MessageStore(dir)
        store.append("room-1", listOf(message("你好", mine = false)))

        val loaded = store.load("room-1")
        assertEquals(1, loaded.size)
        val item = loaded.single()
        assertEquals("你好", item.text)
        assertEquals("小红", item.sender)
        assertEquals(false, item.mine)
        assertEquals(MessageKind.TEXT, item.kind)
        assertEquals(1_700_000_000_000L, item.wallAt)
    }

    @Test
    fun `消息里带换行与管道符不会拆坏行`() {
        val store = MessageStore(dir)
        val tricky = "第一行\n第二行 | 带管道符 \\ 带反斜杠"
        store.append("room-1", listOf(message(tricky)))

        val file = store.fileFor("room-1")
        assertEquals(1, file.readLines().size, "一条消息必须只占一行")

        val loaded = store.load("room-1")
        assertEquals(tricky, loaded.single().text)
    }

    @Test
    fun `文件消息往返保留引用与路径`() {
        val store = MessageStore(dir)
        val ref = FileRef("t-1", "周报.pdf", 1_234L, "/data/received/周报.pdf")
        store.append("room-1", listOf(message("", kind = MessageKind.FILE, file = ref)))

        val loaded = store.load("room-1").single()
        assertEquals(MessageKind.FILE, loaded.kind)
        val file = assertNotNull(loaded.file)
        assertEquals("t-1", file.id)
        assertEquals("周报.pdf", file.name)
        assertEquals(1_234L, file.sizeBytes)
        assertEquals("/data/received/周报.pdf", file.path)
    }

    @Test
    fun `发出去的文件没有本地路径也能存`() {
        val store = MessageStore(dir)
        val ref = FileRef("t-2", "照片.jpg", 88L, path = null)
        store.append("room-1", listOf(message("", mine = true, kind = MessageKind.FILE, file = ref)))

        val file = assertNotNull(store.load("room-1").single().file)
        assertNull(file.path)
        assertEquals(88L, file.sizeBytes)
    }

    @Test
    fun `坏行被跳过其余照常读取`() {
        val store = MessageStore(dir)
        store.append("room-1", listOf(message("好行")))
        store.fileFor("room-1").appendText("这不是一条合法记录\n")
        store.fileFor("room-1").appendText("9|只有|五个|字段\n")

        val loaded = store.load("room-1")
        assertEquals(1, loaded.size, "应当只读出那一条好行：$loaded")
        assertEquals("好行", loaded.single().text)
    }

    @Test
    fun `不同房间互不串记录`() {
        val store = MessageStore(dir)
        store.append("room-a", listOf(message("A 房间")))
        store.append("room-b", listOf(message("B 房间")))

        assertEquals("A 房间", store.load("room-a").single().text)
        assertEquals("B 房间", store.load("room-b").single().text)
        assertTrue(store.load("room-c").isEmpty())
    }

    @Test
    fun `超过上限时只保留最近的若干条`() {
        val store = MessageStore(dir, maxLines = 12, keepLines = 5)
        val messages = (1..12).map { message("第 $it 条") }
        store.append("room-1", messages)
        // 再写一条触发裁剪
        store.append("room-1", listOf(message("第 13 条")))

        val loaded = store.load("room-1")
        assertEquals(5, loaded.size, "裁剪后应只剩最近 5 条")
        assertEquals("第 13 条", loaded.last().text)
    }

    @Test
    fun `二进制般的表情符号也能往返`() {
        val store = MessageStore(dir)
        val text = "表情 😀🎉 和中文"
        store.append("room-1", listOf(message(text)))
        assertEquals(text, store.load("room-1").single().text)
    }
}
