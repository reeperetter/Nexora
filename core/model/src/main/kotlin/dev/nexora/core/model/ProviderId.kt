package dev.nexora.core.model

/**
 * Стабільний ідентифікатор провайдера сховища, наприклад `local`, `saf`, `smb-nas`.
 *
 * Не може містити `:` або `/`, щоб рядкове подання [StoragePath] розбиралося однозначно.
 */
@JvmInline
value class ProviderId(val value: String) {
    init {
        require(value.isNotBlank()) { "ProviderId must not be blank" }
        require(value.none { it == ':' || it == '/' }) {
            "ProviderId must not contain ':' or '/': $value"
        }
    }

    override fun toString(): String = value
}
