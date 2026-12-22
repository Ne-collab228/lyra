package com.volna.music.desktop.platform

import com.sun.jna.platform.win32.Crypt32Util
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

private val NAME_RE = Regex("[A-Za-z0-9._-]{1,64}")
private val ENTROPY = "Lyra.SecretStore.v1".toByteArray(Charsets.UTF_8)

internal fun createSecretStoreImpl(dataDir: Path, log: (String) -> Unit): SecretStore {
    val dir = dataDir.resolve("secrets")
    if (isWindows()) {
        runCatching { Crypt32Util.cryptProtectData(byteArrayOf(1), ENTROPY, 0, "Lyra", null) }
            .onFailure { log("DPAPI недоступен: ${it.javaClass.simpleName}") }
        return DpapiSecretStore(dir, log, DpapiCipher)
    }
    log("ВНИМАНИЕ: не Windows, секреты хранятся БЕЗ шифрования (только для тестов)")
    return DpapiSecretStore(dir, log, TestOnlyPlainCipher)
}

internal interface SecretCipher {
    val extension: String
    fun encrypt(data: ByteArray): ByteArray
    fun decrypt(data: ByteArray): ByteArray
}

/** DPAPI, область «текущий пользователь» (флаги 0, без CRYPTPROTECT_LOCAL_MACHINE), дополнительная энтропия — метка приложения. */
internal object DpapiCipher : SecretCipher {
    override val extension = "dpapi"
    override fun encrypt(data: ByteArray): ByteArray = Crypt32Util.cryptProtectData(data, ENTROPY, 0, "Lyra", null)
    override fun decrypt(data: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(data, ENTROPY, 0, null)
}

/** Только для тестов на Linux: НЕ шифрует. Расширение файла говорит об этом прямо. */
internal object TestOnlyPlainCipher : SecretCipher {
    override val extension = "TESTONLY-NOT-ENCRYPTED"
    override fun encrypt(data: ByteArray): ByteArray = data
    override fun decrypt(data: ByteArray): ByteArray = data
}

internal class DpapiSecretStore(private val dir: Path, private val log: (String) -> Unit, private val cipher: SecretCipher) : SecretStore {
    private val lock = Any()

    private fun file(name: String): Path {
        require(NAME_RE.matches(name)) { "недопустимое имя секрета" }
        return dir.resolve("$name.${cipher.extension}")
    }

    override fun load(name: String): ByteArray? = synchronized(lock) {
        val f = file(name)
        val raw = try { Files.readAllBytes(f) } catch (_: java.nio.file.NoSuchFileException) { return null } catch (e: IOException) {
            log("секрет «$name»: чтение не удалось (${e.javaClass.simpleName})"); return null
        }
        // другой пользователь Windows, другой профиль или повреждённый файл: читать нечем, сессию придётся создать заново
        try { cipher.decrypt(raw) } catch (e: Exception) {
            log("секрет «$name»: расшифровать не удалось (${e.javaClass.simpleName})"); null
        }
    }

    override fun save(name: String, value: ByteArray) { synchronized(lock) {
        val target = file(name)
        // при сбое DPAPI исключение уходит вызывающему: в открытом виде на Windows ничего не пишем
        val encrypted = cipher.encrypt(value)
        Files.createDirectories(dir)
        val tmp = Files.createTempFile(dir, "$name.", ".tmp")
        try {
            runCatching { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")) }
            Files.write(tmp, encrypted)
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
    } }

    override fun delete(name: String) { synchronized(lock) { Files.deleteIfExists(file(name)) } }
}
