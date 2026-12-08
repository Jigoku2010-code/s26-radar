package dev.a52s.perflab.diag

/**
 * Known Galaxy A52-family variants. The model string is the authoritative identifier; the
 * device is never assumed — if the model is not in this table the app says so.
 * Sources: Samsung press material and GSMArena spec sheets (see docs/RESEARCH.md).
 */
data class VariantInfo(
    val marketingName: String,
    val soc: String,
    val cpuLayout: String,
    val gpu: String,
    val designCapacityMah: Int,
    val storageType: String,
    val maxRefreshHz: Int,
    val launchAndroid: Int,
    val lastMajorAndroid: Int,
    val expectedMaxFreqKhz: List<Long>,
)

object DeviceCatalog {
    private val A52S_5G = VariantInfo(
        marketingName = "Galaxy A52s 5G",
        soc = "Qualcomm Snapdragon 778G 5G (SM7325, 6 nm)",
        cpuLayout = "1× Kryo 670 Prime (Cortex-A78) 2.4 GHz + 3× Kryo 670 Gold (A78) 2.2 GHz + 4× Kryo 670 Silver (A55) 1.9 GHz",
        gpu = "Adreno 642L",
        designCapacityMah = 4500,
        storageType = "UFS 2.2 (128/256 GB)",
        maxRefreshHz = 120,
        launchAndroid = 11,
        lastMajorAndroid = 14,
        expectedMaxFreqKhz = listOf(2_400_000, 2_208_000, 1_900_000),
    )
    private val A52_5G = VariantInfo(
        "Galaxy A52 5G", "Qualcomm Snapdragon 750G (SM7225, 8 nm)",
        "2× Kryo 570 Gold (A77) 2.2 GHz + 6× Kryo 570 Silver (A55) 1.8 GHz", "Adreno 619",
        4500, "UFS 2.1", 120, 11, 14, listOf(2_208_000, 1_804_800),
    )
    private val A52_4G = VariantInfo(
        "Galaxy A52 (4G)", "Qualcomm Snapdragon 720G (SM7125, 8 nm)",
        "2× Kryo 465 Gold (A76) 2.3 GHz + 6× Kryo 465 Silver (A55) 1.8 GHz", "Adreno 618",
        4500, "UFS 2.1", 90, 11, 14, listOf(2_304_000, 1_804_800),
    )

    fun identify(model: String): VariantInfo? {
        val m = model.uppercase()
        return when {
            m.startsWith("SM-A528") -> A52S_5G
            m.startsWith("SM-A526") -> A52_5G
            m.startsWith("SM-A525") -> A52_4G
            else -> null
        }
    }

    /** Marketed RAM tier from the kernel-visible total (the kernel reserves some memory). */
    fun ramTierGb(totalBytes: Long): Int {
        val gb = totalBytes / (1024.0 * 1024 * 1024)
        return listOf(2, 3, 4, 6, 8, 12, 16).firstOrNull { gb <= it * 0.98 + 0.01 } ?: gb.toInt()
    }
}
