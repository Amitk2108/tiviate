package app.tiviate

/**
 * The app's name: TVphile in every build since 1.6.0 (it was Tiviate on GitHub; the Google Play build was TVphile already).
 * The texts say "Tiviate"; [branded] puts the name in, in every language. The packages keep their names.
 */
val APP_NAME: String = "TVphile"

/** Every name the app has had: a backup from any of them restores (Couchwave TV was the Play build's first name). */
val APP_NAMES = listOf("Tiviate", "TVphile", "Couchwave")

/** A text that names TVphile itself (the rename's own notes: "Tiviate is now TVphile") keeps the old name as written. */
fun branded(text: String): String = if (APP_NAME in text) text else text.replace("Tiviate", APP_NAME)
