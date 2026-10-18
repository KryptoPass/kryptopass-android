package org.kryptopass.core.protocol

import java.util.Collections

/** One entry in the display-only Matrix v1.16 SAS emoji catalog. */
data class SasEmoji(val index: Int, val emoji: String, val name: String)

/**
 * The exact 64-entry Matrix v1.16 SAS emoji display catalog. KryptoPass
 * reuses the visual mapping only; its pairing and SAS derivation are independent.
 */
object MatrixSasCatalog {
    val entries: List<SasEmoji> = Collections.unmodifiableList(
        listOf(
            SasEmoji(0, "🐶", "Dog"),
            SasEmoji(1, "🐱", "Cat"),
            SasEmoji(2, "🦁", "Lion"),
            SasEmoji(3, "🐎", "Horse"),
            SasEmoji(4, "🦄", "Unicorn"),
            SasEmoji(5, "🐷", "Pig"),
            SasEmoji(6, "🐘", "Elephant"),
            SasEmoji(7, "🐰", "Rabbit"),
            SasEmoji(8, "🐼", "Panda"),
            SasEmoji(9, "🐓", "Rooster"),
            SasEmoji(10, "🐧", "Penguin"),
            SasEmoji(11, "🐢", "Turtle"),
            SasEmoji(12, "🐟", "Fish"),
            SasEmoji(13, "🐙", "Octopus"),
            SasEmoji(14, "🦋", "Butterfly"),
            SasEmoji(15, "🌷", "Flower"),
            SasEmoji(16, "🌳", "Tree"),
            SasEmoji(17, "🌵", "Cactus"),
            SasEmoji(18, "🍄", "Mushroom"),
            SasEmoji(19, "🌏", "Globe"),
            SasEmoji(20, "🌙", "Moon"),
            SasEmoji(21, "☁️", "Cloud"),
            SasEmoji(22, "🔥", "Fire"),
            SasEmoji(23, "🍌", "Banana"),
            SasEmoji(24, "🍎", "Apple"),
            SasEmoji(25, "🍓", "Strawberry"),
            SasEmoji(26, "🌽", "Corn"),
            SasEmoji(27, "🍕", "Pizza"),
            SasEmoji(28, "🎂", "Cake"),
            SasEmoji(29, "❤️", "Heart"),
            SasEmoji(30, "😀", "Smiley"),
            SasEmoji(31, "🤖", "Robot"),
            SasEmoji(32, "🎩", "Hat"),
            SasEmoji(33, "👓", "Glasses"),
            SasEmoji(34, "🔧", "Spanner"),
            SasEmoji(35, "🎅", "Santa"),
            SasEmoji(36, "👍", "Thumbs Up"),
            SasEmoji(37, "☂️", "Umbrella"),
            SasEmoji(38, "⌛", "Hourglass"),
            SasEmoji(39, "⏰", "Clock"),
            SasEmoji(40, "🎁", "Gift"),
            SasEmoji(41, "💡", "Light Bulb"),
            SasEmoji(42, "📕", "Book"),
            SasEmoji(43, "✏️", "Pencil"),
            SasEmoji(44, "📎", "Paperclip"),
            SasEmoji(45, "✂️", "Scissors"),
            SasEmoji(46, "🔒", "Lock"),
            SasEmoji(47, "🔑", "Key"),
            SasEmoji(48, "🔨", "Hammer"),
            SasEmoji(49, "☎️", "Telephone"),
            SasEmoji(50, "🏁", "Flag"),
            SasEmoji(51, "🚂", "Train"),
            SasEmoji(52, "🚲", "Bicycle"),
            SasEmoji(53, "✈️", "Aeroplane"),
            SasEmoji(54, "🚀", "Rocket"),
            SasEmoji(55, "🏆", "Trophy"),
            SasEmoji(56, "⚽", "Ball"),
            SasEmoji(57, "🎸", "Guitar"),
            SasEmoji(58, "🎺", "Trumpet"),
            SasEmoji(59, "🔔", "Bell"),
            SasEmoji(60, "⚓", "Anchor"),
            SasEmoji(61, "🎧", "Headphones"),
            SasEmoji(62, "📁", "Folder"),
            SasEmoji(63, "📌", "Pin"),
        ),
    )

    /** Returns the catalog item at an unsigned six-bit index. */
    @JvmStatic
    fun at(index: Int): SasEmoji {
        require(index in 0 until entries.size) { "SAS index must be in 0..63" }
        return entries[index]
    }
}
