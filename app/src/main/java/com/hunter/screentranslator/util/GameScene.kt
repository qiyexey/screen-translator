package com.hunter.screentranslator.util

/** Only fixed instructions are sent as system text. OCR input stays in the user message. */
internal enum class GameScene(val hint: String) {
    DIALOGUE("按角色对白翻译。保留角色标签、称呼、敬语和口头禅。参考同一说话人的用词，不套用其他人的语气，不猜测性别。"),
    CHOICES("按选项逐行翻译，简短清楚。保持行数、顺序、重复选项、按键与编号，不代替玩家选择。"),
    STATS("按游戏属性或道具说明翻译，保留数值、正负号、单位、占位符与换行，不计算或改写数值。"),
    STORY("按叙事段落翻译，结合跨行句意处理指代，保留叙事视角、时态和专名，不补写剧情。"),
    GENERAL("结合整段理解游戏文字，保留人名、数字和按键标记。菜单选项逐行翻译，不补写剧情。");

    val usesDialogue get() = this != CHOICES && this != STATS

    companion object {
        private val option = Regex("""^(?:[▶▷►➤◆●•※>]|[(（]?\d{1,2}[.、)）]|[\[【][ABXY\d][】\]])\s*.+""")
        private val stat = Regex("""(?i)(?:\b(?:hp|mp|exp|atk|def|lv|spd)\b|攻撃|防御|回復|伤害|攻击|体力)\s*[:：+×-]?\s*\d|[+-]\d+(?:[.]\d+)?[%％]""")
        private val menu = Regex("""(?i)^(?:yes|no|ok|cancel|confirm|save|load|exit|continue|new game|settings|back|quit|start|resume|retry|はい|いいえ|戻る|決定|終了|セーブ|ロード|設定)$""")

        fun detect(text: String): GameScene {
            val rows = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            return when {
                rows.size >= 2 && rows.all { option.matches(it) || menu.matches(it) } -> CHOICES
                DialogueTerms.speaker(text) != null || text.trimStart().startsWith("「") -> DIALOGUE
                stat.containsMatchIn(text) -> STATS
                text.length >= 70 && text.any { it in "。！？.!?" } -> STORY
                else -> GENERAL
            }
        }
    }
}
