package app.easymusic.android.security

import app.easymusic.android.partition.PartitionKey
import java.io.File
import java.io.IOException
import javax.crypto.AEADBadTagException

/**
 * 单个 (instanceId, userId) 分区的受保护会话凭据。
 * 禁止打印或拼接到任何日志、错误提示或未加密配置文件中。
 */
data class StoredCredentials(
    val accessToken: String,
    val refreshToken: String,
    val sessionId: String,
    val accessExpiresAt: String,
    val refreshExpiresAt: String,
    val absoluteExpiresAt: String,
) {
    override fun toString(): String =
        "StoredCredentials(sessionId=$sessionId, accessToken=[REDACTED], refreshToken=[REDACTED])"
}

/**
 * 加密凭据存储：按 (instanceId, userId) 隔离，经 ByteCipher（生产为 AndroidKeyStore AES-GCM）
 * 加密后原子落盘；解密失败或归属不匹配时安全清除损坏文件并返回 null。
 */
class CredentialStore(
    private val rootDir: File,
    private val cipher: ByteCipher,
    private val logger: SanitizedLogger = SanitizedLogger(),
    private val deleteCredentialFile: (File) -> Boolean = { it.delete() },
) {
    private val lock = Any()

    fun save(partition: PartitionKey, credentials: StoredCredentials) {
        synchronized(lock) {
            val payload = SimpleJson.encode(
                linkedMapOf(
                    "instanceId" to partition.instanceId,
                    "userId" to partition.userId,
                    "accessToken" to credentials.accessToken,
                    "refreshToken" to credentials.refreshToken,
                    "sessionId" to credentials.sessionId,
                    "accessExpiresAt" to credentials.accessExpiresAt,
                    "refreshExpiresAt" to credentials.refreshExpiresAt,
                    "absoluteExpiresAt" to credentials.absoluteExpiresAt,
                )
            ).toByteArray(Charsets.UTF_8)
            val encrypted = cipher.encrypt(payload)
            writeAtomicBytes(credentialFile(partition), encrypted)
            logger.info(event = "credentials.saved", partitionTag = partition.shortTag)
        }
    }

    fun load(partition: PartitionKey): StoredCredentials? {
        synchronized(lock) {
            val file = credentialFile(partition)
            if (!file.isFile) return null
            return try {
                val decrypted = cipher.decrypt(file.readBytes())
                val obj = SimpleJson.parseObject(String(decrypted, Charsets.UTF_8))
                if (obj["instanceId"] as? String != partition.instanceId ||
                    obj["userId"] as? String != partition.userId
                ) {
                    logger.warn(
                        event = "credentials.partition_mismatch",
                        partitionTag = partition.shortTag,
                    )
                    clear(partition)
                    return null
                }
                val accessToken = (obj["accessToken"] as? String).orEmpty()
                val refreshToken = (obj["refreshToken"] as? String).orEmpty()
                val sessionId = (obj["sessionId"] as? String).orEmpty()
                if (accessToken.isBlank() || refreshToken.isBlank() || sessionId.isBlank()) {
                    clear(partition)
                    return null
                }
                StoredCredentials(
                    accessToken = accessToken,
                    refreshToken = refreshToken,
                    sessionId = sessionId,
                    accessExpiresAt = (obj["accessExpiresAt"] as? String).orEmpty(),
                    refreshExpiresAt = (obj["refreshExpiresAt"] as? String).orEmpty(),
                    absoluteExpiresAt = (obj["absoluteExpiresAt"] as? String).orEmpty(),
                )
            } catch (_: AEADBadTagException) {
                logger.warn(
                    event = "credentials.corrupted",
                    partitionTag = partition.shortTag,
                )
                clear(partition)
                null
            } catch (_: IllegalArgumentException) {
                logger.warn(
                    event = "credentials.malformed",
                    partitionTag = partition.shortTag,
                )
                clear(partition)
                null
            } catch (_: IOException) {
                logger.warn(
                    event = "credentials.read_io_error",
                    partitionTag = partition.shortTag,
                )
                null
            } catch (_: Exception) {
                logger.warn(
                    event = "credentials.decrypt_unavailable",
                    partitionTag = partition.shortTag,
                )
                null
            }
        }
    }

    fun clear(partition: PartitionKey): Boolean = synchronized(lock) {
        val file = credentialFile(partition)
        val removed = try { !file.exists() || deleteCredentialFile(file) || !file.exists() } catch (_: Exception) { false }
        if (removed) logger.info(event = "credentials.cleared", partitionTag = partition.shortTag)
        else logger.warn(event = "credentials.clear_failed", partitionTag = partition.shortTag)
        removed
    }

    /** 清除单个实例的加密凭据，失败由会话协调器保留锁定状态并报告。 */
    fun clearServer(instanceId: String): Boolean {
        if (instanceId.isBlank()) return false
        val instanceHash = PartitionKey.sha256Hex(instanceId)
        return synchronized(lock) {
            val credsRoot = File(rootDir, "credentials")
            val target = File(credsRoot, instanceHash)
            val removed = deleteScopedDirectory(baseDir = credsRoot, target = target)
            if (removed) logger.info(event = "credentials.server_cleared", partitionTag = instanceHash.take(8))
            else logger.warn(event = "credentials.server_clear_failed", partitionTag = instanceHash.take(8))
            removed
        }
    }

    fun credentialFile(partition: PartitionKey): File =
        File(File(File(rootDir, "credentials"), partition.instanceHash), "${partition.userHash}.enc")
}
