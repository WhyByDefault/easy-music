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
                    file.delete()
                    return null
                }
                val accessToken = (obj["accessToken"] as? String).orEmpty()
                val refreshToken = (obj["refreshToken"] as? String).orEmpty()
                val sessionId = (obj["sessionId"] as? String).orEmpty()
                if (accessToken.isBlank() || refreshToken.isBlank() || sessionId.isBlank()) {
                    file.delete()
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
                    event = "credentials.corrupted_cleared",
                    partitionTag = partition.shortTag,
                )
                file.delete()
                null
            } catch (_: IllegalArgumentException) {
                logger.warn(
                    event = "credentials.malformed_cleared",
                    partitionTag = partition.shortTag,
                )
                file.delete()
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

    fun clear(partition: PartitionKey) {
        synchronized(lock) {
            val file = credentialFile(partition)
            if (file.exists()) {
                file.delete()
            }
            logger.info(event = "credentials.cleared", partitionTag = partition.shortTag)
        }
    }

    /**
     * 清除单个服务器实例下所有历史账号的加密凭据文件，严格校验规范路径边界。
     */
    fun clearServer(instanceId: String) {
        if (instanceId.isBlank()) return
        val instanceHash = PartitionKey.sha256Hex(instanceId)
        synchronized(lock) {
            val credsRoot = File(rootDir, "credentials")
            val target = File(credsRoot, instanceHash)
            if (target.exists()) {
                try {
                    val canonicalBase = credsRoot.canonicalFile
                    val canonicalTarget = target.canonicalFile
                    val basePath = canonicalBase.path.trimEnd(File.separatorChar) + File.separatorChar
                    if (canonicalTarget.path.startsWith(basePath)) {
                        canonicalTarget.deleteRecursively()
                    }
                } catch (_: Exception) {
                    // 删除失败时保留安全状态
                }
            }
            logger.info(event = "credentials.server_cleared", partitionTag = instanceHash.take(8))
        }
    }

    fun credentialFile(partition: PartitionKey): File =
        File(File(File(rootDir, "credentials"), partition.instanceHash), "${partition.userHash}.enc")
}
