package chunkgroups.core;

/**
 * Result of one complete {@link GroupStore} write attempt.
 *
 * <p>{@link #OK} means the store was written and replaced successfully. It does not claim that the
 * replacement used an atomic move; {@link #DISABLED} means writes are currently unavailable and no
 * disk write was attempted.
 */
public enum SaveResult {
    OK,
    DISABLED,
    IO_ERROR,
    RUNTIME_ERROR
}
