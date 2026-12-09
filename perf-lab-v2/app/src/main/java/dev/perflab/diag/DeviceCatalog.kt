package dev.perflab.diag

/**
 * Known Galaxy A23-family variants. The model string is the authoritative identifier; the
 * device is never assumed — if the model is not in this table the app says so.
 * Sources: GSMArena spec sheet, Samsung US spec sheet (see docs/RESEARCH.md).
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
    private val A23_5G = VariantInfo(
        marketingName = "Galaxy A23 5G",
        soc = "Qualcomm Snapdragon 695 5G (SM6375, 6 nm)",
        cpuLayout = "2× Kryo 660 Gold (Cortex-A78) 2.2 GHz + 6× Kryo 660 Silver (Cortex-A55) 1.7 GHz",
        gpu = "Adreno 619",
        designCapacityMah = 5000,
        storageType = "64/128 GB internal + microSD (storage type not confirmed by Samsung)",
        maxRefreshHz = 120,
        launchAndroid = 12,
        lastMajorAndroid = 15, // One UI 7 (Samsung One UI 7 eligibility list; rollout varied by region/carrier)
        expectedMaxFreqKhz = listOf(2_208_000, 1_708_800),
    )
    private val A23_5G_JP = VariantInfo(
        "Galaxy A23 5G (Japan)", "MediaTek Dimensity 700 (MT6833, 7 nm)",
        "2× Cortex-A76 2.2 GHz + 6× Cortex-A55 2.0 GHz", "Mali-G57 MC2",
        4000, "64 GB + microSD", 60, 12, 14, listOf(2_200_000, 2_000_000),
    )
    private val A23_4G = VariantInfo(
        "Galaxy A23 (4G)", "Qualcomm Snapdragon 680 4G (SM6225, 6 nm)",
        "4× Kryo 265 Gold (A73) 2.4 GHz + 4× Kryo 265 Silver (A53) 1.9 GHz", "Adreno 610",
        5000, "64/128 GB + microSD", 90, 12, 14, listOf(2_400_000, 1_900_800),
    )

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
            m.startsWith("SM-A236") || m.startsWith("SM-A2360") -> A23_5G
            m.startsWith("SM-A233") || m.startsWith("SC-56C") || m.startsWith("SCG18") -> A23_5G_JP
            m.startsWith("SM-A235") -> A23_4G
            else -> null
        }
    }

    /** Marketed RAM tier from the kernel-visible total (the kernel reserves some memory). */
    fun ramTierGb(totalBytes: Long): Int {
        val gb = totalBytes / (1024.0 * 1024 * 1024)
        return listOf(2, 3, 4, 6, 8, 12, 16).firstOrNull { gb <= it * 0.98 + 0.01 } ?: gb.toInt()
    }
}
