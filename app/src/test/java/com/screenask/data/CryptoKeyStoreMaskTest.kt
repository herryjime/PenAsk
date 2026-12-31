package com.screenask.data

import com.screenask.data.crypto.CryptoKeyStore
import org.junit.Assert.assertEquals
import org.junit.Test

class CryptoKeyStoreMaskTest {

    @Test
    fun maskKey_handlesEmptyShortAndLongApiKeys() {
        assertEquals("未填写（免 Key 或待配置）", CryptoKeyStore.maskKey(""))
        assertEquals("未填写（免 Key 或待配置）", CryptoKeyStore.maskKey("   "))
        assertEquals("••••••••", CryptoKeyStore.maskKey("12345678"))
        assertEquals("sk-a••••9f2z", CryptoKeyStore.maskKey("  sk-abcdefghijkl9f2z  "))
    }
}
