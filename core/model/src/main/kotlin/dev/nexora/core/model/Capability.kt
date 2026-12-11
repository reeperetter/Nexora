package dev.nexora.core.model

/**
 * Можливості, про які провайдер повідомляє окремо. Інтерфейс приховує або блокує
 * дії, яких провайдер не підтримує (розділ 3.2 ТЗ).
 */
enum class Capability {
    Write,
    Rename,
    ServerSideMove,
    ServerSideCopy,
    Trash,
    RandomAccessRead,
    ResumableTransfer,
    Permissions,
    Symlinks,
    FreeSpaceQuery,
    ChangeNotifications,
}
