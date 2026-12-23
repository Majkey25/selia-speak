package cz.localvoice.app

/** Gives the memory of a closed native model back to Android. Without it a closed model still counts in this process. */
internal object NativeMemory {
    fun returnFreed() = try {
        System.loadLibrary("selia_vox_lid")
        purge()
    } catch (_: LinkageError) {
        // The model is already closed. Android reclaims its pages later.
    }

    private external fun purge()
}
