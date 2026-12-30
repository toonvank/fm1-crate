package crate

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import org.jetbrains.compose.web.dom.Span

/** Line icons on a 24-pixel grid, drawn for Crate. "!" fills the shape. */
private val PATHS = mapOf(
    "discover" to "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM15.5 8.5l-2 5-5 2 2-5z",
    "queue" to "M4 6h16M4 12h9M4 18h9M16 11.5v7l5-3.5z",
    "collection" to "M4 20V6M8 20V6M12 20V6M15.5 6.8l4.6 12.6",
    "unit" to "M4 5h16a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1zM8 12v7M12 12v7M16 12v7M3 12h18M7 8.5h5",
    "settings" to "M4 7h9M17 7h3M4 17h3M11 17h9M15 4.8a2.2 2.2 0 1 0 0 4.4 2.2 2.2 0 0 0 0-4.4zM9 14.8a2.2 2.2 0 1 0 0 4.4 2.2 2.2 0 0 0 0-4.4z",
    "dig" to "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM8 8h.01M16 8h.01M12 12h.01M8 16h.01M16 16h.01",
    "search" to "M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14zM20 20l-4-4", "close" to "M6 6l12 12M18 6L6 18", "back" to "M19 12H5M11 6l-6 6 6 6",
    "heart" to "M12 20s-8-4.7-8-10.6A4.4 4.4 0 0 1 12 7a4.4 4.4 0 0 1 8 2.4C20 15.300 12 20 12 20z", "mark" to "M6 4h12v16l-6-4.500L6 20z",
    "star" to "M12 3.500l2.600 5.400 5.900.8-4.300 4.100 1 5.900-5.200-2.900-5.200 2.900 1-5.900L3.500 9.700l5.900-.8z", "check" to "M5 12.500l4.500 4.500L19 7.500",
    "play" to "M8 5v14l11-7z", "tv" to "M3 5h18v12H3zM8 21h8M12 17v4", "usb" to "M12 3v14M12 3l-2.500 3M12 3l2.500 3M12 13l-5-2.500V8M12 15l5-2.500V10M12 21a2 2 0 1 0 0-4 2 2 0 0 0 0 4z",
    "add" to "M12 5v14M5 12h14", "up" to "M12 19V5M6 11l6-6 6 6", "down" to "M12 5v14M6 13l6 6 6-6", "tune" to "M4 6h16M7 12h10M10 18h4",
    "link" to "M10 14L20 4M14 4h6v6M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5", "share" to "M12 15V4M8 7.500L12 3.500l4 4M5 12v7a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-7",
    "restart" to "M4 12a8 8 0 1 0 2.500-5.800M4 4v4.500h4.500", "file" to "M7 3h7l5 5v12a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM14 3v5h5M12 18v-6M9.500 14.500L12 12l2.500 2.500",
    "warn" to "M12 4l9 16H3zM12 10v4.500M12 17.300v.01", "info" to "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 11v5.500M12 7.700v.01", "block" to "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM6 6l12 12",
    "sound" to "M4 9.500v5h3.500L12 19V5L7.500 9.500zM15.500 9a4 4 0 0 1 0 6M18 6.500a8 8 0 0 1 0 11", "stop" to "M7 7h10v10H7z", "rec" to "M12 18a6 6 0 1 0 0-12 6 6 0 0 0 0 12z",
    "save" to "M12 4v11M7.500 10.500L12 15l4.500-4.500M5 20h14",
)

@Composable
fun Icon(name: String, fill: Boolean = false) = key(name, fill) {
    Span({
        classes("icon"); attr("aria-hidden", "true")
        ref { it.innerHTML = "<svg viewBox='0 0 24 24' fill='${if (fill) "currentColor" else "none"}' stroke='currentColor' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'><path d='${PATHS[name]}'/></svg>"; onDispose {} }
    })
}
