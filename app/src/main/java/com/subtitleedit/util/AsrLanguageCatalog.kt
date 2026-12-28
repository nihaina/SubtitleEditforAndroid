package com.subtitleedit.util

internal data class AsrLanguageOption(
    val id: String,
    val label: String,
)

internal object AsrLanguageCatalog {
    val automatic = AsrLanguageOption("auto", "自动检测")

    // Whisper language codes mirror the upstream tokenizer used by sherpa-onnx.
    private val whisperLanguages = listOf(
        AsrLanguageOption("en", "英语"),
        AsrLanguageOption("zh", "中文"),
        AsrLanguageOption("de", "德语"),
        AsrLanguageOption("es", "西班牙语"),
        AsrLanguageOption("ru", "俄语"),
        AsrLanguageOption("ko", "韩语"),
        AsrLanguageOption("fr", "法语"),
        AsrLanguageOption("ja", "日语"),
        AsrLanguageOption("pt", "葡萄牙语"),
        AsrLanguageOption("tr", "土耳其语"),
        AsrLanguageOption("pl", "波兰语"),
        AsrLanguageOption("ca", "加泰罗尼亚语"),
        AsrLanguageOption("nl", "荷兰语"),
        AsrLanguageOption("ar", "阿拉伯语"),
        AsrLanguageOption("sv", "瑞典语"),
        AsrLanguageOption("it", "意大利语"),
        AsrLanguageOption("id", "印度尼西亚语"),
        AsrLanguageOption("hi", "印地语"),
        AsrLanguageOption("fi", "芬兰语"),
        AsrLanguageOption("vi", "越南语"),
        AsrLanguageOption("he", "希伯来语"),
        AsrLanguageOption("uk", "乌克兰语"),
        AsrLanguageOption("el", "希腊语"),
        AsrLanguageOption("ms", "马来语"),
        AsrLanguageOption("cs", "捷克语"),
        AsrLanguageOption("ro", "罗马尼亚语"),
        AsrLanguageOption("da", "丹麦语"),
        AsrLanguageOption("hu", "匈牙利语"),
        AsrLanguageOption("ta", "泰米尔语"),
        AsrLanguageOption("no", "挪威语"),
        AsrLanguageOption("th", "泰语"),
        AsrLanguageOption("ur", "乌尔都语"),
        AsrLanguageOption("hr", "克罗地亚语"),
        AsrLanguageOption("bg", "保加利亚语"),
        AsrLanguageOption("lt", "立陶宛语"),
        AsrLanguageOption("la", "拉丁语"),
        AsrLanguageOption("mi", "毛利语"),
        AsrLanguageOption("ml", "马拉雅拉姆语"),
        AsrLanguageOption("cy", "威尔士语"),
        AsrLanguageOption("sk", "斯洛伐克语"),
        AsrLanguageOption("te", "泰卢固语"),
        AsrLanguageOption("fa", "波斯语"),
        AsrLanguageOption("lv", "拉脱维亚语"),
        AsrLanguageOption("bn", "孟加拉语"),
        AsrLanguageOption("sr", "塞尔维亚语"),
        AsrLanguageOption("az", "阿塞拜疆语"),
        AsrLanguageOption("sl", "斯洛文尼亚语"),
        AsrLanguageOption("kn", "卡纳达语"),
        AsrLanguageOption("et", "爱沙尼亚语"),
        AsrLanguageOption("mk", "马其顿语"),
        AsrLanguageOption("br", "布列塔尼语"),
        AsrLanguageOption("eu", "巴斯克语"),
        AsrLanguageOption("is", "冰岛语"),
        AsrLanguageOption("hy", "亚美尼亚语"),
        AsrLanguageOption("ne", "尼泊尔语"),
        AsrLanguageOption("mn", "蒙古语"),
        AsrLanguageOption("bs", "波斯尼亚语"),
        AsrLanguageOption("kk", "哈萨克语"),
        AsrLanguageOption("sq", "阿尔巴尼亚语"),
        AsrLanguageOption("sw", "斯瓦希里语"),
        AsrLanguageOption("gl", "加利西亚语"),
        AsrLanguageOption("mr", "马拉地语"),
        AsrLanguageOption("pa", "旁遮普语"),
        AsrLanguageOption("si", "僧伽罗语"),
        AsrLanguageOption("km", "高棉语"),
        AsrLanguageOption("sn", "绍纳语"),
        AsrLanguageOption("yo", "约鲁巴语"),
        AsrLanguageOption("so", "索马里语"),
        AsrLanguageOption("af", "南非语"),
        AsrLanguageOption("oc", "奥克语"),
        AsrLanguageOption("ka", "格鲁吉亚语"),
        AsrLanguageOption("be", "白俄罗斯语"),
        AsrLanguageOption("tg", "塔吉克语"),
        AsrLanguageOption("sd", "信德语"),
        AsrLanguageOption("gu", "古吉拉特语"),
        AsrLanguageOption("am", "阿姆哈拉语"),
        AsrLanguageOption("yi", "意第绪语"),
        AsrLanguageOption("lo", "老挝语"),
        AsrLanguageOption("uz", "乌兹别克语"),
        AsrLanguageOption("fo", "法罗语"),
        AsrLanguageOption("ht", "海地克里奥尔语"),
        AsrLanguageOption("ps", "普什图语"),
        AsrLanguageOption("tk", "土库曼语"),
        AsrLanguageOption("nn", "新挪威语"),
        AsrLanguageOption("mt", "马耳他语"),
        AsrLanguageOption("sa", "梵语"),
        AsrLanguageOption("lb", "卢森堡语"),
        AsrLanguageOption("my", "缅甸语"),
        AsrLanguageOption("bo", "藏语"),
        AsrLanguageOption("fil", "菲律宾语"),
        AsrLanguageOption("mg", "马达加斯加语"),
        AsrLanguageOption("as", "阿萨姆语"),
        AsrLanguageOption("tt", "鞑靼语"),
        AsrLanguageOption("haw", "夏威夷语"),
        AsrLanguageOption("ln", "林加拉语"),
        AsrLanguageOption("ha", "豪萨语"),
        AsrLanguageOption("ba", "巴什基尔语"),
        AsrLanguageOption("jw", "爪哇语"),
        AsrLanguageOption("su", "巽他语"),
        AsrLanguageOption("yue", "粤语"),
    )

