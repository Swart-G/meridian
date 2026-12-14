package dev.rodip.meridian

enum class Health { UP, WARN, DOWN, UNKNOWN }
data class MapNode(val id: String, val title: String, val subtitle: String, val health: Health)
