// ПОДМЕНА: Android Keystore нужен только классу KeystoreSecretBox, который на desktop не используется (вместо него — SecretBox на DPAPI).
package android.security.keystore

object KeyProperties {
    const val PURPOSE_ENCRYPT = 1
    const val PURPOSE_DECRYPT = 2
    const val BLOCK_MODE_GCM = "GCM"
    const val ENCRYPTION_PADDING_NONE = "NoPadding"
    const val KEY_ALGORITHM_AES = "AES"
}

class KeyGenParameterSpec private constructor() : java.security.spec.AlgorithmParameterSpec {
    class Builder(alias: String, purposes: Int) {
        fun setBlockModes(vararg modes: String) = this
        fun setEncryptionPaddings(vararg paddings: String) = this
        fun setKeySize(size: Int) = this
        fun build(): KeyGenParameterSpec = KeyGenParameterSpec()
    }
}
