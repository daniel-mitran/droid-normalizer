package it.mitran.droidnormalizer

object NativeEngine {
    const val OK = 0
    const val ON_TARGET = 1
    const val SILENT = 2
    const val E_OPEN = -1
    const val E_FORMAT = -2
    const val E_WRITE = -4
    const val E_VERIFY = -5
    const val E_CANCELLED = -6
    const val E_MEMORY = -7

    /** Return false to cancel. */
    interface Progress { fun onProgress(value: Float): Boolean }

    init { System.loadLibrary("droidnormalizer") }

    /** [result] gets: in LUFS, in peak, out LUFS, out peak, gain dB, limited (0/1). */
    external fun normalize(
        inPath: String, outPath: String, targetLufs: Double, bitrate: Int,
        result: DoubleArray, progress: Progress,
    ): Int
}