    private val languagesById = whisperLanguages.associateBy(AsrLanguageOption::id)
    private val languagesByLabel = whisperLanguages.associateBy(AsrLanguageOption::label)
    private val whisperLanguageCodes = mapOf("fil" to "tl")

    private val senseVoiceLanguageIds = setOf("zh", "en", "ja", "ko", "yue")
    // Qwen3-ASR accepts these language names as explicit stream options.
    private val qwenLanguageNames = mapOf(
        "zh" to "Chinese",
        "en" to "English",
        "yue" to "Cantonese",
        "ar" to "Arabic",
        "de" to "German",
        "fr" to "French",
        "es" to "Spanish",
        "pt" to "Portuguese",
        "id" to "Indonesian",
        "it" to "Italian",
        "ko" to "Korean",
        "ru" to "Russian",
        "th" to "Thai",
        "vi" to "Vietnamese",
        "ja" to "Japanese",
        "tr" to "Turkish",
        "hi" to "Hindi",
        "ms" to "Malay",
        "nl" to "Dutch",
        "sv" to "Swedish",
        "da" to "Danish",
        "fi" to "Finnish",
        "pl" to "Polish",
        "cs" to "Czech",
        "fil" to "Filipino",
        "fa" to "Persian",
        "el" to "Greek",
        "hu" to "Hungarian",
        "mk" to "Macedonian",
        "ro" to "Romanian",
    )

    private val whisperPreferredOrder = listOf(
        "zh", "en", "ja", "ko", "fr", "de", "es", "ru", "pt", "it", "tr",
    )
    private val qwenLanguageOrder = listOf(
        "zh", "en", "yue", "ar", "de", "fr", "es", "pt", "id", "it", "ko", "ru",
        "th", "vi", "ja", "tr", "hi", "ms", "nl", "sv", "da", "fi", "pl", "cs",
        "fil", "fa", "el", "hu", "mk", "ro",
    )

