package dev.vfyjxf.cirrus.production.belief;

/**
 * Physical origin of a raw scanned observation before player confirmation.
 */
public enum ScanSourceKind {
    /** Player's main inventory and offhand. */
    playerInventory,
    /** Connected storage network or accessible storage container (e.g. AE2, RS, nearby chests). */
    storageNetwork,
    /** Placed blocks / tile entities scanned in the world around the player. */
    nearbyBlocks
}