    val whisperOptions: List<AsrLanguageOption> = listOf(automatic) +
        whisperPreferredOrder.mapNotNull(languagesById::get) +
        whisperLanguages.filterNot { it.id in whisperPreferredOrder }

    val senseVoiceOptions: List<AsrLanguageOption> = listOf(automatic) +
        listOf("zh", "en", "ja", "ko", "yue").mapNotNull(languagesById::get)

    val qwenOptions: List<AsrLanguageOption> = listOf(automatic) +
        qwenLanguageOrder.mapNotNull(languagesById::get)

    // Fun-ASR-Nano-2512 is the base checkpoint. Its published language range
    // is Chinese (including Cantonese), English, and Japanese. The separate
    // Fun-ASR-MLT-Nano checkpoint is required for the wider Qwen language set.
    val funAsrOptions: List<AsrLanguageOption> = listOf(automatic) +
        listOf("zh", "en", "ja", "yue").mapNotNull(languagesById::get)

    // Qwen3 ForcedAligner supports a smaller language set than Qwen3-ASR.
    val qwenForcedAlignerOptions: List<AsrLanguageOption> = listOf(
        "zh", "en", "yue", "fr", "de", "it", "ja", "ko", "pt", "ru", "es",
    ).mapNotNull(languagesById::get)

    private val japaneseOptions = listOfNotNull(languagesById["ja"])
    private val parakeetTdtOptions = listOf(automatic)
    val allOptions: List<AsrLanguageOption> = listOf(automatic) + whisperLanguages

    fun optionsFor(modelType: String): List<AsrLanguageOption> = when (modelType) {
        SettingsManager.ASR_MODEL_SENSEVOICE -> senseVoiceOptions
        SettingsManager.ASR_MODEL_HAAS,
        SettingsManager.ASR_MODEL_PARAKEET_CTC_JA -> japaneseOptions
        SettingsManager.ASR_MODEL_PARAKEET_TDT -> parakeetTdtOptions
        SettingsManager.ASR_MODEL_QWEN3_ASR -> qwenOptions
        SettingsManager.ASR_MODEL_FUNASR_NANO -> funAsrOptions
        else -> whisperOptions
    }

    fun normalizeLabel(modelType: String, selectedLabel: String): String =
        optionsFor(modelType).firstOrNull { it.label == selectedLabel }?.label
            ?: optionsFor(modelType).first().label

    fun optionForId(id: String): AsrLanguageOption? =
        if (id == automatic.id) automatic else languagesById[id]

    fun optionForLabel(label: String): AsrLanguageOption? =
        if (label == automatic.label) automatic else languagesByLabel[label]

    fun isKnownId(id: String): Boolean = optionForId(id) != null

    fun isKnownLabel(label: String): Boolean = optionForLabel(label) != null

    fun labelForId(id: String): String = optionForId(id)?.label ?: automatic.label

    fun idForLabel(label: String): String = optionForLabel(label)?.id ?: automatic.id

    fun whisperCodeForLabel(label: String): String = optionForLabel(label)
        ?.let { whisperLanguageCodes[it.id] ?: it.id }
        ?.takeUnless { it == automatic.id }
        .orEmpty()

    fun qwenLanguageForLabel(label: String): String? =
        optionForLabel(label)?.let { qwenLanguageNames[it.id] }

    fun senseVoiceLabel(label: String): String {
        val option = optionForLabel(label) ?: return automatic.label
        return if (option.id in senseVoiceLanguageIds) option.label else automatic.label
    }

    fun senseVoiceCode(label: String): String = when (senseVoiceLabel(label)) {
        "中文" -> "zh"
        "英语" -> "en"
        "日语" -> "ja"
        "韩语" -> "ko"
        "粤语" -> "yue"
        else -> "auto"
    }
}
